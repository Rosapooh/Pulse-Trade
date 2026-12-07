package com.ome.marketmaker;

import com.ome.api.dto.PlaceOrderRequest;
import com.ome.domain.Instrument;
import com.ome.domain.InstrumentRegistry;
import com.ome.engine.model.OrderType;
import com.ome.engine.model.TimeInForce;
import com.ome.marketdata.ReferencePrice;
import com.ome.marketdata.ReferencePriceService;
import com.ome.service.OrderService;
import com.ome.store.OrderStore;
import com.ome.store.OrderView;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Provides liquidity: keeps a ladder of buy and sell orders around each instrument's real-world
 * reference price, and re-quotes as the price moves or quotes get filled.
 *
 * <p>It trades through {@link OrderService} like any user (same validation, risk limits,
 * journal and sequencer), under its own account, which cannot log in. Each cycle it cancels
 * quotes that are no longer wanted <b>before</b> placing new ones, so it never trades with itself.
 */
public class MarketMaker {

    private static final Logger log = LoggerFactory.getLogger(MarketMaker.class);

    public record Settings(String account, int levels, BigDecimal spreadBps, BigDecimal stepBps,
                           Map<String, BigDecimal> baseQuantity) {
    }

    private final Settings settings;
    private final InstrumentRegistry instruments;
    private final ReferencePriceService referencePrices;
    private final OrderService orders;
    private final OrderStore orderStore;
    private ScheduledExecutorService scheduler;

    public MarketMaker(Settings settings, InstrumentRegistry instruments, ReferencePriceService referencePrices,
                       OrderService orders, OrderStore orderStore) {
        this.settings = settings;
        this.instruments = instruments;
        this.referencePrices = referencePrices;
        this.orders = orders;
        this.orderStore = orderStore;
    }

    /** One quoting cycle for every instrument. Never throws. */
    public void quoteAll() {
        for (Instrument instrument : instruments.all()) {
            try {
                quote(instrument);
            } catch (RuntimeException e) {
                log.warn("Market maker cycle for {} failed: {}", instrument.symbol(), e.getMessage());
            }
        }
    }

    void quote(Instrument instrument) {
        String symbol = instrument.symbol();
        BigDecimal baseQty = settings.baseQuantity().get(symbol);
        Optional<ReferencePrice> reference = referencePrices.current(symbol);
        if (baseQty == null || reference.isEmpty() || !instruments.isActive(symbol)) {
            return;
        }
        List<QuoteLadder.Quote> desired = QuoteLadder.build(reference.get().price(), instrument, settings.levels(),
                settings.spreadBps(), settings.stepBps(), baseQty);
        List<QuoteReconciler.Resting> resting = orderStore.findByAccount(settings.account(), true, symbol, 10_000)
                .stream().map(v -> resting(v, instrument)).toList();

        QuoteReconciler.Plan plan = QuoteReconciler.plan(resting, desired);
        for (long orderId : plan.cancel()) {
            try {
                orders.cancelOrder(settings.account(), orderId);
            } catch (RuntimeException e) {
                log.debug("Market maker cancel {} skipped: {}", orderId, e.getMessage()); // e.g. just filled
            }
        }
        for (QuoteLadder.Quote q : plan.place()) {
            try {
                orders.placeOrder(settings.account(), new PlaceOrderRequest(symbol, q.side(), OrderType.LIMIT,
                        TimeInForce.GTC, q.price(), q.quantity()));
            } catch (RuntimeException e) {
                log.debug("Market maker quote {} {} @ {} skipped: {}", q.side(), symbol, q.price(), e.getMessage());
            }
        }
    }

    private static QuoteReconciler.Resting resting(OrderView v, Instrument instrument) {
        return new QuoteReconciler.Resting(v.orderId(), v.side(), instrument.fromTicks(v.price()),
                instrument.fromLots(v.remainingQuantity()));
    }

    public synchronized void start(Duration interval) {
        if (scheduler != null) {
            return;
        }
        scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "ome-market-maker");
            t.setDaemon(true);
            return t;
        });
        scheduler.scheduleWithFixedDelay(this::quoteAll, 0, interval.toMillis(), TimeUnit.MILLISECONDS);
        log.info("Market maker started as '{}' ({} levels per side, every {})", settings.account(), settings.levels(), interval);
    }

    public synchronized void stop() {
        if (scheduler != null) {
            scheduler.shutdownNow();
            scheduler = null;
        }
    }
}
