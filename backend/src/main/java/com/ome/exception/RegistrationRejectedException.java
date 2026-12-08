package com.ome.exception;

import java.util.List;

/** A sign-up was refused: invalid or taken username, weak password. HTTP 400, or 409 if taken. */
public class RegistrationRejectedException extends RuntimeException {

    private final transient ValidationError error;

    public RegistrationRejectedException(ValidationError error) {
        super(error.message());
        this.error = error;
    }

    public boolean conflict() {
        return error.code() == ErrorCode.USERNAME_TAKEN;
    }

    public List<ValidationError> errors() {
        return List.of(error);
    }
}
