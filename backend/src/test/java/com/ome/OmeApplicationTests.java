package com.ome;

import com.ome.config.OmeProperties;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
class OmeApplicationTests {

    @Autowired
    private OmeProperties properties;

    @Autowired
    private javax.sql.DataSource dataSource;

    @Test
    void contextLoads() {
    }

    /** Guards against tests silently using (and polluting) the developer's file database. */
    @Test
    void testsUseAPrivateInMemoryDatabase() throws Exception {
        try (var connection = dataSource.getConnection()) {
            assertThat(connection.getMetaData().getURL()).startsWith("jdbc:h2:mem:test-");
        }
    }

    @Autowired
    private com.ome.sequencer.SequencerManager sequencerManager;

    @Test
    void sequencersAreStartedForConfiguredSymbols() {
        assertThat(sequencerManager.symbols()).containsExactly("BTC-USD", "ETH-USD");
        assertThat(properties.engine().queueCapacity()).isEqualTo(10_000);
        assertThat(sequencerManager.snapshot("BTC-USD", 5).join().bids()).isEmpty();
    }

    @Autowired
    private com.ome.domain.InstrumentRegistry instrumentRegistry;

    @Test
    void instrumentsAndRiskLimitsAreLoadedFromConfig() {
        var btc = instrumentRegistry.get("BTC-USD");
        assertThat(btc.tickSize()).isEqualByComparingTo("0.01");
        assertThat(btc.lotSize()).isEqualByComparingTo("0.0001");
        assertThat(btc.riskLimits().maxOrderQuantity()).isEqualByComparingTo("100");
        assertThat(btc.riskLimits().maxOrderNotional()).isEqualByComparingTo("5000000");
        assertThat(btc.riskLimits().priceBandPercent()).isEqualByComparingTo("10");
    }

    @Test
    void instrumentsAreConfigured() {
        assertThat(properties.instruments())
                .extracting(OmeProperties.InstrumentConfig::symbol)
                .containsExactly("BTC-USD", "ETH-USD");
    }
}
