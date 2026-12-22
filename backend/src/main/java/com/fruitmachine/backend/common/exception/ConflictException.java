package com.fruitmachine.backend.common.exception;

import com.fruitmachine.backend.common.error.ApiException;
import com.fruitmachine.backend.common.error.ErrorCode;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;

public class ConflictException extends ApiException {
    public ConflictException(String message) {
        super(null, Map.of(), message, List.of());
    }

    /** Issue #78: a 409 carrying details, e.g. the order a kiosk should resume. Issue #147: rendered as params. */
    public ConflictException(String message, Map<String, String> details) {
        super(null, details, message, List.of());
    }

    /** Issue #147: an explicit code and params. */
    public ConflictException(ErrorCode code, Map<String, ?> params, String message) {
        super(code, params, message, List.of());
    }

    /** Issue #170: an explicit code with field errors (each with its own code and params). */
    public ConflictException(ErrorCode code, Map<String, ?> params, String message, List<com.fruitmachine.backend.common.error.FieldErrorItem> fieldErrors) {
        super(code, params, message, fieldErrors);
    }

    @Override
    public HttpStatus status() {
        return HttpStatus.CONFLICT;
    }
}
