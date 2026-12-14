package com.fruitmachine.backend.common.exception;

/** Issue #132: a 403 with a message of its own (code first), e.g. NOT_ASSIGNEE; Spring's AccessDeniedException stays the generic "Access denied". */
public class ForbiddenException extends RuntimeException {
    public ForbiddenException(String message) {
        super(message);
    }
}
