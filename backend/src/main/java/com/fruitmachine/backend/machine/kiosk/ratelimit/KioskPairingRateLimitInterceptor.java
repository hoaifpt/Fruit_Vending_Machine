package com.fruitmachine.backend.machine.kiosk.ratelimit;

import com.fruitmachine.backend.customerreport.ratelimit.ClientIpResolver;
import com.fruitmachine.backend.customerreport.ratelimit.SlidingWindowRateLimiter;
import com.fruitmachine.backend.customerreport.ratelimit.TooManyRequestsException;
import com.fruitmachine.backend.machine.kiosk.config.KioskProperties;
import com.fruitmachine.backend.machine.kiosk.service.KioskPairingService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Duration;
import lombok.RequiredArgsConstructor;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * Issue #78: pairing attempts are limited before the body is read: 5 per minute per client address, and every attempt is refused
 * while 30 attempts failed in the last 10 minutes (globally), which makes brute force of a 40-bit code within its 10-minute life
 * infeasible. Created by KioskWebConfig (not a bean).
 */
@RequiredArgsConstructor
public class KioskPairingRateLimitInterceptor implements HandlerInterceptor {
    private static final Duration MINUTE = Duration.ofMinutes(1);
    private static final Duration TEN_MINUTES = Duration.ofMinutes(10);
    private final SlidingWindowRateLimiter limiter;
    private final ClientIpResolver clients;
    private final KioskProperties properties;

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!"POST".equalsIgnoreCase(request.getMethod())) return true;
        limiter.peek(KioskPairingService.FAILED_KEY, properties.pairing().failedPerTenMinutes(), TEN_MINUTES).ifPresent(wait -> {
            throw new TooManyRequestsException(wait);
        });
        limiter.tryAcquire("kiosk-pairing:" + clients.resolve(request), properties.pairing().attemptsPerMinute(), MINUTE).ifPresent(wait -> {
            throw new TooManyRequestsException(wait);
        });
        return true;
    }
}
