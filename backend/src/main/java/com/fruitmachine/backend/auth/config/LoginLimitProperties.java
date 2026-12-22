package com.fruitmachine.backend.auth.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Issue #160 (B3): failed logins allowed per email and per client address within the window; then blocked for one window. */
@ConfigurationProperties("app.auth.login-limit")
public record LoginLimitProperties(Integer emailAttempts, Integer ipAttempts, Duration window) {
    public LoginLimitProperties {
        if (emailAttempts == null) emailAttempts = 5;
        if (ipAttempts == null) ipAttempts = 20;
        if (window == null) window = Duration.ofMinutes(15);
        if (emailAttempts < 1 || ipAttempts < 1 || window.isNegative() || window.isZero())
            throw new IllegalStateException("app.auth.login-limit values must be positive");
    }
}
