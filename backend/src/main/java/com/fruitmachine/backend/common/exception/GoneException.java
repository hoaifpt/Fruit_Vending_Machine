package com.fruitmachine.backend.common.exception;

import com.fruitmachine.backend.common.error.ApiException;
import com.fruitmachine.backend.common.error.ErrorCode;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;

/** 410: the link was valid once (issue #113: an expired order report link). */
public class GoneException extends ApiException {
    public GoneException(String message) {
        super(null, Map.of(), message, List.of());
    }

    /** Issue #147: an explicit code and params. */
    public GoneException(ErrorCode code, Map<String, ?> params, String message) {
        super(code, params, message, List.of());
    }

    @Override
    public HttpStatus status() {
        return HttpStatus.GONE;
    }
}
