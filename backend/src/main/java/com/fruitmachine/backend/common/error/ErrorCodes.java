package com.fruitmachine.backend.common.error;

import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Issue #147: where a response's code comes from: explicit, else the message prefix {@code CODE:}, else the default of the status. */
public final class ErrorCodes {
    private static final Pattern PREFIX = Pattern.compile("^([A-Z][A-Z0-9_]{2,}):");

    private ErrorCodes() {
    }

    /** The prefix of a message ({@code GATES_OPEN: close ...} → GATES_OPEN), documented or not. */
    public static Optional<String> prefix(String message) {
        if (message == null) return Optional.empty();
        Matcher m = PREFIX.matcher(message);
        return m.find() ? Optional.of(m.group(1)) : Optional.empty();
    }

    /** The documented code of a prefix, if any. */
    public static Optional<ErrorCode> known(String name) {
        try {
            return Optional.of(ErrorCode.valueOf(name));
        } catch (IllegalArgumentException ex) {
            return Optional.empty();
        }
    }

    /** The code of the message's prefix when documented. */
    public static Optional<ErrorCode> fromMessage(String message) {
        return prefix(message).flatMap(ErrorCodes::known);
    }

    public static ErrorCode forStatus(int status) {
        return switch (status) {
            case 400 -> ErrorCode.BAD_REQUEST;
            case 401 -> ErrorCode.UNAUTHORIZED;
            case 403 -> ErrorCode.FORBIDDEN;
            case 404 -> ErrorCode.NOT_FOUND;
            case 405 -> ErrorCode.METHOD_NOT_ALLOWED;
            case 406 -> ErrorCode.NOT_ACCEPTABLE;
            case 409 -> ErrorCode.CONFLICT;
            case 410 -> ErrorCode.GONE;
            case 413 -> ErrorCode.PAYLOAD_TOO_LARGE;
            case 415 -> ErrorCode.UNSUPPORTED_MEDIA_TYPE;
            case 429 -> ErrorCode.TOO_MANY_REQUESTS;
            case 502 -> ErrorCode.PAYMENT_PROVIDER_ERROR;
            case 503 -> ErrorCode.STORAGE_UNAVAILABLE;
            default -> status >= 500 ? ErrorCode.INTERNAL_ERROR : ErrorCode.BAD_REQUEST;
        };
    }
}
