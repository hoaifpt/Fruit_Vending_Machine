package com.fruitmachine.backend.machine.mqttaccount.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.UUID;

@Schema(description = "What to type in the machine's staff portal. The password is shown this once: the backend does not store it.")
public record MqttAccountSecretResponse(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID machineId,
        @Schema(description = "Broker username = machine code.", requiredMode = Schema.RequiredMode.REQUIRED, example = "FV-HCM-001") String username,
        @Schema(description = "MQTT password, shown once.", requiredMode = Schema.RequiredMode.REQUIRED, example = "k7m2xq9tfw4a") String password) {
    /** Without the password: records print every component by default. */
    @Override
    public String toString() {
        return "MqttAccountSecretResponse[machineId=" + machineId + ", username=" + username + ", password=****]";
    }
}
