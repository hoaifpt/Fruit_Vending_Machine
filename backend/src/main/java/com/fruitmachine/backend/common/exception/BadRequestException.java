package com.fruitmachine.backend.common.exception;

import com.fruitmachine.backend.common.error.ApiException;
import com.fruitmachine.backend.common.error.ErrorCode;
import com.fruitmachine.backend.common.error.ErrorCodes;
import com.fruitmachine.backend.common.error.FieldErrorItem;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;

public class BadRequestException extends ApiException {
    public BadRequestException(String message) {
        this(message, Map.of());
    }

    /**
     * A 400 that also reports which request fields were wrong. Issue #147: each field gets the code of the message prefix, else
     * INVALID_VALUE; the top-level code is then the prefix, else VALIDATION_FAILED.
     */
    public BadRequestException(String message, Map<String, String> fieldErrors) {
        super(fieldErrors == null || fieldErrors.isEmpty() ? null : ErrorCodes.fromMessage(message).orElse(ErrorCode.VALIDATION_FAILED), Map.of(), message,
                fields(fieldErrors, ErrorCodes.fromMessage(message).orElse(ErrorCode.INVALID_VALUE)));
    }

    /** Issue #147: an explicit code and params. */
    public BadRequestException(ErrorCode code, Map<String, ?> params, String message) {
        super(code, params, message, List.of());
    }

    /** Issue #147: an explicit code with field errors. */
    public BadRequestException(ErrorCode code, Map<String, ?> params, String message, List<FieldErrorItem> fieldErrors) {
        super(code, params, message, fieldErrors);
    }

    /** Issue #147: one wrong field; the top-level code is VALIDATION_FAILED. */
    public static BadRequestException field(String field, ErrorCode code, Map<String, ?> params, String message) {
        return new BadRequestException(ErrorCode.VALIDATION_FAILED, Map.of(), message, List.of(FieldErrorItem.of(field, code, params, message)));
    }

    @Override
    public HttpStatus status() {
        return HttpStatus.BAD_REQUEST;
    }
}
