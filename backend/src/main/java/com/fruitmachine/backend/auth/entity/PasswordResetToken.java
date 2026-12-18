package com.fruitmachine.backend.auth.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** Issue #143: one password reset link. Only the SHA-256 hex of its token is stored; used once, within 15 minutes. */
@Entity
@Table(name = "password_reset_tokens")
@Getter
@Setter
@NoArgsConstructor
public class PasswordResetToken {
    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @org.hibernate.annotations.JdbcTypeCode(org.hibernate.type.SqlTypes.CHAR)
    @Column(name = "token_hash", length = 64, nullable = false, updatable = false)
    private String tokenHash;

    @Column(name = "expires_at", nullable = false, updatable = false, columnDefinition = "timestamptz")
    private Instant expiresAt;

    @Column(name = "created_at", nullable = false, updatable = false, columnDefinition = "timestamptz")
    private Instant createdAt;

    @Column(name = "used_at", columnDefinition = "timestamptz")
    private Instant usedAt;

    @Column(name = "invalidated_at", columnDefinition = "timestamptz")
    private Instant invalidatedAt;

    /** Issue #160: the Administrator who sent the link; null = the user's own forgot-password request. */
    @Column(name = "issued_by", updatable = false)
    private UUID issuedBy;

    @Column(name = "requested_ip", length = 45, updatable = false)
    private String requestedIp;

    @Column(name = "requested_user_agent", length = 255, updatable = false)
    private String requestedUserAgent;

    @Override
    public String toString() {
        return "PasswordResetToken[id=" + id + ", tokenHash=REDACTED]";
    }
}
