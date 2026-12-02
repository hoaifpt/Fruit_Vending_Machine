package com.fruitmachine.backend.machine.kiosk.entity;

import com.fruitmachine.backend.common.entity.CreatedEntity;
import com.fruitmachine.backend.user.entity.User;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** One-time kiosk pairing code (issue #78); only its HMAC is stored. Open = not used and not cancelled. */
@Entity
@Table(name = "kiosk_pairing_codes")
@Getter
@Setter
@NoArgsConstructor
public class KioskPairingCode extends CreatedEntity {
    @Column(name = "machine_id", nullable = false)
    private UUID machineId;

    @Column(name = "code_hash", length = 64, nullable = false, unique = true)
    private String codeHash;

    @Column(name = "expires_at", nullable = false, columnDefinition = "timestamptz")
    private Instant expiresAt;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "created_by", nullable = false)
    private User createdBy;

    @Column(name = "used_at", columnDefinition = "timestamptz")
    private Instant usedAt;

    @Column(name = "used_credential_id")
    private UUID usedCredentialId;

    @Column(name = "cancelled_at", columnDefinition = "timestamptz")
    private Instant cancelledAt;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "cancelled_by")
    private User cancelledBy;

    public boolean open() {
        return usedAt == null && cancelledAt == null;
    }
}
