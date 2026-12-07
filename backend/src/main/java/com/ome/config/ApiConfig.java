package com.ome.config;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.JsonSerializer;
import com.fasterxml.jackson.databind.SerializerProvider;
import com.ome.account.AccountLedger;
import com.ome.api.mapper.DtoMapper;
import com.ome.domain.InstrumentRegistry;
import com.ome.engine.util.IdGenerator;
import com.ome.marketdata.ReferencePriceService;
import com.ome.persistence.OrderRepository;
import com.ome.sequencer.SequencerManager;
import com.ome.service.MarketDataService;
import com.ome.service.OrderService;
import com.ome.store.OrderStore;
import com.ome.store.TradeStore;
import com.ome.validation.OrderValidator;
import com.ome.validation.RiskChecker;
import com.ome.websocket.MarketDataPublisher;
import com.ome.websocket.UserOrderPublisher;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.jackson.Jackson2ObjectMapperBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.messaging.simp.SimpMessageSendingOperations;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.Clock;

/** Services, read models, publishers, and how they hook into the engine. */
@Configuration
public class ApiConfig {

    @Bean
    public Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    public IdGenerator orderIdGenerator() {
        return new IdGenerator(); // advanced past the journal's max order id during recovery
    }

    @Bean
    public DtoMapper dtoMapper(InstrumentRegistry instruments) {
        return new DtoMapper(instruments);
    }

    @Bean
    public OrderStore orderStore() {
        return new OrderStore();
    }

    @Bean
    public TradeStore tradeStore(OmeProperties properties) {
        return new TradeStore(properties.marketData().recentTrades());
    }

    @Bean
    public OrderService orderService(OrderValidator validator, RiskChecker riskChecker, SequencerManager sequencers,
                                     OrderStore orderStore, OrderRepository orderRepository,
                                     @Qualifier("orderIdGenerator") IdGenerator orderIds,
                                     DtoMapper mapper, Clock clock, OmeProperties properties,
                                     ReferencePriceService referencePrices, AccountLedger ledger) {
        return new OrderService(validator, riskChecker, sequencers, orderStore, orderRepository, orderIds, mapper, clock,
                properties.engine().requestTimeout(), referencePrices, properties.accounts().enabled() ? ledger : null);
    }

    @Bean
    public MarketDataService marketDataService(InstrumentRegistry instruments, SequencerManager sequencers,
                                               TradeStore tradeStore, DtoMapper mapper, OmeProperties properties) {
        return new MarketDataService(instruments, sequencers, tradeStore, mapper, properties.engine().requestTimeout());
    }

    @Bean
    public MarketDataPublisher marketDataPublisher(SimpMessageSendingOperations messaging,
                                                   SequencerManager sequencers, DtoMapper mapper) {
        return new MarketDataPublisher(messaging, sequencers, mapper);
    }

    @Bean
    public UserOrderPublisher userOrderPublisher(SimpMessageSendingOperations messaging, OrderStore orderStore,
                                                 DtoMapper mapper) {
        return new UserOrderPublisher(messaging, orderStore, mapper);
    }

    /**
     * Serialize BigDecimal as a plain JSON string ("65000.25", never 6.500025E+4) so JavaScript
     * clients don't lose precision. Applies to REST and STOMP (Boot shares the ObjectMapper).
     */
    @Bean
    public Jackson2ObjectMapperBuilderCustomizer bigDecimalAsPlainString() {
        return builder -> builder.serializerByType(BigDecimal.class, new JsonSerializer<BigDecimal>() {
            @Override
            public void serialize(BigDecimal value, JsonGenerator gen, SerializerProvider serializers) throws IOException {
                gen.writeString(value.toPlainString());
            }
        });
    }
}
