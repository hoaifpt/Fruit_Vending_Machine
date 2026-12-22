package com.fruitmachine.backend.machine.mqttaccount.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fruitmachine.backend.common.error.UnknownRequestFieldException;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

@Schema(description = "Optional body: without a password the server generates one (recommended).", additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public record MqttAccountPasswordRequest(
        @Size(min = 1, max = 64) @Pattern(regexp = "[\\x21-\\x7E]*")
        @Schema(description = "The password to set: 1..64 visible ASCII characters without spaces. Omit it or send null to get a generated one (12 characters).",
                nullable = true, accessMode = Schema.AccessMode.WRITE_ONLY, example = "k7m2xq9tfw4a") String password) {
    @JsonAnySetter
    public void rejectUnknownField(String field, Object value) {
        throw new UnknownRequestFieldException(field);
    }

    /** Without the password: records print every component by default. */
    @Override
    public String toString() {
        return "MqttAccountPasswordRequest[password=" + (password == null ? "null" : "****") + "]";
    }
}
