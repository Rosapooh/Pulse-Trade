package com.ome.domain;

import com.ome.exception.InstrumentNotFoundException;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class InstrumentRegistryTest {

    private static Instrument instrument(String symbol) {
        return new Instrument(symbol, new BigDecimal("0.01"), new BigDecimal("0.001"));
    }

    private final InstrumentRegistry registry =
            new InstrumentRegistry(List.of(instrument("BTC-USD"), instrument("ETH-USD")));

    @Test
    void looksUpInstruments() {
        assertThat(registry.symbols()).containsExactly("BTC-USD", "ETH-USD");
        assertThat(registry.get("BTC-USD").symbol()).isEqualTo("BTC-USD");
        assertThat(registry.find("DOGE-USD")).isEmpty();
        assertThat(registry.find(null)).isEmpty();
        assertThatThrownBy(() -> registry.get("DOGE-USD")).isInstanceOf(InstrumentNotFoundException.class);
    }

    @Test
    void haltAndResume() {
        assertThat(registry.status("BTC-USD")).isEqualTo(InstrumentStatus.ACTIVE);

        registry.halt("BTC-USD");
        assertThat(registry.isActive("BTC-USD")).isFalse();
        assertThat(registry.status("BTC-USD")).isEqualTo(InstrumentStatus.HALTED);
        assertThat(registry.isActive("ETH-USD")).isTrue();

        registry.resume("BTC-USD");
        assertThat(registry.isActive("BTC-USD")).isTrue();
    }

    @Test
    void unknownSymbolsAreNeverActiveAndCannotBeHalted() {
        assertThat(registry.isActive("DOGE-USD")).isFalse();
        assertThatThrownBy(() -> registry.halt("DOGE-USD")).isInstanceOf(InstrumentNotFoundException.class);
    }

    @Test
    void rejectsDuplicateSymbols() {
        assertThatThrownBy(() -> new InstrumentRegistry(List.of(instrument("A"), instrument("A"))))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
