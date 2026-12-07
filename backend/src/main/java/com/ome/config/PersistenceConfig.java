package com.ome.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ome.account.AccountLedger;
import com.ome.account.AccountPublisher;
import com.ome.engine.util.IdGenerator;
import com.ome.monitoring.EngineEventMetrics;
import com.ome.persistence.JdbcCommandJournal;
import com.ome.persistence.OrderRepository;
import com.ome.persistence.ProjectionWriter;
import com.ome.persistence.SnapshotRepository;
import com.ome.persistence.DepositRepository;
import com.ome.persistence.TradeRepository;
import com.ome.recovery.RecoveryService;
import com.ome.recovery.SnapshotService;
import com.ome.sequencer.SequencerManager;
import com.ome.store.OrderStore;
import com.ome.store.TradeStore;
import com.ome.websocket.MarketDataPublisher;
import com.ome.websocket.UserOrderPublisher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;

/** Journal, history tables, snapshots, startup recovery and orderly shutdown. */
@Configuration
public class PersistenceConfig {

    private static final Logger log = LoggerFactory.getLogger(PersistenceConfig.class);

    @Bean
    public JdbcCommandJournal commandJournal(JdbcTemplate jdbc) {
        return new JdbcCommandJournal(jdbc);
    }

    @Bean
    public OrderRepository orderRepository(JdbcTemplate jdbc) {
        return new OrderRepository(jdbc);
    }

    @Bean
    public TradeRepository tradeRepository(JdbcTemplate jdbc) {
        return new TradeRepository(jdbc);
    }

    @Bean
    public SnapshotRepository snapshotRepository(JdbcTemplate jdbc, ObjectMapper objectMapper) {
        return new SnapshotRepository(jdbc, objectMapper);
    }

    @Bean
    public ProjectionWriter projectionWriter(OrderStore orderStore, OrderRepository orders, TradeRepository trades,
                                             TransactionTemplate tx, OmeProperties properties) {
        OmeProperties.Persistence p = properties.persistence();
        return new ProjectionWriter(orderStore, orders, trades, tx, p.projectionQueueCapacity(), p.projectionBatchSize());
    }

    @Bean
    public SnapshotService snapshotService(SequencerManager sequencers, OrderStore orderStore,
                                           SnapshotRepository snapshots, ProjectionWriter projection,
                                           OmeProperties properties) {
        OmeProperties.Persistence p = properties.persistence();
        return new SnapshotService(sequencers, orderStore, snapshots, projection, p.snapshotInterval(), p.snapshotsToKeep());
    }

    @Bean
    public RecoveryService recoveryService(SequencerManager sequencers, JdbcCommandJournal journal,
                                           SnapshotRepository snapshots, TradeRepository trades, OrderStore orderStore,
                                           TradeStore tradeStore, ProjectionWriter projection,
                                           @Qualifier("orderIdGenerator") IdGenerator orderIds) {
        return new RecoveryService(sequencers, journal, snapshots, trades, orderStore, tradeStore, projection, orderIds);
    }

    @Bean
    public EngineLifecycle engineLifecycle(RecoveryService recovery, SequencerManager sequencers, OrderStore orderStore,
                                           TradeStore tradeStore, ProjectionWriter projection, SnapshotService snapshots,
                                           MarketDataPublisher marketData, UserOrderPublisher userOrders,
                                           EngineEventMetrics eventMetrics, AccountLedger ledger,
                                           AccountPublisher accountPublisher, TradeRepository trades,
                                           DepositRepository deposits, OmeProperties properties) {
        return new EngineLifecycle(recovery, sequencers, orderStore, tradeStore, projection, snapshots,
                marketData, userOrders, eventMetrics, ledger, accountPublisher, trades, deposits, properties);
    }

    /**
     * Startup (after all beans exist, before the web server accepts requests):
     * recover state, then register live listeners in a fixed order.
     * <p>
     * Shutdown: drain the engines (so accepted commands finish), then flush history to the
     * database, then stop the snapshot writer.
     */
    public static final class EngineLifecycle implements SmartInitializingSingleton, DisposableBean {

        private final RecoveryService recovery;
        private final SequencerManager sequencers;
        private final OrderStore orderStore;
        private final TradeStore tradeStore;
        private final ProjectionWriter projection;
        private final SnapshotService snapshots;
        private final MarketDataPublisher marketData;
        private final UserOrderPublisher userOrders;
        private final EngineEventMetrics eventMetrics;
        private final AccountLedger ledger;
        private final AccountPublisher accountPublisher;
        private final TradeRepository trades;
        private final DepositRepository deposits;
        private final OmeProperties properties;

        EngineLifecycle(RecoveryService recovery, SequencerManager sequencers, OrderStore orderStore,
                        TradeStore tradeStore, ProjectionWriter projection, SnapshotService snapshots,
                        MarketDataPublisher marketData, UserOrderPublisher userOrders, EngineEventMetrics eventMetrics,
                        AccountLedger ledger, AccountPublisher accountPublisher, TradeRepository trades,
                        DepositRepository deposits, OmeProperties properties) {
            this.recovery = recovery;
            this.sequencers = sequencers;
            this.orderStore = orderStore;
            this.tradeStore = tradeStore;
            this.projection = projection;
            this.snapshots = snapshots;
            this.marketData = marketData;
            this.userOrders = userOrders;
            this.eventMetrics = eventMetrics;
            this.ledger = ledger;
            this.accountPublisher = accountPublisher;
            this.trades = trades;
            this.deposits = deposits;
            this.properties = properties;
        }

        @Override
        public void afterSingletonsInstantiated() {
            recovery.recover();
            // Balances from every deposit and settled trade, holds from the open orders recovery restored.
            ledger.rebuild(trades.settlements(), deposits.all(), orderStore.openOrders());
            // Order matters: read models first, so everything after them sees updated state.
            sequencers.addListener(orderStore);
            sequencers.addListener(tradeStore);
            sequencers.addListener(projection);
            sequencers.addListener(snapshots);
            sequencers.addListener(eventMetrics);
            sequencers.addListener(ledger);           // after the order store: reads updated views
            sequencers.addListener(accountPublisher); // after the ledger: pushes updated balances
            sequencers.addListener(marketData);
            sequencers.addListener(userOrders);
        }

        @Override
        public void destroy() {
            Duration timeout = properties.engine().shutdownTimeout();
            boolean drained = sequencers.shutdown(timeout);
            boolean flushed = projection.close(timeout);
            snapshots.close(timeout);
            log.info("Engine stopped (queues drained={}, history flushed={})", drained, flushed);
        }
    }
}
