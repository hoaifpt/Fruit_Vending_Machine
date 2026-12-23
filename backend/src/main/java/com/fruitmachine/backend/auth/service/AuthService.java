package com.fruitmachine.backend.auth.service;

import com.fruitmachine.backend.realtime.event.UserSessionsEndedEvent;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fruitmachine.backend.audit.service.AuditActions;
import com.fruitmachine.backend.audit.service.AuditWriter;
import com.fruitmachine.backend.auth.dto.ChangePasswordRequest;
import com.fruitmachine.backend.auth.dto.CurrentUserResponse;
import com.fruitmachine.backend.auth.dto.LoginRequest;
import com.fruitmachine.backend.auth.dto.LoginResponse;
import com.fruitmachine.backend.auth.dto.RefreshTokenRequest;
import com.fruitmachine.backend.auth.repository.RefreshTokenRepository;
import com.fruitmachine.backend.common.exception.BadRequestException;
import com.fruitmachine.backend.common.exception.UnauthorizedException;
import com.fruitmachine.backend.customerreport.ratelimit.SlidingWindowRateLimiter;
import com.fruitmachine.backend.customerreport.ratelimit.TooManyRequestsException;
import com.fruitmachine.backend.security.jwt.JwtService;
import com.fruitmachine.backend.security.permission.Permissions;
import com.fruitmachine.backend.security.user.AuthenticatedUser;
import com.fruitmachine.backend.security.user.CustomUserDetailsService;
import com.fruitmachine.backend.user.entity.Permission;
import com.fruitmachine.backend.user.entity.Role;
import com.fruitmachine.backend.user.repository.UserRepository;
import com.fruitmachine.backend.user.service.AccountCredentialPolicy;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Login, current user and (issue #141) the login session: a short access token (JWT, 15 min by default) and a refresh token that rotates on every
 * use. A refresh token presented again after its use revokes the whole session (stolen-token detection). Changing the password signs out every
 * other session.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AuthService {
    public static final String INVALID_REFRESH_TOKEN = "INVALID_REFRESH_TOKEN";
    /** Issue #200: 401 of a session that a newer login of the same ADMIN account ended. */
    public static final String SESSION_REPLACED = "SESSION_REPLACED";
    public static final String REFRESH_TOKEN_EXPIRED = "REFRESH_TOKEN_EXPIRED";
    public static final String TOO_MANY_ATTEMPTS = "TOO_MANY_ATTEMPTS";
    /** Wrong current passwords allowed per user within {@link #ATTEMPT_WINDOW}; the next attempt is 429 until the window passes. */
    public static final int MAX_WRONG_PASSWORDS = 5;
    public static final Duration ATTEMPT_WINDOW = Duration.ofMinutes(15);
    /** Issue #200: who may be signed in only once. A property of the role, not a permission. */
    private static final String SINGLE_SESSION_AUTHORITY = CustomUserDetailsService.ROLE_PREFIX + com.fruitmachine.backend.user.enums.RoleName.ADMIN.name();

    private final AuthenticationManager authenticationManager;
    private final JwtService tokens;
    private final UserRepository users;
    private final RefreshTokenService refreshTokens;
    private final RefreshTokenRepository refreshRows;
    private final CustomUserDetailsService userDetails;
    private final PasswordEncoder passwords;
    private final AccountCredentialPolicy policy;
    private final SlidingWindowRateLimiter limiter;
    private final AuditWriter audit;
    private final org.springframework.context.ApplicationEventPublisher events;
    private final SessionAudit sessions;
    private final LoginAttemptLimiter loginAttempts;
    private final com.fruitmachine.backend.auth.config.LoginLimitProperties loginLimit;

    @Transactional
    public LoginResponse login(LoginRequest request) {
        if (request.password().getBytes(StandardCharsets.UTF_8).length > 72) {
            throw BadRequestException.field("password", com.fruitmachine.backend.common.error.ErrorCode.TOO_LONG, Map.of("maxBytes", 72), "Password must not exceed 72 UTF-8 bytes");
        }
        // Issue #160 (B3): too many failures for the email or from the address: refused before the password is checked (one answer for every email).
        String emailKey = emailKey(request.email());
        String ip = audit.clientIp();
        String ipKey = ip == null ? null : "login-ip:" + ip;
        var wait = loginAttempts.blocked(emailKey).or(() -> ipKey == null ? java.util.Optional.empty() : loginAttempts.blocked(ipKey));
        if (wait.isPresent()) throw new TooManyRequestsException(wait.get(), TOO_MANY_ATTEMPTS + ": too many failed logins; try again later");
        org.springframework.security.core.Authentication authentication;
        try {
            authentication = authenticationManager.authenticate(UsernamePasswordAuthenticationToken.unauthenticated(request.email(), request.password()));
        } catch (org.springframework.security.core.AuthenticationException ex) {
            // Issue #155: an existing account gets a LOGIN_FAILED row (own transaction); the answer stays the same for every cause.
            sessions.loginFailed(request.email(), ex instanceof org.springframework.security.authentication.LockedException ? SessionAudit.LOCKED
                    : ex instanceof org.springframework.security.authentication.DisabledException ? SessionAudit.DISABLED : SessionAudit.WRONG_PASSWORD);
            if (loginAttempts.failed(emailKey, loginLimit.emailAttempts(), loginLimit.window())) {
                sessions.loginFailed(request.email(), SessionAudit.TOO_MANY_ATTEMPTS);
                log.warn("Login blocked for {} after {} failures (email sha256 prefix {})", loginLimit.window(), loginLimit.emailAttempts(),
                        RefreshTokenService.hash(emailKey).substring(0, 12));
            }
            if (ipKey != null && loginAttempts.failed(ipKey, loginLimit.ipAttempts(), loginLimit.window()))
                log.warn("Login blocked for {} after {} failures from one address (sha256 prefix {})", loginLimit.window(), loginLimit.ipAttempts(),
                        RefreshTokenService.hash(ipKey).substring(0, 12));
            throw ex;
        }
        loginAttempts.clear(emailKey);
        var user = (AuthenticatedUser) authentication.getPrincipal();
        // Issue #200: an ADMIN account has one session. Of two logins at once the later one wins.
        boolean single = user.getAuthorities().stream().anyMatch(a -> SINGLE_SESSION_AUTHORITY.equals(a.getAuthority()));
        if (single) users.lockForLogin(user.getId());
        var issued = refreshTokens.startFamily(user.getId());
        sessions.loggedIn(user.getId(), issued.familyId());
        if (single) endOtherSessions(user.getId(), issued.familyId());
        return pair(user, issued);
    }

    private void endOtherSessions(UUID userId, UUID current) {
        var others = refreshRows.openFamilies(userId).stream().filter(family -> !family.equals(current)).collect(java.util.stream.Collectors.toUnmodifiableSet());
        if (others.isEmpty()) return;
        refreshRows.lockOpenOf(others);
        // A session that ended by itself (logout, reuse) while this login waited for its rows keeps its reason and its audit row.
        var ended = others.stream().filter(family -> refreshRows.revokeFamily(family, RefreshTokenService.SIGNED_IN_ELSEWHERE, refreshTokens.now()) > 0)
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
        if (ended.isEmpty()) return;
        sessions.endedByUser(userId, ended, RefreshTokenService.SIGNED_IN_ELSEWHERE);
        events.publishEvent(new com.fruitmachine.backend.realtime.event.SessionsReplacedEvent(userId, ended));
    }

    /**
     * Issue #141: exchanges a refresh token for a new pair, in one transaction under the token's row lock. A revocation decided here is kept
     * although the answer is 401.
     */
    @Transactional(noRollbackFor = UnauthorizedException.class)
    public LoginResponse refresh(RefreshTokenRequest request) {
        var row = refreshRows.findForUpdateByTokenHash(RefreshTokenService.hash(request.refreshToken()))
                .orElseThrow(() -> invalid("unknown refresh token"));
        Instant now = refreshTokens.now();
        // Issue #200: the session, not only this row: a refresh running while the session was ended may have inserted a token that is not revoked.
        var ended = refreshRows.endReasons(row.getFamilyId());
        if (ended.contains(RefreshTokenService.SIGNED_IN_ELSEWHERE))
            throw new UnauthorizedException(SESSION_REPLACED + ": the account signed in elsewhere; sign in again");
        if (!ended.isEmpty()) throw invalid("the session was ended; sign in again");
        if (row.getUsedAt() != null || row.getRevokedAt() != null) {
            // Issue #155: the answer to the first refresh may have been lost; within the grace window the session goes on.
            LoginResponse again = withinGrace(row, now);
            if (again != null) return again;
            // A successor replaced within the grace window never reached the client, or arrives late: refused, the session stays.
            if (RefreshTokenService.SUPERSEDED.equals(row.getRevokeReason())) throw invalid("the refresh token was replaced; use the newest one");
            int revoked = refreshRows.revokeFamily(row.getFamilyId(), RefreshTokenService.REUSE_DETECTED, now);
            log.warn("Refresh token reused: user {}, family {} revoked ({} tokens)", row.getUserId(), row.getFamilyId(), revoked);
            if (revoked > 0) sessions.revoked(row.getUserId(), row.getFamilyId(), RefreshTokenService.REUSE_DETECTED);
            throw invalid("the refresh token was already used; sign in again");
        }
        if (!row.getExpiresAt().isAfter(now)) throw new UnauthorizedException(REFRESH_TOKEN_EXPIRED + ": the session ended; sign in again");
        AuthenticatedUser user = load(row.getUserId());
        if (unavailable(user)) throw accountUnavailable(row, now);
        row.setUsedAt(now);
        var issued = refreshTokens.next(row);
        row.setReplacedById(issued.id());
        refreshRows.flush();
        return pair(user, issued);
    }

    /**
     * Issue #155: a used token T sent again within JWT_REFRESH_REUSE_GRACE_SECONDS of its use, while neither T nor its session is revoked and
     * its successor S was never used (the session has not moved on): S is superseded and a new token N of the same session is issued
     * (T.replaced_by_id = N). The earlier pair cannot be sent again (only hashes are stored); a new pair is equivalent. Null otherwise.
     */
    private LoginResponse withinGrace(com.fruitmachine.backend.auth.entity.RefreshToken row, Instant now) {
        long grace = tokens.refreshReuseGraceSeconds();
        if (grace == 0 || row.getRevokedAt() != null || row.getUsedAt() == null || row.getReplacedById() == null) return null;
        if (!row.getUsedAt().isAfter(now.minusSeconds(grace)) || !row.getExpiresAt().isAfter(now)) return null;
        var successor = refreshRows.findForUpdateById(row.getReplacedById()).orElse(null);
        if (successor == null || successor.getUsedAt() != null || successor.getRevokedAt() != null) return null;
        AuthenticatedUser user = load(row.getUserId());
        if (unavailable(user)) throw accountUnavailable(row, now);
        successor.setRevokedAt(now);
        successor.setRevokeReason(RefreshTokenService.SUPERSEDED);
        var issued = refreshTokens.next(row);
        row.setReplacedById(issued.id());
        refreshRows.flush();
        log.info("Refresh token sent again within the grace window: user {}, family {}; a new pair was issued", row.getUserId(), row.getFamilyId());
        return pair(user, issued);
    }

    private AuthenticatedUser load(UUID userId) {
        try {
            return userDetails.loadUserById(userId);
        } catch (UsernameNotFoundException ex) {
            return null;
        }
    }

    private static boolean unavailable(AuthenticatedUser user) {
        return user == null || !user.isEnabled() || !user.isAccountNonLocked();
    }

    /** The session ends (ACCOUNT_UNAVAILABLE, audited); the caller throws the result. */
    private UnauthorizedException accountUnavailable(com.fruitmachine.backend.auth.entity.RefreshToken row, Instant now) {
        if (refreshRows.revokeFamily(row.getFamilyId(), RefreshTokenService.ACCOUNT_UNAVAILABLE, now) > 0)
            sessions.revoked(row.getUserId(), row.getFamilyId(), RefreshTokenService.ACCOUNT_UNAVAILABLE);
        return invalid("the account is unavailable");
    }

    /** Issue #141: ends the session of the token; an unknown or already revoked token changes nothing. */
    @Transactional
    public void logout(RefreshTokenRequest request) {
        refreshRows.findForUpdateByTokenHash(RefreshTokenService.hash(request.refreshToken())).ifPresent(row -> {
            // Issue #155: audited when it ends a session (a repeated logout, or one of a session ended before, changes nothing).
            if (!refreshRows.endReasons(row.getFamilyId()).isEmpty()) return;
            if (refreshRows.revokeFamily(row.getFamilyId(), RefreshTokenService.LOGOUT, refreshTokens.now()) > 0)
                sessions.loggedOut(row.getUserId(), row.getFamilyId());
        });
    }

    /**
     * Issue #141: the signed-in user changes their own password. Every refresh token of the user is revoked and access tokens issued before now
     * are refused; this device gets a new session. Five wrong current passwords within 15 minutes block the user for the rest of the window.
     */
    @Transactional
    @PreAuthorize(Permissions.IS_USER)
    public LoginResponse changePassword(ChangePasswordRequest request) {
        var principal = (AuthenticatedUser) SecurityContextHolder.getContext().getAuthentication().getPrincipal();
        String key = "password-change:" + principal.getId();
        limiter.peek(key, MAX_WRONG_PASSWORDS, ATTEMPT_WINDOW).ifPresent(wait -> {
            throw new TooManyRequestsException(wait, TOO_MANY_ATTEMPTS + ": too many wrong current passwords; try again later");
        });
        var user = users.findById(principal.getId()).orElseThrow(() -> new BadCredentialsException("Account is unavailable"));
        if (!passwords.matches(request.currentPassword(), user.getPasswordHash())) {
            limiter.record(key);
            throw BadRequestException.field("currentPassword", com.fruitmachine.backend.common.error.ErrorCode.CURRENT_PASSWORD_WRONG, Map.of(), "Mật khẩu hiện tại không đúng");
        }
        if (!request.newPassword().equals(request.confirmNewPassword()))
            throw BadRequestException.field("confirmNewPassword", com.fruitmachine.backend.common.error.ErrorCode.PASSWORD_MISMATCH, Map.of(), "Mật khẩu nhập lại không khớp");
        if (request.newPassword().equals(request.currentPassword()))
            throw BadRequestException.field("newPassword", com.fruitmachine.backend.common.error.ErrorCode.PASSWORD_UNCHANGED, Map.of(), "Mật khẩu mới phải khác mật khẩu hiện tại");
        try {
            policy.validateNewPassword(request.newPassword());
        } catch (IllegalArgumentException ex) {
            throw new BadRequestException(com.fruitmachine.backend.common.error.ErrorCode.VALIDATION_FAILED, Map.of(), "Request validation failed", java.util.List.of(policy.passwordError("newPassword", ex.getMessage())));
        }
        Instant now = refreshTokens.now();
        Instant changedAt = now.truncatedTo(ChronoUnit.SECONDS);
        user.setPasswordHash(passwords.encode(request.newPassword()));
        user.setPasswordChangedAt(changedAt);
        // Issue #160: a temporary password is now replaced.
        user.setMustChangePassword(false);
        users.flush();
        sessions.revokingAll(user.getId(), RefreshTokenService.PASSWORD_CHANGED);
        int revoked = refreshRows.revokeUser(user.getId(), RefreshTokenService.PASSWORD_CHANGED, now);
        audit.write(AuditActions.PASSWORD_CHANGED, AuditActions.USER, user.getId(), null,
                JsonNodeFactory.instance.objectNode().put("passwordChangedAt", changedAt.toString()).put("revokedRefreshTokens", revoked));
        events.publishEvent(new UserSessionsEndedEvent(user.getId()));
        // Issue #143: the user is told by email (after the commit).
        events.publishEvent(new com.fruitmachine.backend.auth.mail.PasswordMailEvent(com.fruitmachine.backend.auth.mail.PasswordMailEvent.Kind.CHANGED,
                user.getId(), user.getEmail(), null, changedAt));
        var current = userDetails.loadUserById(user.getId());
        return pair(current, refreshTokens.startFamily(user.getId()));
    }

    /** Issue #104: the caller's profile, roles and permissions, read from the database (never from the JWT claims). */
    @Transactional(readOnly = true)
    @PreAuthorize(Permissions.IS_USER)
    public CurrentUserResponse me() {
        var principal = (AuthenticatedUser) SecurityContextHolder.getContext().getAuthentication().getPrincipal();
        var user = users.findWithAuthoritiesById(principal.getId())
                .orElseThrow(() -> new BadCredentialsException("Account is unavailable"));
        return new CurrentUserResponse(user.getId(), user.getEmail(), user.getFullName(),
                user.getRoles().stream().map(Role::getName).sorted().toList(),
                user.getRoles().stream().flatMap(role -> role.getPermissions().stream()).map(Permission::getCode).distinct().sorted().toList(),
                user.isMustChangePassword());
    }

    /** Issue #160: the failure window of an email (trimmed, lower case; unknown emails too). */
    public static String emailKey(String email) {
        return "login-email:" + (email == null ? "" : email.strip().toLowerCase(java.util.Locale.ROOT));
    }

    private LoginResponse pair(AuthenticatedUser user, RefreshTokenService.Issued refresh) {
        return new LoginResponse(tokens.generateToken(user, refresh.familyId()), "Bearer", tokens.expirationSeconds(), refresh.token(), refresh.familyExpiresAt(),
                user.isMustChangePassword());
    }

    private static UnauthorizedException invalid(String reason) {
        return new UnauthorizedException(INVALID_REFRESH_TOKEN + ": " + reason);
    }
}
