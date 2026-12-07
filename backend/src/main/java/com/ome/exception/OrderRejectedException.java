package com.ome.exception;

import java.util.List;
import java.util.stream.Collectors;

/**
 * An order request was refused before reaching the engine. Carries every problem found,
 * not just the first, so a client can fix them all in one go.
 */
public class OrderRejectedException extends RuntimeException {

    public enum Stage {
        /** Malformed request: missing fields, bad tick/lot size, unknown symbol... (HTTP 400) */
        VALIDATION,
        /** Well-formed but breaches a risk limit. (HTTP 422) */
        RISK
    }

    private final Stage stage;
    private final List<ValidationError> errors;

    public OrderRejectedException(Stage stage, List<ValidationError> errors) {
        super(stage + " failed: " + errors.stream()
                .map(e -> e.field() + " " + e.code())
                .collect(Collectors.joining(", ")));
        if (errors.isEmpty()) {
            throw new IllegalArgumentException("errors must not be empty");
        }
        this.stage = stage;
        this.errors = List.copyOf(errors);
    }

    public Stage stage() {
        return stage;
    }

    public List<ValidationError> errors() {
        return errors;
    }
}
