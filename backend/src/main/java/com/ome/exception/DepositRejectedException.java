package com.ome.exception;

import java.util.List;

/** A deposit request was refused (unknown asset, bad amount, over the limit). HTTP 400. */
public class DepositRejectedException extends RuntimeException {

    private final transient List<ValidationError> errors;

    public DepositRejectedException(ValidationError error) {
        super(error.message());
        this.errors = List.of(error);
    }

    public List<ValidationError> errors() {
        return errors;
    }
}
