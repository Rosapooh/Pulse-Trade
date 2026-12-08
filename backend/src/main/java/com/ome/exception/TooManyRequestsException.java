package com.ome.exception;

/** A client went over a rate limit (sign-ups, failed logins). HTTP 429. */
public class TooManyRequestsException extends RuntimeException {

    public TooManyRequestsException(String message) {
        super(message);
    }
}
