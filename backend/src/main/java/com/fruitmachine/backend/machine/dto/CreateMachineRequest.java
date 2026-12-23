package com.fruitmachine.backend.machine.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fruitmachine.backend.machine.dto.slot.SlotRequestDeserializers;
import com.fruitmachine.backend.machine.enums.SlotColumn;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.util.Locale;

@Schema(description = "Register machine, initial status INACTIVE and lastSeenAt null.",
        additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public record CreateMachineRequest(
        @Pattern(regexp = "[A-Z0-9_-]{1,32}", message = "must be 1 to 32 letters, digits, - or _")
        @Schema(description = "Issue #195: omitted or null: the backend generates FV-yyMMdd-XXXX. Sent: stripped and uppercased with Locale.ROOT, then checked. "
                + "Unique; it never changes afterwards (broker account and firmware use it).", types = {"string", "null"}, example = "FV-261223-K7QF") String code,
        @NotBlank @Size(min = 1, max = 200)
        @Schema(description = "Nonblank machine name, stripped.", example = "Fruit Machine - Campus A") String name,
        @NotBlank @Size(min = 1, max = 500)
        @Schema(description = "Nonblank installation location, stripped.", example = "Building A - Ground Floor") String location,
        @NotNull @DecimalMin("-100") @DecimalMax("100") @Digits(integer = 3, fraction = 2)
        @Schema(description = "Minimum configured Celsius threshold, strictly below maxTemperature; at most two decimals.", multipleOf = 0.01, example = "2.00") BigDecimal minTemperature,
        @NotNull @DecimalMin("-100") @DecimalMax("100") @Digits(integer = 3, fraction = 2)
        @Schema(description = "Maximum configured Celsius threshold, strictly above minTemperature; at most two decimals.", multipleOf = 0.01, example = "8.00") BigDecimal maxTemperature,
        @Min(1) @Max(SlotColumn.MAX)
        @JsonDeserialize(using = SlotRequestDeserializers.Capacity.class)
        @Schema(description = "Issue #195: how many columns to create with the machine, named A, B, C... in order. Those the machine can run (2 until it reports more) are ACTIVE, "
                + "the others INACTIVE. Omitted or null: A and B when slotCapacity is sent, else none.",
                types = {"integer", "null"}, format = "int32", minimum = "1", maximum = "26", example = "4") Integer slotCount,
        @Positive
        @JsonDeserialize(using = SlotRequestDeserializers.Capacity.class)
        @Schema(description = "Issue #191: bowls per column, the same for every column created with the machine. Omitted or null: 6 when slotCount is sent. "
                + "Positive 32-bit integer.",
                types = {"integer", "null"}, format = "int32", minimum = "1", maximum = "2147483647", example = "6") Integer slotCapacity) {
    public CreateMachineRequest {
        code = code == null ? null : code.strip().toUpperCase(Locale.ROOT);
        name = name == null ? null : name.strip();
        location = location == null ? null : location.strip();
    }

    @JsonAnySetter
    public void rejectUnknownField(String field, Object value) {
        throw new com.fruitmachine.backend.common.error.UnknownRequestFieldException(field);
    }
}
