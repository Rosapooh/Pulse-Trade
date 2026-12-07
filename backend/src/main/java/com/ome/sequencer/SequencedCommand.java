package com.ome.sequencer;

import java.util.Objects;

/**
 * A command with its position in the symbol's history. This is exactly what the journal stores
 * and what replay feeds back in: same sequence, same timestamp, same command → same result.
 *
 * @param sequence  1-based, gap-free per symbol
 * @param timestamp engine time (epoch millis) used for every event the command produces
 */
public record SequencedCommand(long sequence, long timestamp, OrderCommand command) {

    public SequencedCommand {
        Objects.requireNonNull(command, "command");
        if (sequence <= 0) {
            throw new IllegalArgumentException("sequence must be > 0");
        }
    }

    public String symbol() {
        return command.symbol();
    }
}
