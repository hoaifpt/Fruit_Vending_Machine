package com.fruitmachine.backend.common.exception;

import com.fruitmachine.backend.common.error.ApiException;
import com.fruitmachine.backend.common.error.ErrorCode;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;

/** Issue #141: a 401 with a message of its own (code first), e.g. INVALID_REFRESH_TOKEN; other authentication failures stay generic. */
public class UnauthorizedException extends ApiException {
    public UnauthorizedException(String message) {
        super(null, Map.of(), message, List.of());
    }

    /** Issue #147: an explicit code and params. */
    public UnauthorizedException(ErrorCode code, Map<String, ?> params, String message) {
        super(code, params, message, List.of());
    }

    @Override
    public HttpStatus status() {
        return HttpStatus.UNAUTHORIZED;
    }

    @Override
    public HttpHeaders headers() {
        HttpHeaders headers = new HttpHeaders();
        headers.setCacheControl("no-store");
        return headers;
    }
}
