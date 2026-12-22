package com.fruitmachine.backend.machine.kiosk.dto;

import com.fruitmachine.backend.machine.enums.MachineStatus;
import java.util.UUID;

public record KioskIdentityResponse(UUID machineId, String machineCode, String machineName, MachineStatus machineStatus,
        UUID credentialId, String deviceLabel, com.fruitmachine.backend.machine.kiosk.enums.KioskIssuedVia issuedVia,
        @io.swagger.v3.oas.annotations.media.Schema(description = "Issue #80: public URL of the machine image; null without one.", types = {"string", "null"}) String imageUrl,
        @io.swagger.v3.oas.annotations.media.Schema(description = "Issue #80: public URL of the 400 px machine thumbnail; null without one.", types = {"string", "null"}) String thumbnailUrl) {
}
