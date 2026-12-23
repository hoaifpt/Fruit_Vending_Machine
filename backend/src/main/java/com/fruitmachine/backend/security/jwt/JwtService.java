package com.fruitmachine.backend.security.jwt;

import com.fruitmachine.backend.security.user.AuthenticatedUser;
import com.fruitmachine.backend.security.user.CustomUserDetailsService;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.crypto.MACVerifier;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.text.ParseException;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.Date;
import java.util.UUID;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.stereotype.Service;

@Service
public class JwtService {
    static final String SESSION_ID = "sid";

    private final byte[] key;
    private final long expirationSeconds;
    private final long refreshExpirationSeconds;
    private final long reuseGraceSeconds;
    private final Clock clock;

    public JwtService(JwtProperties properties, Clock clock) {
        this.clock = clock;
        try {
            key = Base64.getDecoder().decode(properties.secret() == null ? "" : properties.secret());
        } catch (IllegalArgumentException ex) {
            throw new IllegalStateException("JWT_SECRET must be valid Base64 (minimum 32 decoded bytes)");
        }
        if (key.length < 32) {
            throw new IllegalStateException("JWT_SECRET must contain at least 32 cryptographically random decoded bytes");
        }
        expirationSeconds = properties.expirationSeconds();
        if (expirationSeconds < 1 || expirationSeconds > 86400) {
            throw new IllegalStateException("JWT_EXPIRATION_SECONDS must be between 1 and 86400");
        }
        refreshExpirationSeconds = properties.refreshSeconds();
        if (refreshExpirationSeconds < 3600 || refreshExpirationSeconds > 2592000) {
            throw new IllegalStateException("JWT_REFRESH_EXPIRATION_SECONDS must be between 3600 and 2592000");
        }
        reuseGraceSeconds = properties.reuseGraceSeconds();
        if (reuseGraceSeconds < 0 || reuseGraceSeconds > 300) {
            throw new IllegalStateException("JWT_REFRESH_REUSE_GRACE_SECONDS must be between 0 and 300");
        }
    }

    /** @param sessionId the login session (token family) it belongs to: claim sid (issue #200) */
    public String generateToken(AuthenticatedUser user, UUID sessionId) {
        Instant now = clock.instant().truncatedTo(ChronoUnit.SECONDS);
        JWTClaimsSet claims = new JWTClaimsSet.Builder().subject(user.getId().toString())
                .issueTime(Date.from(now)).expirationTime(Date.from(now.plusSeconds(expirationSeconds)))
                .claim(SESSION_ID, sessionId.toString())
                .claim("email", user.getUsername())
                // Roles only: permissions are resolved from the database per request and never travel in the token.
                .claim("roles", user.getAuthorities().stream().map(GrantedAuthority::getAuthority)
                        .filter(authority -> authority.startsWith(CustomUserDetailsService.ROLE_PREFIX)).sorted().toList())
                .build();
        SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
        try {
            jwt.sign(new MACSigner(key));
            return jwt.serialize();
        } catch (JOSEException ex) {
            throw new IllegalStateException("Unable to sign access token");
        }
    }

    public JWTClaimsSet validateToken(String token) {
        try {
            SignedJWT jwt = SignedJWT.parse(token);
            if (!JWSAlgorithm.HS256.equals(jwt.getHeader().getAlgorithm()) || !jwt.verify(new MACVerifier(key))) {
                throw invalid();
            }
            JWTClaimsSet claims = jwt.getJWTClaimsSet();
            Instant now = clock.instant();
            if (claims.getIssueTime() == null || claims.getExpirationTime() == null
                    || claims.getIssueTime().toInstant().isAfter(now)
                    || !claims.getExpirationTime().toInstant().isAfter(now)
                    || !claims.getExpirationTime().after(claims.getIssueTime())
                    || (claims.getNotBeforeTime() != null && claims.getNotBeforeTime().toInstant().isAfter(now))) {
                throw invalid();
            }
            if (claims.getSubject() == null) {
                throw invalid();
            }
            UUID.fromString(claims.getSubject());
            sessionId(claims);
            return claims;
        } catch (ParseException | JOSEException | IllegalArgumentException ex) {
            throw invalid();
        }
    }

    /** The login session of a token; null for a token issued before issue #200. */
    static UUID sessionId(JWTClaimsSet claims) {
        if (!claims.getClaims().containsKey(SESSION_ID)) return null;
        if (!(claims.getClaim(SESSION_ID) instanceof String id)) throw new IllegalArgumentException("sid is not a string");
        return UUID.fromString(id);
    }

    public UUID extractSubject(String token) {
        return UUID.fromString(validateToken(token).getSubject());
    }

    public Instant extractExpiration(String token) {
        return validateToken(token).getExpirationTime().toInstant();
    }

    public long expirationSeconds() {
        return expirationSeconds;
    }

    /** Issue #141: how long a login session lasts through refresh tokens (absolute, from the login). */
    public long refreshExpirationSeconds() {
        return refreshExpirationSeconds;
    }

    /** Issue #155: seconds during which a used refresh token sent again gets a new pair; 0 = none. */
    public long refreshReuseGraceSeconds() {
        return reuseGraceSeconds;
    }

    private BadCredentialsException invalid() {
        return new BadCredentialsException("Invalid or expired access token");
    }
}
