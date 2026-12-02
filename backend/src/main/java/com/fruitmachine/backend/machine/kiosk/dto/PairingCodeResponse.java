package com.fruitmachine.backend.machine.kiosk.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.UUID;

@Schema(description = "Pairing code history entry; never contains the code.")
public record PairingCodeResponse(UUID id,
        @Schema(description = "OPEN (usable), USED, CANCELLED or EXPIRED.") String status,
        Instant createdAt, Instant expiresAt, UUID createdBy, Instant usedAt, UUID usedCredentialId, Instant cancelledAt,
        @Schema(description = "null when cancelled by the system (a new code replaced an expired one).") UUID cancelledBy) {
}
