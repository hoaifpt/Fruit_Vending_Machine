package com.fruitmachine.backend.common.exception;

/** Issue #141: a 401 with a message of its own (code first), e.g. INVALID_REFRESH_TOKEN; other authentication failures stay generic. */
public class UnauthorizedException extends RuntimeException {
    public UnauthorizedException(String message) {
        super(message);
    }
}
