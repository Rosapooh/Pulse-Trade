package com.ome.exception;

/** One problem with one field of a request. */
public record ValidationError(String field, ErrorCode code, String message) {
}
