package com.fruitmachine.backend.restock.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fruitmachine.backend.inventory.dto.InventoryQuantityDeserializer;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.util.UUID;

@Schema(description = "Partial change of a line that nothing was loaded against yet; a field left out is unchanged.",
        additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public record UpdateRestockLineRequest(
        @Min(0) @Max(1000) @JsonDeserialize(using = InventoryQuantityDeserializer.class) @Schema(types = {"integer", "null"}, minimum = "0", maximum = "1000") Integer plannedQuantity,
        @Schema(types = {"string", "null"}, format = "uuid") UUID productId,
        @Schema(implementation = UUID.class, types = {"string", "null"}, format = "uuid", description = "Issue #128: the batch to load; null clears the choice (FEFO default), left out keeps it. "
                + "A new productId without batchId clears it.") com.fasterxml.jackson.databind.JsonNode batchId,
        @Schema(types = {"boolean", "null"}, description = "Issue #146, optional: true adds the EMPTY_COLUMN task for the slot (as POST /work-orders/{id}/tasks) "
                + "before the capacity check of a new plannedQuantity.") Boolean emptyColumn) {
    public UpdateRestockLineRequest(Integer plannedQuantity, UUID productId, com.fasterxml.jackson.databind.JsonNode batchId) {
        this(plannedQuantity, productId, batchId, null);
    }

    /** Sent at all (a value or null). */
    public boolean batchSent() {
        return batchId != null;
    }

    /** The batch sent; null when cleared. */
    public UUID batch() {
        if (batchId == null || batchId.isNull()) return null;
        try {
            return UUID.fromString(batchId.asText());
        } catch (IllegalArgumentException ex) {
            throw new com.fruitmachine.backend.common.exception.BadRequestException("batchId must be a UUID or null", java.util.Map.of("batchId", "UUID or null"));
        }
    }

    @JsonAnySetter
    public void rejectUnknownField(String field, Object value) {
        throw new com.fruitmachine.backend.common.error.UnknownRequestFieldException(field);
    }
}
