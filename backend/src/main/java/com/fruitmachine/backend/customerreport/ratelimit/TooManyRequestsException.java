package com.fruitmachine.backend.customerreport.ratelimit;

import com.fruitmachine.backend.common.error.ApiException;
import com.fruitmachine.backend.common.error.ErrorCode;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;

/** 429 with a Retry-After header (whole seconds). Issue #147: params.retryAfterSeconds too. */
public class TooManyRequestsException extends ApiException {
    private final long retryAfterSeconds;

    public TooManyRequestsException(Duration retryAfter) {
        this(retryAfter, "Too many requests; try again later");
    }

    /** Issue #141: with a message of its own (code first). */
    public TooManyRequestsException(Duration retryAfter, String message) {
        this(seconds(retryAfter), message);
    }

    private TooManyRequestsException(long seconds, String message) {
        super(null, Map.of("retryAfterSeconds", seconds), message, List.of());
        this.retryAfterSeconds = seconds;
    }

    private static long seconds(Duration retryAfter) {
        return Math.max(1, (retryAfter.toMillis() + 999) / 1000);
    }

    public long retryAfterSeconds() {
        return retryAfterSeconds;
    }

    @Override
    public HttpStatus status() {
        return HttpStatus.TOO_MANY_REQUESTS;
    }

    @Override
    public HttpHeaders headers() {
        HttpHeaders headers = new HttpHeaders();
        headers.set(HttpHeaders.RETRY_AFTER, Long.toString(retryAfterSeconds));
        return headers;
    }
}
