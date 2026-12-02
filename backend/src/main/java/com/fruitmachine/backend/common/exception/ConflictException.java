package com.fruitmachine.backend.common.exception;

public class ConflictException extends RuntimeException {
    public ConflictException(String message) {
        super(message);
    }

    private java.util.Map<String, String> details = java.util.Map.of();

    /** Issue #78: a 409 carrying details (rendered in fieldErrors), e.g. the order a kiosk should resume. */
    public ConflictException(String message, java.util.Map<String, String> details) {
        super(message);
        this.details = java.util.Map.copyOf(details);
    }

    public java.util.Map<String, String> getDetails() {
        return details;
    }
}
