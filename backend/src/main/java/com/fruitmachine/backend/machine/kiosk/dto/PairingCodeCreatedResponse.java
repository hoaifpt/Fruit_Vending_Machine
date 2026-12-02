package com.fruitmachine.backend.machine.kiosk.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.UUID;

@Schema(description = "A new pairing code: shown once, only its HMAC is stored. Type it on the kiosk setup screen before expiresAt.")
public record PairingCodeCreatedResponse(UUID id, @Schema(example = "K7QF-2M9A") String code, Instant expiresAt, UUID machineId,
        @Schema(example = "FV-01") String machineCode) {
}
