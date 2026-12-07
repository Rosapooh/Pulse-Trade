package com.ome.account;

import com.ome.domain.Instrument;
import com.ome.domain.InstrumentRegistry;
import com.ome.engine.MatchResult;
import com.ome.engine.MatchingEngine;
import com.ome.engine.model.Order;
import com.ome.engine.model.Side;
import com.ome.engine.util.IdGenerator;
import com.ome.exception.ErrorCode;
import com.ome.exception.OrderRejectedException;
import com.ome.sequencer.OrderCommand;
import com.ome.store.OrderStore;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AccountLedgerTest {

    private static final String BTC = "BTC-USD";
    private final InstrumentRegistry instruments = new InstrumentRegistry(List.of(
            new Instrument(BTC, new BigDecimal("0.01"), new BigDecimal("0.0001"))));
    private final OrderStore store = new OrderStore();
    private final AccountLedger ledger = new AccountLedger(instruments, store,
            Map.of("USD", new BigDecimal("100000"), "BTC", BigDecimal.ONE), Set.of("mm"));
    private final MatchingEngine engine = new MatchingEngine(BTC, new IdGenerator(), () -> 0L);
    private long nextId = 1;

    /** price in dollars, qty in BTC; runs engine → order store → ledger, as in production. */
    private Order place(String account, Side side, String price, String qty) {
        long ticks = new BigDecimal(price).movePointRight(2).longValueExact();
        long lots = new BigDecimal(qty).movePointRight(4).longValueExact();
        Order o = Order.limit(nextId++, account, BTC, side, ticks, lots, 0L);
        apply(new OrderCommand.Place(o), engine.process(o));
        return o;
    }

    private void apply(OrderCommand cmd, MatchResult r) {
        store.onProcessed(cmd, r);
        ledger.onProcessed(cmd, r);
    }

    private BigDecimal total(String account, String asset) {
        return ledger.total(account, asset);
    }

    @Test
    void newAccountsStartWithTheConfiguredBalances() {
        assertThat(total("alice", "USD")).isEqualByComparingTo("100000");
        assertThat(ledger.available("alice", "BTC")).isEqualByComparingTo("1");
        assertThat(ledger.assets("alice")).containsExactlyInAnyOrder("USD", "BTC");
    }

    @Test
    void reserveChecksAvailableFundsAndReleaseGivesThemBack() {
        long token = ledger.reserve("alice", "USD", new BigDecimal("60000"));
        assertThat(ledger.available("alice", "USD")).isEqualByComparingTo("40000");

        assertThatThrownBy(() -> ledger.reserve("alice", "USD", new BigDecimal("40000.01")))
                .isInstanceOfSatisfying(OrderRejectedException.class, e -> {
                    assertThat(e.errors().getFirst().code()).isEqualTo(ErrorCode.INSUFFICIENT_BALANCE);
                    assertThat(e.errors().getFirst().message()).isEqualTo("Insufficient USD: available 40000, required 40000.01");
                });

        ledger.release(token);
        assertThat(ledger.available("alice", "USD")).isEqualByComparingTo("100000");
    }

    @Test
    void restingOrdersHoldFundsAndCancelReleasesThem() {
        Order bid = place("alice", Side.BUY, "49000", "1");
        Order ask = place("alice", Side.SELL, "52000", "0.4");

        assertThat(ledger.held("alice", "USD")).isEqualByComparingTo("49000");
        assertThat(ledger.available("alice", "USD")).isEqualByComparingTo("51000");
        assertThat(ledger.held("alice", "BTC")).isEqualByComparingTo("0.4");

        apply(new OrderCommand.Cancel(BTC, bid.orderId()), engine.cancel(bid.orderId()));
        apply(new OrderCommand.Cancel(BTC, ask.orderId()), engine.cancel(ask.orderId()));
        assertThat(ledger.held("alice", "USD")).isZero();
        assertThat(ledger.held("alice", "BTC")).isZero();
    }

    @Test
    void tradesSettleBothSidesAtTheFillPriceAndShrinkHolds() {
        place("alice", Side.SELL, "50000", "0.5");     // maker
        place("bob", Side.BUY, "50500", "0.2");        // taker, price improvement: fills at 50,000

        assertThat(total("alice", "BTC")).isEqualByComparingTo("0.8");     // 1 − 0.2 sold
        assertThat(ledger.held("alice", "BTC")).isEqualByComparingTo("0.3"); // the unfilled rest of her ask
        assertThat(ledger.available("alice", "BTC")).isEqualByComparingTo("0.5");
        assertThat(total("alice", "USD")).isEqualByComparingTo("110000");   // sold 0.2 × 50,000
        assertThat(total("bob", "BTC")).isEqualByComparingTo("1.2");
        assertThat(total("bob", "USD")).isEqualByComparingTo("90000");     // paid the maker's price, not 50,500
        assertThat(ledger.held("bob", "USD")).isZero();                    // fully filled: nothing held
    }

    @Test
    void theMarketMakerIsNeverCheckedOrTracked() {
        assertThat(ledger.reserve("mm", "USD", new BigDecimal("1e12"))).isZero();
        place("mm", Side.SELL, "50000", "500");
        place("bob", Side.BUY, "50000", "1");

        assertThat(ledger.held("mm", "BTC")).isZero();
        assertThat(total("bob", "BTC")).isEqualByComparingTo("2");
    }

    @Test
    void rebuildingFromSettledTradesAndOpenOrdersReproducesTheLiveState() {
        place("alice", Side.SELL, "50000", "0.5");
        place("bob", Side.BUY, "50000", "0.2");
        place("bob", Side.BUY, "49000", "0.1");        // stays open: holds 4,900 USD

        AccountLedger rebuilt = new AccountLedger(instruments, store,
                Map.of("USD", new BigDecimal("100000"), "BTC", BigDecimal.ONE), Set.of("mm"));
        rebuilt.rebuild(List.of(new AccountLedger.Settlement(BTC, 5_000_000, 2_000, "alice", Side.SELL, "bob")),
                store.openOrders());

        for (String account : List.of("alice", "bob")) {
            for (String asset : List.of("USD", "BTC")) {
                assertThat(rebuilt.total(account, asset)).as(account + " " + asset).isEqualByComparingTo(ledger.total(account, asset));
                assertThat(rebuilt.held(account, asset)).as(account + " " + asset).isEqualByComparingTo(ledger.held(account, asset));
            }
        }
    }

    @Test
    void withoutStartingBalancesAccountsAreEmptyUntilFundedByDeposits() {
        AccountLedger empty = new AccountLedger(instruments, store, Map.of(), Set.of("mm"));
        assertThat(empty.assets("carol")).isEmpty();
        assertThatThrownBy(() -> empty.reserve("carol", "USD", new BigDecimal("1")))
                .isInstanceOf(OrderRejectedException.class).hasMessageContaining("INSUFFICIENT_BALANCE");

        empty.deposit("carol", "USD", new BigDecimal("25000"));
        empty.deposit("carol", "USD", new BigDecimal("5000.5"));
        empty.deposit("carol", "BTC", new BigDecimal("0.25"));

        assertThat(empty.available("carol", "USD")).isEqualByComparingTo("30000.5");
        assertThat(empty.assets("carol")).containsExactly("USD", "BTC");
        assertThat(empty.deposited("carol")).containsEntry("USD", new BigDecimal("30000.5")).containsEntry("BTC", new BigDecimal("0.25"));
        assertThat(empty.deposited("dave")).isEmpty();
        assertThatThrownBy(() -> empty.deposit("carol", "USD", BigDecimal.ZERO)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rebuildIncludesDeposits() {
        AccountLedger rebuilt = new AccountLedger(instruments, store, Map.of(), Set.of("mm"));
        rebuilt.deposit("carol", "USD", new BigDecimal("999"));             // replaced by the rebuild
        rebuilt.rebuild(List.of(new AccountLedger.Settlement(BTC, 5_000_000, 2_000, "mm", Side.SELL, "carol")),
                List.of(new AccountLedger.Deposit("carol", "USD", new BigDecimal("20000"))), List.of());

        assertThat(rebuilt.total("carol", "USD")).isEqualByComparingTo("10000");   // 20,000 − 0.2 × 50,000
        assertThat(rebuilt.total("carol", "BTC")).isEqualByComparingTo("0.2");
        assertThat(rebuilt.deposited("carol")).containsExactly(Map.entry("USD", new BigDecimal("20000")));
    }

    @Test
    void concurrentReservationsCanNeverSpendTheSameMoneyTwice() throws Exception {
        int threads = 16;
        AtomicInteger succeeded = new AtomicInteger();
        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    try {
                        ledger.reserve("alice", "USD", new BigDecimal("30000")); // only 3 fit in 100,000
                        succeeded.incrementAndGet();
                    } catch (OrderRejectedException expected) {
                        // insufficient balance
                    }
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> f : futures) {
                f.get();
            }
        }
        assertThat(succeeded.get()).isEqualTo(3);
        assertThat(ledger.available("alice", "USD")).isEqualByComparingTo("10000");
    }
}
