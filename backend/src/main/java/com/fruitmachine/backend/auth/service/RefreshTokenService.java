package com.fruitmachine.backend.auth.service;

import com.fruitmachine.backend.audit.service.AuditWriter;
import com.fruitmachine.backend.auth.entity.RefreshToken;
import com.fruitmachine.backend.auth.repository.RefreshTokenRepository;
import com.fruitmachine.backend.security.jwt.JwtService;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.HexFormat;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * Issue #141: refresh tokens. A token is 32 random bytes, base64url (43 characters), opaque; only its SHA-256 hex is stored. All tokens of
 * one login session share a family and its absolute end. Tokens are never logged, audited or put in error messages.
 */
@Service
@RequiredArgsConstructor
public class RefreshTokenService {
    public static final String LOGOUT = "LOGOUT";
    public static final String REUSE_DETECTED = "REUSE_DETECTED";
    public static final String PASSWORD_CHANGED = "PASSWORD_CHANGED";
    /** Issue #143. */
    public static final String PASSWORD_RESET = "PASSWORD_RESET";
    public static final String ACCOUNT_UNAVAILABLE = "ACCOUNT_UNAVAILABLE";
    /** Issue #155: a successor replaced because its predecessor was sent again within the grace window. */
    public static final String SUPERSEDED = "SUPERSEDED";
    /** Issue #200: a newer login of the same ADMIN account. */
    public static final String SIGNED_IN_ELSEWHERE = "SIGNED_IN_ELSEWHERE";

    private static final SecureRandom RANDOM = new SecureRandom();

    private final RefreshTokenRepository tokens;
    private final JwtService jwt;
    private final Clock clock;
    private final AuditWriter audit;

    /** A token, its row and the end of its family. */
    public record Issued(UUID id, UUID familyId, String token, Instant familyExpiresAt) { }

    /** A new login session: a new family that ends {@code JWT_REFRESH_EXPIRATION_SECONDS} from now. */
    @Transactional(propagation = Propagation.MANDATORY)
    public Issued startFamily(UUID userId) {
        Instant now = now();
        return issue(userId, UUID.randomUUID(), now.plusSeconds(jwt.refreshExpirationSeconds()), now);
    }

    /** The next token of a family, with the family's end unchanged. */
    @Transactional(propagation = Propagation.MANDATORY)
    public Issued next(RefreshToken previous) {
        return issue(previous.getUserId(), previous.getFamilyId(), previous.getExpiresAt(), now());
    }

    private Issued issue(UUID userId, UUID familyId, Instant familyExpiresAt, Instant now) {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        var row = new RefreshToken();
        row.setId(UUID.randomUUID());
        row.setUserId(userId);
        row.setFamilyId(familyId);
        row.setTokenHash(hash(token));
        row.setExpiresAt(familyExpiresAt);
        row.setCreatedAt(now);
        row.setUserAgent(userAgent());
        row.setIpAddress(audit.clientIp());
        tokens.saveAndFlush(row);
        return new Issued(row.getId(), familyId, token, familyExpiresAt);
    }

    public static String hash(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is unavailable", ex);
        }
    }

    Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }

    private static String userAgent() {
        if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes)) return null;
        String agent = attributes.getRequest().getHeader("User-Agent");
        if (agent == null || agent.isBlank()) return null;
        return agent.length() > 255 ? agent.substring(0, 255) : agent;
    }
}
