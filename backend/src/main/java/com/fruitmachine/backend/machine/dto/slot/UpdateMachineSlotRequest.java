package com.fruitmachine.backend.machine.dto.slot;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.*;

@Schema(description = "Replace the slot configuration: capacity, low-stock threshold and refill target (omitted or null clears the last two). Identity, parent, slot code, status and timestamps are rejected.",
        additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public record UpdateMachineSlotRequest(
        @NotNull @Positive
        @JsonDeserialize(using = SlotRequestDeserializers.Capacity.class)
        @Schema(description = "Maximum physical capacity, not current stock. Positive 32-bit integer. Issue #195: it cannot be lowered below the bowls in the column (409 CAPACITY_BELOW_STOCK).",
                minimum = "1", maximum = "2147483647", example = "8") Integer capacity,
        @Min(0) @JsonDeserialize(using = SlotRequestDeserializers.Capacity.class)
        @Schema(description = "Issue #110: the slot is low at this many sellable bowls or fewer, 0 to capacity. null: the machine's threshold, else the system default.",
                types = {"integer", "null"}, format = "int32", minimum = "0", example = "3") Integer lowStockThreshold,
        @Min(1) @JsonDeserialize(using = SlotRequestDeserializers.Capacity.class)
        @Schema(description = "Issue #110: bowls the column should hold after a refill, 1 to capacity. null: capacity.",
                types = {"integer", "null"}, format = "int32", minimum = "1", example = "8") Integer refillTarget,
        @io.swagger.v3.oas.annotations.media.Schema(types = {"integer", "null"}, format = "int64", description = "Issue #166: version from the last read; "
                + "stale -> 409 STALE_VERSION (params.currentVersion). Omitted: no check.") Long version) {
    @JsonAnySetter
    public void rejectUnknownField(String field, Object value) {
        throw new com.fruitmachine.backend.common.error.UnknownRequestFieldException(field);
    }
}
