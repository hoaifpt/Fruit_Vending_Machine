package com.fruitmachine.backend.machine.dto.slot;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fruitmachine.backend.machine.enums.SlotColumn;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.*;
import java.util.Locale;

@Schema(description = "Add the next column to an existing machine: ACTIVE when the machine can run it, else INACTIVE. A slot is one physical column; a machine has at most 26.",
        additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public record CreateMachineSlotRequest(
        @Pattern(regexp = SlotColumn.PATTERN, message = "must be one letter A to Z")
        @Schema(description = "Issue #195: omitted or null: the first free letter of the machine. Sent: must be that letter. Stripped and uppercased using Locale.ROOT before validation. "
                + "Sent to the machine as columnCode of dispense commands.",
                types = {"string", "null"}, example = "A") String slotCode,
        @NotNull @Positive
        @JsonDeserialize(using = SlotRequestDeserializers.Capacity.class)
        @Schema(description = "Maximum physical capacity, not current stock. Positive 32-bit integer.", minimum = "1", maximum = "2147483647", example = "6") Integer capacity) {
    public CreateMachineSlotRequest {
        slotCode = slotCode == null ? null : slotCode.strip().toUpperCase(Locale.ROOT);
    }
    @JsonAnySetter
    public void rejectUnknownField(String field, Object value) {
        throw new com.fruitmachine.backend.common.error.UnknownRequestFieldException(field);
    }
}
