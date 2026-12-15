package com.fruitmachine.backend.common.error;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;

/**
 * Issue #147: an error the API answers with its own status. The code is explicit, or taken from a message that starts with
 * {@code CODE:}, or the default of the status (ErrorCodes.resolve). Params carry the values for the sentence and never secrets.
 */
public abstract class ApiException extends RuntimeException {
    private final ErrorCode code;
    private final Map<String, Object> params;
    private final List<FieldErrorItem> fieldErrors;

    protected ApiException(ErrorCode code, Map<String, ?> params, String message, List<FieldErrorItem> fieldErrors) {
        super(message);
        this.code = code;
        this.params = params == null || params.isEmpty() ? Map.of() : java.util.Collections.unmodifiableMap(new LinkedHashMap<>(params));
        this.fieldErrors = fieldErrors == null ? List.of() : List.copyOf(fieldErrors);
    }

    public abstract HttpStatus status();

    /** The explicit code, or null (then the prefix of the message or the status default). */
    public ErrorCode explicitCode() {
        return code;
    }

    public Map<String, Object> params() {
        return params;
    }

    public List<FieldErrorItem> fieldErrors() {
        return fieldErrors;
    }

    /** Headers of this error (e.g. Retry-After). */
    public HttpHeaders headers() {
        return new HttpHeaders();
    }

    /** Field errors from the old form: field → English message; each gets the given code. */
    protected static List<FieldErrorItem> fields(Map<String, String> fields, ErrorCode code) {
        if (fields == null || fields.isEmpty()) return List.of();
        return fields.entrySet().stream().map(e -> FieldErrorItem.of(e.getKey(), code, e.getValue())).toList();
    }
}
