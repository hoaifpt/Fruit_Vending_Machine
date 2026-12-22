package com.fruitmachine.backend.common.error;

import com.fruitmachine.backend.common.response.ApiErrorResponse;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Issue #147: builds every error response. The code is explicit, else the documented prefix of the message, else the default of the
 * status. A prefix that is not in ErrorCode is logged; with {@code app.errors.strict-codes=true} (tests) the response becomes a 500 so
 * the test that reaches it fails.
 */
@Slf4j
@Component
public class ErrorResponses {
    private final boolean strict;

    public ErrorResponses(@Value("${app.errors.strict-codes:false}") boolean strict) {
        this.strict = strict;
    }

    public ApiErrorResponse build(int status, String error, ErrorCode explicit, String message, Map<String, ?> params,
            List<FieldErrorItem> fieldErrors, String path) {
        ErrorCode code = explicit;
        if (code == null) {
            var prefix = ErrorCodes.prefix(message);
            if (prefix.isPresent()) {
                code = ErrorCodes.known(prefix.get()).orElse(null);
                if (code == null) {
                    log.error("Undocumented error code {} (status {}); add it to ErrorCode", prefix.get(), status);
                    if (strict) {
                        return new ApiErrorResponse(Instant.now(), 500, "Internal Server Error", ErrorCode.INTERNAL_ERROR,
                                "Undocumented error code " + prefix.get(), Map.of(), path, List.of());
                    }
                }
            }
        }
        if (code == null) code = ErrorCodes.forStatus(status);
        @SuppressWarnings("unchecked")
        Map<String, Object> p = params == null ? Map.of() : (Map<String, Object>) params;
        return new ApiErrorResponse(Instant.now(), status, error, code, message, p, path, fieldErrors);
    }

    public ApiErrorResponse build(int status, String error, ErrorCode code, String message, String path) {
        return build(status, error, code, message, Map.of(), List.of(), path);
    }
}
