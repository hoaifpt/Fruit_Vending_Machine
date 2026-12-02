package com.fruitmachine.backend.machine.kiosk.ratelimit;

import com.fruitmachine.backend.customerreport.ratelimit.SlidingWindowRateLimiter;
import com.fruitmachine.backend.customerreport.ratelimit.TooManyRequestsException;
import com.fruitmachine.backend.machine.kiosk.config.KioskProperties;
import com.fruitmachine.backend.security.kiosk.AuthenticatedKiosk;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * Issue #78: per-credential limits on /api/v1/kiosk/** so a leaked key cannot flood the machine: create order 10 per minute, create
 * payment 10, cancel 20, everything else 120 (the kiosk polls every 2-3 s). Exceeded: 429 + Retry-After and at most one WARN per
 * credential per minute naming the key prefix only. Created by KioskWebConfig (not a bean).
 */
@Slf4j
public class KioskRateLimitInterceptor implements HandlerInterceptor {
    private static final Duration MINUTE = Duration.ofMinutes(1);
    private final SlidingWindowRateLimiter limiter;
    private final KioskProperties properties;
    private final Clock clock;
    private final Map<UUID, Instant> warned = new ConcurrentHashMap<>();

    public KioskRateLimitInterceptor(SlidingWindowRateLimiter limiter, KioskProperties properties, Clock clock) {
        this.limiter = limiter;
        this.properties = properties;
        this.clock = clock;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !(authentication.getPrincipal() instanceof AuthenticatedKiosk kiosk)) return true;
        String path = request.getRequestURI().substring(request.getContextPath().length());
        boolean post = "POST".equalsIgnoreCase(request.getMethod());
        var limits = properties.rateLimit();
        String bucket;
        int limit;
        if (post && path.equals("/api/v1/kiosk/orders")) {
            bucket = "order";
            limit = limits.createOrder();
        } else if (post && path.matches("/api/v1/kiosk/orders/[^/]+/payments")) {
            bucket = "payment";
            limit = limits.createPayment();
        } else if (post && path.matches("/api/v1/kiosk/orders/[^/]+/cancel")) {
            bucket = "cancel";
            limit = limits.cancelOrder();
        } else {
            bucket = "read";
            limit = limits.read();
        }
        limiter.tryAcquire("kiosk:" + kiosk.credentialId() + ":" + bucket, limit, MINUTE).ifPresent(wait -> {
            warnOnce(kiosk, bucket);
            throw new TooManyRequestsException(wait);
        });
        return true;
    }

    private void warnOnce(AuthenticatedKiosk kiosk, String bucket) {
        Instant now = clock.instant();
        Instant previous = warned.get(kiosk.credentialId());
        if (previous != null && Duration.between(previous, now).compareTo(MINUTE) < 0) return;
        warned.put(kiosk.credentialId(), now);
        log.warn("Kiosk rate limit reached ({}) for machine {}, key prefix {}", bucket, kiosk.machineCode(), kiosk.keyPrefix());
    }
}
