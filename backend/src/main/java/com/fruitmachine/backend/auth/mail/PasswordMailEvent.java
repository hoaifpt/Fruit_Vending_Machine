package com.fruitmachine.backend.auth.mail;

import java.time.Instant;
import java.util.UUID;

/**
 * Issue #143: an email to send after the transaction committed. RESET_LINK carries the token (for the link only); CHANGED tells the user their
 * password changed. toString never shows the address or the token.
 */
public record PasswordMailEvent(Kind kind, UUID userId, String email, String token, Instant at) {
    public enum Kind { RESET_LINK, CHANGED }

    @Override
    public String toString() {
        return "PasswordMailEvent[kind=" + kind + ", userId=" + userId + ", email=REDACTED, token=REDACTED, at=" + at + "]";
    }
}
