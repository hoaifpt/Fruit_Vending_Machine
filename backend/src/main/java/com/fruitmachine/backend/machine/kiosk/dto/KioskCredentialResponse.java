package com.fruitmachine.backend.machine.kiosk.dto;

import com.fruitmachine.backend.machine.kiosk.enums.KioskIssuedVia;
import com.fruitmachine.backend.machine.kiosk.enums.KioskCredentialStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.UUID;

@Schema(description = "Credential metadata. Never contains the key, its secret or its hash.")
public record KioskCredentialResponse(
        UUID credentialId,
        @Schema(example = "a1b2c3d4e5f6") String keyPrefix,
        KioskCredentialStatus status,
        Instant createdAt,
        UUID createdBy,
        Instant revokedAt,
        @Schema(description = "null when the kiosk unpaired itself.") UUID revokedBy,
        @Schema(description = "Issue #78: ADMIN (issued by an administrator) or PAIRING (exchanged for a pairing code).") KioskIssuedVia issuedVia,
        @Schema(description = "Label the device gave when pairing; null otherwise.") String deviceLabel,
        @Schema(description = "Last successful kiosk authentication, updated at most once per minute; null when never used since #78.") Instant lastUsedAt) {
}
