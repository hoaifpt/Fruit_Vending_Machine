package com.fruitmachine.backend.machine.mqttaccount.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.UUID;

@Schema(description = "The machine's account on the MQTT broker, as the broker has it now. Never holds the password.")
public record MqttAccountResponse(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID machineId,
        @Schema(description = "Broker username = machine code (typed in the machine's staff portal).", requiredMode = Schema.RequiredMode.REQUIRED, example = "FV-HCM-001") String username,
        @Schema(description = "The broker has the account.", requiredMode = Schema.RequiredMode.REQUIRED) boolean exists,
        @Schema(description = "The account exists and may connect.", requiredMode = Schema.RequiredMode.REQUIRED) boolean enabled) {
}
