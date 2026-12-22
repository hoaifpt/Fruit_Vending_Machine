package com.fruitmachine.backend.auth.mail;

import java.time.Instant;
import java.util.UUID;

/**
 * Issue #143: an email to send after the transaction committed. RESET_LINK carries the token (for the link only); CHANGED tells the user their
 * password changed. toString never shows the address or the token.
 */
public record PasswordMailEvent(Kind kind, UUID userId, String email, String token, Instant at) {
    /** Issue #160: ADMIN_RESET_LINK (24-hour link sent by an Administrator), ADMIN_TEMPORARY (a temporary password was set; never in the mail). */
    public enum Kind { RESET_LINK, CHANGED, ADMIN_RESET_LINK, ADMIN_TEMPORARY }

    @Override
    public String toString() {
        return "PasswordMailEvent[kind=" + kind + ", userId=" + userId + ", email=REDACTED, token=REDACTED, at=" + at + "]";
    }
}
