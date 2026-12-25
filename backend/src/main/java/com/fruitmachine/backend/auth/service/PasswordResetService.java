package com.fruitmachine.backend.auth.service;

import com.fruitmachine.backend.realtime.event.UserSessionsEndedEvent;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fruitmachine.backend.audit.service.AuditActions;
import com.fruitmachine.backend.audit.service.AuditWriter;
import com.fruitmachine.backend.auth.config.PasswordResetProperties;
import com.fruitmachine.backend.auth.dto.ForgotPasswordRequest;
import com.fruitmachine.backend.auth.dto.ResetPasswordRequest;
import com.fruitmachine.backend.auth.dto.ResetTokenRequest;
import com.fruitmachine.backend.auth.dto.ResetTokenResponse;
import com.fruitmachine.backend.auth.entity.PasswordResetToken;
import com.fruitmachine.backend.auth.mail.PasswordMailEvent;
import com.fruitmachine.backend.auth.repository.PasswordResetTokenRepository;
import com.fruitmachine.backend.auth.repository.RefreshTokenRepository;
import com.fruitmachine.backend.common.exception.BadRequestException;
import com.fruitmachine.backend.customerreport.ratelimit.SlidingWindowRateLimiter;
import com.fruitmachine.backend.customerreport.ratelimit.TooManyRequestsException;
import com.fruitmachine.backend.user.entity.User;
import com.fruitmachine.backend.user.enums.UserStatus;
import com.fruitmachine.backend.user.repository.UserRepository;
import com.fruitmachine.backend.user.service.AccountCredentialPolicy;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * Issue #143: forgot password. A reset link (one-time token, 15 minutes) goes to the account's email; the answer never says whether the email is
 * registered. A reset changes the password, ends every session (refresh tokens revoked, older access tokens refused) and tells the user by email;
 * it signs nobody in. Tokens are stored as SHA-256 only and never logged.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PasswordResetService {
    public static final String INVALID_RESET_TOKEN = "INVALID_RESET_TOKEN";
    public static final String TOO_MANY_REQUESTS = "TOO_MANY_REQUESTS";
    public static final String ACCEPTED_MESSAGE = "Nếu email đã đăng ký, bạn sẽ nhận được hướng dẫn trong vài phút";
    /** Per email: at most 3 links an hour (further requests are answered alike and create nothing). */
    public static final int EMAIL_LIMIT = 3;
    public static final Duration EMAIL_WINDOW = Duration.ofHours(1);
    /** Per client address: 10 requests (forgot) / 10 attempts (verify + reset) within 15 minutes, then 429. */
    public static final int IP_LIMIT = 10;
    public static final Duration IP_WINDOW = Duration.ofMinutes(15);

    private static final SecureRandom RANDOM = new SecureRandom();

    private final UserRepository users;
    private final PasswordResetTokenRepository resets;
    private final RefreshTokenRepository refreshTokens;
    private final PasswordEncoder passwords;
    private final AccountCredentialPolicy policy;
    private final SlidingWindowRateLimiter limiter;
    private final PasswordResetProperties properties;
    private final AuditWriter audit;
    private final ApplicationEventPublisher events;
    private final Clock clock;
    /** The client behind Caddy (trusted proxies, REPORT_TRUSTED_PROXIES), as for the public report form. */
    private final com.fruitmachine.backend.customerreport.ratelimit.ClientIpResolver clientIps;
    private final SessionAudit sessions;
    private final com.fruitmachine.backend.auth.mail.MailTransport transport;
    private final LoginAttemptLimiter loginAttempts;

    /** Issue #160: a link sent by an Administrator lasts longer (the user may not read mail within 15 minutes). */
    public static final java.time.Duration ADMIN_LINK_LIFETIME = java.time.Duration.ofHours(24);
    /** Issue #160: temporary passwords: letters and digits without look-alikes (0 O o 1 l I). */
    private static final String TEMPORARY_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnpqrstuvwxyz23456789";
    private static final int TEMPORARY_LENGTH = 16;

    /**
     * Issue #160 (B2b): an Administrator resets another user's password. Both methods end every session of the user and invalidate their open
     * links, clear the email's failed-login window and write USER_PASSWORD_RESET (method only). EMAIL: a 24-hour link, the password unchanged until
     * it is used. TEMPORARY: a generated password, returned once, to be changed at the next login.
     */
    @Transactional
    @org.springframework.security.access.prepost.PreAuthorize(com.fruitmachine.backend.security.permission.Permissions.HAS_USER_WRITE)
    public com.fruitmachine.backend.auth.dto.AdminPasswordResetResponse adminReset(UUID userId, com.fruitmachine.backend.auth.dto.AdminPasswordResetRequest request) {
        UUID actorId = AuditWriter.currentUserId();
        if (userId.equals(actorId))
            throw new BadRequestException(com.fruitmachine.backend.common.error.ErrorCode.SELF_PASSWORD_RESET, Map.of(),
                    "SELF_PASSWORD_RESET: use change password for your own account");
        User user = users.findById(userId).orElseThrow(() -> new com.fruitmachine.backend.common.exception.ResourceNotFoundException("User not found"));
        if (user.getStatus() == UserStatus.INACTIVE)
            throw new com.fruitmachine.backend.common.exception.ConflictException(com.fruitmachine.backend.common.error.ErrorCode.USER_INACTIVE, Map.of(),
                    "USER_INACTIVE: the account is INACTIVE");
        var method = request.method();
        if (method == com.fruitmachine.backend.auth.dto.AdminPasswordResetRequest.Method.EMAIL && (user.getEmail() == null || transport.stub()))
            throw new com.fruitmachine.backend.common.exception.ConflictException(com.fruitmachine.backend.common.error.ErrorCode.MAIL_NOT_CONFIGURED, Map.of(),
                    "MAIL_NOT_CONFIGURED: email cannot be sent; use a temporary password");
        Instant now = now();
        resets.invalidateOpen(user.getId(), now);
        sessions.revokingAll(user.getId(), RefreshTokenService.PASSWORD_RESET);
        refreshTokens.revokeUser(user.getId(), RefreshTokenService.PASSWORD_RESET, now);
        events.publishEvent(new UserSessionsEndedEvent(user.getId()));
        loginAttempts.clear(AuthService.emailKey(user.getEmail()));
        audit.write(AuditActions.USER_PASSWORD_RESET, AuditActions.USER, user.getId(), null,
                com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode().put("method", method.name()));
        if (method == com.fruitmachine.backend.auth.dto.AdminPasswordResetRequest.Method.EMAIL) {
            byte[] bytes = new byte[32];
            RANDOM.nextBytes(bytes);
            String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
            var row = new PasswordResetToken();
            row.setId(UUID.randomUUID());
            row.setUserId(user.getId());
            row.setTokenHash(RefreshTokenService.hash(token));
            row.setCreatedAt(now);
            row.setExpiresAt(now.plus(ADMIN_LINK_LIFETIME));
            row.setIssuedBy(actorId);
            row.setRequestedIp(clientIp());
            row.setRequestedUserAgent(userAgent());
            resets.saveAndFlush(row);
            events.publishEvent(new PasswordMailEvent(PasswordMailEvent.Kind.ADMIN_RESET_LINK, user.getId(), user.getEmail(), token, row.getExpiresAt()));
            return new com.fruitmachine.backend.auth.dto.AdminPasswordResetResponse(method, row.getExpiresAt(), null);
        }
        StringBuilder temporary = new StringBuilder(TEMPORARY_LENGTH);
        for (int i = 0; i < TEMPORARY_LENGTH; i++) temporary.append(TEMPORARY_ALPHABET.charAt(RANDOM.nextInt(TEMPORARY_ALPHABET.length())));
        Instant changedAt = now.truncatedTo(ChronoUnit.SECONDS);
        // The revocations above clear the persistence context: change a managed row.
        user = users.findById(user.getId()).orElseThrow();
        user.setPasswordHash(passwords.encode(temporary));
        user.setPasswordChangedAt(changedAt);
        user.setMustChangePassword(true);
        users.flush();
        if (user.getEmail() != null)
            events.publishEvent(new PasswordMailEvent(PasswordMailEvent.Kind.ADMIN_TEMPORARY, user.getId(), user.getEmail(), null, changedAt));
        return new com.fruitmachine.backend.auth.dto.AdminPasswordResetResponse(method, null, temporary.toString());
    }

    @Transactional
    public void request(ForgotPasswordRequest request) {
        String ip = clientIp();
        limit("password-forgot-ip:", ip);
        // Over the per-email limit: the same answer, nothing created.
        if (limiter.tryAcquire("password-forgot-email:" + request.email(), EMAIL_LIMIT, EMAIL_WINDOW).isPresent()) return;
        User user = users.findByEmail(request.email()).filter(u -> u.getStatus() == UserStatus.ACTIVE).orElse(null);
        if (user == null) return;
        Instant now = now();
        resets.invalidateOpen(user.getId(), now);
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        var row = new PasswordResetToken();
        row.setId(UUID.randomUUID());
        row.setUserId(user.getId());
        row.setTokenHash(RefreshTokenService.hash(token));
        row.setCreatedAt(now);
        row.setExpiresAt(now.plus(properties.lifetime()));
        row.setRequestedIp(ip);
        row.setRequestedUserAgent(userAgent());
        resets.saveAndFlush(row);
        events.publishEvent(new PasswordMailEvent(PasswordMailEvent.Kind.RESET_LINK, user.getId(), user.getEmail(), token, row.getExpiresAt()));
    }

    /** The link still works: until when. Otherwise 400 INVALID_RESET_TOKEN (one answer for every reason). */
    @Transactional(readOnly = true)
    public ResetTokenResponse verify(ResetTokenRequest request) {
        limit("password-reset-ip:", clientIp());
        var row = resets.findByTokenHash(RefreshTokenService.hash(request.token())).orElseThrow(PasswordResetService::invalid);
        requireUsable(row, now());
        return new ResetTokenResponse(row.getExpiresAt());
    }

    @Transactional
    public void reset(ResetPasswordRequest request) {
        limit("password-reset-ip:", clientIp());
        var row = resets.findForUpdateByTokenHash(RefreshTokenService.hash(request.token())).orElseThrow(PasswordResetService::invalid);
        Instant now = now();
        User user = requireUsable(row, now);
        if (!request.newPassword().equals(request.confirmNewPassword()))
            throw BadRequestException.field("confirmNewPassword", com.fruitmachine.backend.common.error.ErrorCode.PASSWORD_MISMATCH, Map.of(), "Mật khẩu nhập lại không khớp");
        try {
            policy.validateNewPassword(request.newPassword());
        } catch (IllegalArgumentException ex) {
            throw new BadRequestException(com.fruitmachine.backend.common.error.ErrorCode.VALIDATION_FAILED, Map.of(), "Request validation failed", java.util.List.of(policy.passwordError("newPassword", ex.getMessage())));
        }
        // As for change-password: the password in use (also a temporary one) cannot be chosen again; the link stays usable.
        if (passwords.matches(request.newPassword(), user.getPasswordHash()))
            throw BadRequestException.field("newPassword", com.fruitmachine.backend.common.error.ErrorCode.PASSWORD_UNCHANGED, Map.of(), "Mật khẩu mới phải khác mật khẩu trước đó");
        Instant changedAt = now.truncatedTo(ChronoUnit.SECONDS);
        user.setPasswordHash(passwords.encode(request.newPassword()));
        user.setPasswordChangedAt(changedAt);
        // Issue #160: a link (own request or sent by an Administrator) replaces a temporary password too.
        user.setMustChangePassword(false);
        users.flush();
        row.setUsedAt(now);
        resets.flush();
        resets.invalidateOpen(user.getId(), now);
        sessions.revokingAll(user.getId(), RefreshTokenService.PASSWORD_RESET);
        int revoked = refreshTokens.revokeUser(user.getId(), RefreshTokenService.PASSWORD_RESET, now);
        audit.writeAs(users.getReferenceById(user.getId()), AuditActions.PASSWORD_RESET, AuditActions.USER, user.getId(), null,
                JsonNodeFactory.instance.objectNode().put("passwordChangedAt", changedAt.toString()).put("revokedRefreshTokens", revoked), true);
        events.publishEvent(new UserSessionsEndedEvent(user.getId()));
        events.publishEvent(new PasswordMailEvent(PasswordMailEvent.Kind.CHANGED, user.getId(), user.getEmail(), null, changedAt));
    }

    private User requireUsable(PasswordResetToken row, Instant now) {
        if (row.getUsedAt() != null || row.getInvalidatedAt() != null || !row.getExpiresAt().isAfter(now)) throw invalid();
        return users.findById(row.getUserId()).filter(u -> u.getStatus() == UserStatus.ACTIVE).orElseThrow(PasswordResetService::invalid);
    }

    private void limit(String prefix, String ip) {
        String key = prefix + (ip == null ? "unknown" : ip);
        limiter.tryAcquire(key, IP_LIMIT, IP_WINDOW).ifPresent(wait -> {
            log.warn("Password reset rate limit reached ({}): client {}", prefix.substring(0, prefix.length() - 1),
                    RefreshTokenService.hash(ip == null ? "unknown" : ip).substring(0, 12));
            throw new TooManyRequestsException(wait, TOO_MANY_REQUESTS + ": too many requests; try again later");
        });
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }

    private static BadRequestException invalid() {
        return new BadRequestException(INVALID_RESET_TOKEN + ": the link is invalid or has expired; ask for a new one");
    }

    private String clientIp() {
        if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes)) return null;
        String ip = clientIps.resolve(attributes.getRequest());
        return ip == null || ip.isBlank() ? null : ip;
    }

    private static String userAgent() {
        if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes)) return null;
        String agent = attributes.getRequest().getHeader("User-Agent");
        if (agent == null || agent.isBlank()) return null;
        return agent.length() > 255 ? agent.substring(0, 255) : agent;
    }
}
