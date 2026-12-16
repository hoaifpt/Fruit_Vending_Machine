package com.fruitmachine.backend.maintenance.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fruitmachine.backend.inventory.dto.InventoryQuantityDeserializer;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.util.UUID;

@Schema(description = "Issue #118, CLOSE_UPPER: bowls put into the column for one restock line, from one batch, in loading order.",
        additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public record MaintenanceLoadInput(
        @NotNull @Schema(requiredMode = Schema.RequiredMode.REQUIRED, format = "uuid", description = "A restock line of the work order on this slot.") UUID lineId,
        @Schema(types = {"string", "null"}, format = "uuid", description = "The batch that was loaded. Left out: the sellable batch of the line's product that expires "
                + "first and has bowls left; 409 BATCH_REQUIRED when it has fewer than quantity.") UUID batchId,
        @NotNull @Min(1) @Max(1000) @JsonDeserialize(using = InventoryQuantityDeserializer.class)
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, minimum = "1", maximum = "1000", example = "4") Integer quantity,
        @Schema(types = {"boolean", "null"}, description = "Load anyway although the batch expires earlier than bowls below it. Default false: 409 EXPIRY_INVERSION.")
        Boolean acknowledgeExpiryInversion) {
    @JsonAnySetter
    public void rejectUnknownField(String field, Object value) {
        throw new com.fruitmachine.backend.common.error.UnknownRequestFieldException(field);
    }
}
