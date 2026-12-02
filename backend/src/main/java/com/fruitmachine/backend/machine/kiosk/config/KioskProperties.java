package com.fruitmachine.backend.machine.kiosk.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Issue #78: kiosk pairing and per-credential rate limits (in memory, one backend instance). Invalid values fail startup.
 * pairing.secret is the HMAC key of pairing code hashes (KIOSK_PAIRING_SECRET); blank = random per start (codes do not survive a restart).
 */
@ConfigurationProperties("app.kiosk")
public record KioskProperties(@DefaultValue Pairing pairing, @DefaultValue RateLimit rateLimit) {

    public record Pairing(@DefaultValue("PT10M") Duration ttl, @DefaultValue("") String secret, @DefaultValue("5") int attemptsPerMinute,
            @DefaultValue("30") int failedPerTenMinutes) {
        public Pairing {
            if (ttl == null || ttl.isZero() || ttl.isNegative() || ttl.compareTo(Duration.ofMinutes(30)) > 0)
                throw new IllegalArgumentException("app.kiosk.pairing.ttl must be positive and at most PT30M");
            if (attemptsPerMinute < 1 || failedPerTenMinutes < 1) throw new IllegalArgumentException("app.kiosk.pairing limits must be at least 1");
            secret = secret == null ? "" : secret;
        }
    }

    /** Requests per minute per kiosk credential. */
    public record RateLimit(@DefaultValue("10") int createOrder, @DefaultValue("10") int createPayment, @DefaultValue("20") int cancelOrder,
            @DefaultValue("120") int read) {
        public RateLimit {
            if (createOrder < 1 || createPayment < 1 || cancelOrder < 1 || read < 1) throw new IllegalArgumentException("app.kiosk.rate-limit values must be at least 1");
        }
    }
}
