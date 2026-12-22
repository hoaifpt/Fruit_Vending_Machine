package com.fruitmachine.backend.security.jwt;

import com.fruitmachine.backend.security.user.AuthenticatedUser;
import com.fruitmachine.backend.security.user.CustomUserDetailsService;
import java.time.Instant;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.security.authentication.BadCredentialsException;

/**
 * The one check of an access token (issue #183), for REST requests and the realtime channel: signature and expiry, then the account as it is
 * now. The caller decides about {@link AuthenticatedUser#isMustChangePassword()}.
 */
@RequiredArgsConstructor
public class AccessTokenAuthenticator {
    private final JwtService tokens;
    private final CustomUserDetailsService users;

    public record Access(AuthenticatedUser user, Instant expiresAt) { }

    /** @throws org.springframework.security.core.AuthenticationException when the token or the account is not acceptable */
    public Access authenticate(String token) {
        var claims = tokens.validateToken(token);
        var user = users.loadUserById(UUID.fromString(claims.getSubject()));
        if (!user.isEnabled() || !user.isAccountNonLocked()) {
            throw new BadCredentialsException("Account is unavailable");
        }
        // Issue #141: a password change signs out every access token issued before it.
        if (user.getPasswordChangedAt() != null && claims.getIssueTime().toInstant().isBefore(user.getPasswordChangedAt())) {
            throw new BadCredentialsException("Access token issued before the last password change");
        }
        user.eraseCredentials();
        return new Access(user, claims.getExpirationTime().toInstant());
    }
}
