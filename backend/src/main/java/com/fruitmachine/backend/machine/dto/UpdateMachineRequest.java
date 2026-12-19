package com.fruitmachine.backend.machine.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;

@Schema(description = "Replace machine configuration only; code/status/lastSeenAt/identity/timestamps rejected.",
        additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public record UpdateMachineRequest(
        @NotBlank @Size(min = 1, max = 200)
        @Schema(description = "Nonblank machine name, stripped.", example = "Fruit Machine - Campus A") String name,
        @NotBlank @Size(min = 1, max = 500)
        @Schema(description = "Nonblank installation location, stripped.", example = "Building A - Ground Floor") String location,
        @NotNull @DecimalMin("-100") @DecimalMax("100") @Digits(integer = 3, fraction = 2)
        @Schema(description = "Minimum configured Celsius threshold, strictly below maxTemperature; at most two decimals.", multipleOf = 0.01, example = "2.00") BigDecimal minTemperature,
        @NotNull @DecimalMin("-100") @DecimalMax("100") @Digits(integer = 3, fraction = 2)
        @Schema(description = "Maximum configured Celsius threshold, strictly above minTemperature; at most two decimals.", multipleOf = 0.01, example = "8.00") BigDecimal maxTemperature,
        @Min(0) @Max(100) @com.fasterxml.jackson.databind.annotation.JsonDeserialize(using = com.fruitmachine.backend.machine.dto.slot.SlotRequestDeserializers.Capacity.class)
        @Schema(description = "Issue #110: low-stock threshold of the slots that set none, 0 to 100. null or omitted: the system default (inventory settings).",
                types = {"integer", "null"}, format = "int32", minimum = "0", maximum = "100", example = "3") Integer lowStockThreshold,
        @io.swagger.v3.oas.annotations.media.Schema(types = {"integer", "null"}, format = "int64", description = "Issue #166: version from the last read; "
                + "stale -> 409 STALE_VERSION (params.currentVersion). Omitted: no check.") Long version) {
    public UpdateMachineRequest {
        name = name == null ? null : name.strip();
        location = location == null ? null : location.strip();
    }

    @JsonAnySetter
    public void rejectUnknownField(String field, Object value) {
        throw new com.fruitmachine.backend.common.error.UnknownRequestFieldException(field);
    }
}
