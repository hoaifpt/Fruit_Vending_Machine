package com.fruitmachine.backend.common.error;

/**
 * Issue #147: thrown by the {@code @JsonAnySetter} of request DTOs. It names the field itself: a record DTO buffers its properties, so when
 * the unknown one comes first Jackson reports no path.
 */
public class UnknownRequestFieldException extends IllegalArgumentException {
    private final String field;

    public UnknownRequestFieldException(String field) {
        super("Unknown request field");
        this.field = field;
    }

    public String field() {
        return field;
    }
}
