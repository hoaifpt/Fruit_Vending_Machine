package com.fruitmachine.backend.auth.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Issue #143. {@code url}: the web page that sets a new password (PASSWORD_RESET_URL), the token is added as {@code ?token=}; {@code mailFrom}:
 * the sender (MAIL_FROM). Both are required in the prod profile (staging included).
 */
@ConfigurationProperties("app.password-reset")
public record PasswordResetProperties(@DefaultValue("") String url, @DefaultValue("PT15M") Duration lifetime,
        @DefaultValue("FreshVend <no-reply@freshvend.vn>") String mailFrom) {
}
