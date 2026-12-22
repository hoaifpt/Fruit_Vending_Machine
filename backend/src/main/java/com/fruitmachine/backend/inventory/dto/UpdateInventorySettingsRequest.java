package com.fruitmachine.backend.inventory.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

@Schema(description = "Whole replacement of the settings. version is the value last read; unknown fields are rejected.",
        additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public record UpdateInventorySettingsRequest(
        @NotNull @Min(0) @Max(100) @JsonDeserialize(using = InventoryQuantityDeserializer.class)
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Integer 0 to 100.", minimum = "0", maximum = "100", example = "3") Integer defaultLowStockThreshold,
        @NotNull @Min(0) @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "version from the last GET.", example = "3") Long version) {
    @JsonAnySetter
    public void rejectUnknownField(String field, Object value) {
        throw new com.fruitmachine.backend.common.error.UnknownRequestFieldException(field);
    }
}
