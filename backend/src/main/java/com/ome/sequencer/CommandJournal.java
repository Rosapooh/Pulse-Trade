package com.ome.sequencer;

/**
 * Write-ahead log of engine input. Called on the engine thread <b>before</b> a command is
 * applied. When {@code append} returns, the command must be durable; if it throws, the command
 * is rejected and the engine is left untouched.
 *
 * <p>Implementations: {@link #NONE} (tests, no durability) and the JDBC journal (Phase 6).
 */
@FunctionalInterface
public interface CommandJournal {

    CommandJournal NONE = command -> { };

    void append(SequencedCommand command);
}
