package com.fruitmachine.backend.workorder.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fruitmachine.backend.inventory.dto.InventoryQuantityDeserializer;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.util.UUID;

@Schema(description = "Issue #68: one planned restock line: a slot of the work order's machine, an ACTIVE product, at most the slot capacity.",
        additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public record RestockLineInput(
        @NotNull @Schema(requiredMode = Schema.RequiredMode.REQUIRED, format = "uuid") UUID slotId,
        @NotNull @Schema(requiredMode = Schema.RequiredMode.REQUIRED, format = "uuid") UUID productId,
        @NotNull @Min(0) @Max(1000) @JsonDeserialize(using = InventoryQuantityDeserializer.class)
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, minimum = "0", maximum = "1000", example = "6") Integer plannedQuantity,
        @Schema(types = {"string", "null"}, format = "uuid", description = "Issue #128, optional: the batch Staff loads for this line (of its product, not expired, "
                + "not off sale). Left out: the FEFO default when loading.") UUID batchId,
        @Schema(types = {"boolean", "null"}, description = "Issue #146, optional: true adds the EMPTY_COLUMN task for the slot (by the caller, the rules of "
                + "POST /work-orders/{id}/tasks) before the capacity check, so the column can be planned up to its capacity in one step.") Boolean emptyColumn) {
    public RestockLineInput(UUID slotId, UUID productId, Integer plannedQuantity, UUID batchId) {
        this(slotId, productId, plannedQuantity, batchId, null);
    }

    @JsonAnySetter
    public void rejectUnknownField(String field, Object value) {
        throw new com.fruitmachine.backend.common.error.UnknownRequestFieldException(field);
    }
}
