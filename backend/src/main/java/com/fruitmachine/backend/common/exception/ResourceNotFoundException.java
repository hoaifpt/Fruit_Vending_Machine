package com.fruitmachine.backend.common.exception;

import com.fruitmachine.backend.common.error.ApiException;
import com.fruitmachine.backend.common.error.ErrorCode;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;

public class ResourceNotFoundException extends ApiException {
    public ResourceNotFoundException(String message) {
        super(null, Map.of(), message, List.of());
    }

    /** Issue #147: an explicit code and params. */
    public ResourceNotFoundException(ErrorCode code, Map<String, ?> params, String message) {
        super(code, params, message, List.of());
    }

    @Override
    public HttpStatus status() {
        return HttpStatus.NOT_FOUND;
    }
}
