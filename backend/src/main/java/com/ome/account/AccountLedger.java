package com.ome.account;

import com.ome.domain.Instrument;
import com.ome.domain.InstrumentRegistry;
import com.ome.engine.MatchResult;
import com.ome.engine.event.EngineEvent;
import com.ome.engine.event.OrderFilledEvent;
import com.ome.engine.model.Side;
import com.ome.exception.ErrorCode;
import com.ome.exception.OrderRejectedException;
import com.ome.exception.ValidationError;
import com.ome.sequencer.EngineListener;
import com.ome.sequencer.OrderCommand;
import com.ome.store.AffectedOrders;
import com.ome.store.OrderStore;
import com.ome.store.OrderView;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Account balances per asset, and the funds held by open orders.
 *
 * <pre>
 *   total     = starting balance + deposits + everything bought − everything sold (settled trades)
 *   held      = what open orders could still spend: BUY price × remaining (quote), SELL remaining (base)
 *   available = total − held − pending (orders being placed right now)
 * </pre>
 *
 * <p><b>No double spending:</b> {@link #reserve} checks and reserves in one step under the
 * ledger's lock, before the order reaches the engine. Two orders from the same user on different
 * symbols (different engine threads) can't both spend the same dollars. Once the engine has
 * processed the order, this listener turns the reservation into a hold on the resting remainder
 * (listeners run before the API call returns), and the caller then releases the reservation.
 *
 * <p>As an engine listener it settles every fill and keeps holds in sync with open orders. It's
 * called from several engine threads, so all state is guarded by one lock (cheap at these rates).
 * It runs after {@link OrderStore}, so it can read updated order views.
 *
 * <p>Accounts in {@code unlimited} (the market maker) are not checked or tracked.
 */
public class AccountLedger implements EngineListener {

    public record Hold(String account, String asset, BigDecimal amount) {
    }

    /** One settled trade as stored in the database, for rebuilding balances at startup. */
    public record Settlement(String symbol, long priceTicks, long quantityLots, String makerAccount, Side makerSide,
                             String takerAccount) {
    }

    /** Virtual funds added to an account (paper trading). */
    public record Deposit(String account, String asset, BigDecimal amount) {
    }

    private final InstrumentRegistry instruments;
    private final OrderStore orderStore;
    private final Map<String, BigDecimal> startingBalances;
    private final Set<String> unlimited;

    private final Map<String, Map<String, BigDecimal>> settled = new HashMap<>();
    private final Map<String, Map<String, BigDecimal>> deposited = new HashMap<>();
    private final Map<Long, Hold> orderHolds = new HashMap<>();
    private final Map<Long, Hold> pending = new HashMap<>();
    private final AtomicLong nextToken = new AtomicLong();

    public AccountLedger(InstrumentRegistry instruments, OrderStore orderStore, Map<String, BigDecimal> startingBalances,
                         Set<String> unlimited) {
        this.instruments = instruments;
        this.orderStore = orderStore;
        this.startingBalances = new LinkedHashMap<>(startingBalances);
        this.unlimited = Set.copyOf(unlimited);
    }

    public boolean isUnlimited(String account) {
        return unlimited.contains(account);
    }

    // ---------------------------------------------------------------- reservations (API threads)

    /**
     * Reserves {@code amount} of {@code asset} for an order about to be placed.
     *
     * @return a token for {@link #release}
     * @throws OrderRejectedException (RISK, INSUFFICIENT_BALANCE) if not enough is available
     */
    public synchronized long reserve(String account, String asset, BigDecimal amount) {
        if (isUnlimited(account)) {
            return 0;
        }
        BigDecimal available = available(account, asset);
        if (amount.compareTo(available) > 0) {
            throw new OrderRejectedException(OrderRejectedException.Stage.RISK, List.of(new ValidationError("quantity",
                    ErrorCode.INSUFFICIENT_BALANCE, "Insufficient " + asset + ": available "
                    + available.stripTrailingZeros().toPlainString() + ", required " + amount.stripTrailingZeros().toPlainString())));
        }
        long token = nextToken.incrementAndGet();
        pending.put(token, new Hold(account, asset, amount));
        return token;
    }

    /** Drops a reservation once the order has been processed (its hold, if any, now exists). */
    public synchronized void release(long token) {
        pending.remove(token);
    }

    // ---------------------------------------------------------------- deposits

    /** Credits a deposit (already stored) to the account. */
    public synchronized void deposit(String account, String asset, BigDecimal amount) {
        if (amount.signum() <= 0) {
            throw new IllegalArgumentException("deposit must be positive: " + amount);
        }
        adjust(account, asset, amount);
        deposited.computeIfAbsent(account, a -> new LinkedHashMap<>()).merge(asset, amount, BigDecimal::add);
    }

    /** Everything deposited into the account, per asset. */
    public synchronized Map<String, BigDecimal> deposited(String account) {
        return Map.copyOf(deposited.getOrDefault(account, Map.of()));
    }

    // ---------------------------------------------------------------- engine events (engine threads)

    @Override
    public synchronized void onProcessed(OrderCommand command, MatchResult result) {
        for (EngineEvent event : result.events()) {
            if (event instanceof OrderFilledEvent fill && !isUnlimited(fill.accountId())) {
                orderStore.find(fill.orderId()).ifPresent(order ->
                        settle(fill.accountId(), order.symbol(), order.side(), fill.fillPrice(), fill.fillQuantity()));
            }
        }
        for (long orderId : AffectedOrders.of(result)) {
            orderStore.find(orderId).ifPresent(this::updateHold);
        }
    }

    private void settle(String account, String symbol, Side side, long priceTicks, long lots) {
        Instrument instrument = instruments.get(symbol);
        BigDecimal quantity = instrument.fromLots(lots);
        BigDecimal value = instrument.fromTicks(priceTicks).multiply(quantity);
        String[] assets = symbol.split("-");
        int sign = side == Side.BUY ? 1 : -1;
        adjust(account, assets[0], quantity.multiply(BigDecimal.valueOf(sign)));
        adjust(account, assets[1], value.multiply(BigDecimal.valueOf(-sign)));
    }

    private void updateHold(OrderView order) {
        if (order.status().isTerminal() || isUnlimited(order.accountId())) {
            orderHolds.remove(order.orderId());
        } else {
            orderHolds.put(order.orderId(), holdFor(order));
        }
    }

    private Hold holdFor(OrderView order) {
        Instrument instrument = instruments.get(order.symbol());
        String[] assets = order.symbol().split("-");
        BigDecimal remaining = instrument.fromLots(order.remainingQuantity());
        return order.side() == Side.BUY
                ? new Hold(order.accountId(), assets[1], instrument.fromTicks(order.price()).multiply(remaining))
                : new Hold(order.accountId(), assets[0], remaining);
    }

    private void adjust(String account, String asset, BigDecimal delta) {
        balances(account).merge(asset, delta, BigDecimal::add);
    }

    // ---------------------------------------------------------------- queries

    /** Settled balances; a new account starts with the configured starting balances. */
    private Map<String, BigDecimal> balances(String account) {
        return settled.computeIfAbsent(account, a -> new LinkedHashMap<>(startingBalances));
    }

    public synchronized BigDecimal total(String account, String asset) {
        return balances(account).getOrDefault(asset, BigDecimal.ZERO);
    }

    public synchronized BigDecimal held(String account, String asset) {
        BigDecimal held = BigDecimal.ZERO;
        for (Hold h : orderHolds.values()) {
            if (h.account().equals(account) && h.asset().equals(asset)) {
                held = held.add(h.amount());
            }
        }
        for (Hold h : pending.values()) {
            if (h.account().equals(account) && h.asset().equals(asset)) {
                held = held.add(h.amount());
            }
        }
        return held;
    }

    public synchronized BigDecimal available(String account, String asset) {
        return total(account, asset).subtract(held(account, asset));
    }

    /** Assets the account has or has ever had, starting balances first. */
    public synchronized Collection<String> assets(String account) {
        return List.copyOf(balances(account).keySet());
    }

    public Map<String, BigDecimal> startingBalances() {
        return Map.copyOf(startingBalances);
    }

    // ---------------------------------------------------------------- startup

    /** Rebuilds balances from settled trades and holds from open orders (after recovery). */
    public synchronized void rebuild(List<Settlement> settlements, Collection<OrderView> openOrders) {
        rebuild(settlements, List.of(), openOrders);
    }

    /** Rebuilds balances from deposits and settled trades, and holds from open orders (after recovery). */
    public synchronized void rebuild(List<Settlement> settlements, List<Deposit> deposits, Collection<OrderView> openOrders) {
        settled.clear();
        deposited.clear();
        orderHolds.clear();
        for (Deposit d : deposits) {
            deposit(d.account(), d.asset(), d.amount());
        }
        for (Settlement s : settlements) {
            if (!isUnlimited(s.makerAccount())) {
                settle(s.makerAccount(), s.symbol(), s.makerSide(), s.priceTicks(), s.quantityLots());
            }
            if (!isUnlimited(s.takerAccount())) {
                Side takerSide = s.makerSide() == Side.BUY ? Side.SELL : Side.BUY;
                settle(s.takerAccount(), s.symbol(), takerSide, s.priceTicks(), s.quantityLots());
            }
        }
        openOrders.forEach(this::updateHold);
    }
}
