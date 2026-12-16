package com.fruitmachine.backend.machine.kiosk.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import io.swagger.v3.oas.annotations.media.Schema;

@Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public record KioskPairingRequest(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, example = "K7QF-2M9A",
                description = "Case-insensitive; spaces and dashes ignored; O is read as 0 and I / L as 1.") String code,
        @Schema(types = {"string", "null"}, maxLength = 64, example = "Tablet Thư viện", description = "Optional label of the device, stored with the key.")
        String deviceLabel) {

    @JsonAnySetter
    public void rejectUnknownField(String field, Object value) {
        throw new com.fruitmachine.backend.common.error.UnknownRequestFieldException(field);
    }
}
