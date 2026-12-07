package com.ome.domain;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class InstrumentTest {

    private final Instrument btc = new Instrument("BTC-USD", new BigDecimal("0.01"), new BigDecimal("0.0001"));

    @ParameterizedTest
    @CsvSource({
            "65000.25, 6500025",
            "65000.2,  6500020",
            "65000,    6500000",
            "0.01,     1",
            "65000.250000, 6500025"   // trailing zeros are fine
    })
    void convertsPriceToTicks(String price, long ticks) {
        assertThat(btc.isTickAligned(new BigDecimal(price))).isTrue();
        assertThat(btc.toTicks(new BigDecimal(price))).isEqualTo(ticks);
    }

    @ParameterizedTest
    @CsvSource({"0.5, 5000", "1, 10000", "0.0001, 1", "100, 1000000"})
    void convertsQuantityToLots(String qty, long lots) {
        assertThat(btc.toLots(new BigDecimal(qty))).isEqualTo(lots);
    }

    @Test
    void roundTripsBackToDecimal() {
        assertThat(btc.fromTicks(6_500_025)).isEqualByComparingTo("65000.25");
        assertThat(btc.fromLots(5_000)).isEqualByComparingTo("0.5");
        assertThat(btc.fromTicks(btc.toTicks(new BigDecimal("123.45")))).isEqualByComparingTo("123.45");
    }

    @Test
    void decimalsAreNormalizedWithoutNegativeScale() {
        assertThat(btc.fromTicks(5_000_000)).isEqualTo(new BigDecimal("50000")); // not 5E+4
        assertThat(btc.fromTicks(5_000_000).toString()).isEqualTo("50000");
        assertThat(btc.fromLots(5_000)).isEqualTo(new BigDecimal("0.5"));
        assertThat(Instrument.normalize(new BigDecimal("1.2300"))).isEqualTo(new BigDecimal("1.23"));
    }

    @Test
    void rejectsValuesNotAlignedToTickOrLot() {
        assertThat(btc.isTickAligned(new BigDecimal("65000.255"))).isFalse();
        assertThat(btc.isLotAligned(new BigDecimal("0.00015"))).isFalse();
        assertThatThrownBy(() -> btc.toTicks(new BigDecimal("65000.255"))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> btc.toLots(new BigDecimal("0.00015"))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void overflowIsDetectedNotSilentlyWrapped() {
        BigDecimal huge = new BigDecimal("1e30");
        assertThatThrownBy(() -> btc.toTicks(huge)).isInstanceOf(ArithmeticException.class);
    }

    @Test
    void worksWithNonDecimalTickSizes() {
        Instrument quarter = new Instrument("ES", new BigDecimal("0.25"), BigDecimal.ONE);
        assertThat(quarter.toTicks(new BigDecimal("4500.75"))).isEqualTo(18003);
        assertThat(quarter.isTickAligned(new BigDecimal("4500.10"))).isFalse();
    }

    @Test
    void rejectsInvalidDefinitions() {
        assertThatThrownBy(() -> new Instrument("X", BigDecimal.ZERO, BigDecimal.ONE)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Instrument("X", BigDecimal.ONE, new BigDecimal("-1"))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RiskLimits(BigDecimal.ZERO, null, null)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void defaultsToNoRiskLimits() {
        assertThat(btc.riskLimits()).isEqualTo(RiskLimits.NONE);
    }
}
