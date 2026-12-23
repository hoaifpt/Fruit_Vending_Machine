package com.fruitmachine.backend.security.jwt;

import com.fruitmachine.backend.security.user.AuthenticatedUser;
import com.fruitmachine.backend.security.user.CustomUserDetailsService;
import com.fruitmachine.backend.auth.repository.RefreshTokenRepository;
import com.fruitmachine.backend.auth.service.RefreshTokenService;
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
    private final RefreshTokenRepository sessions;

    /** @param sessionId the login session of the token; null for a token issued before issue #200 */
    public record Access(AuthenticatedUser user, UUID sessionId, Instant expiresAt) { }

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
        // Issue #200: the session itself, read every time: a logout or a newer login of an ADMIN ends the access token at once.
        UUID sessionId = JwtService.sessionId(claims);
        if (sessionId != null) {
            var ended = sessions.endReasons(sessionId);
            if (ended.contains(RefreshTokenService.SIGNED_IN_ELSEWHERE)) throw new SessionReplacedException();
            if (!ended.isEmpty()) throw new BadCredentialsException("The session was ended");
        }
        user.eraseCredentials();
        return new Access(user, sessionId, claims.getExpirationTime().toInstant());
    }
}
