package com.fruitmachine.backend.alert.dto;

import com.fruitmachine.backend.restock.dto.RestockSuggestionResponse;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.UUID;

@Schema(description = "Issue #110: what to load into the slot of a LOW_STOCK alert, as of the last health check (refreshed while the alert is not resolved).")
public record LowStockDetails(
        @Schema(description = "Bowls a customer can buy now.") long sellable,
        @Schema(description = "Effective low-stock threshold of the slot.") int threshold,
        @Schema(description = "Effective refill target of the slot.") int refillTarget,
        @Schema(description = "Bowls to load; 0 when the column holds its target already (e.g. every bowl is reserved).") int suggestedQty,
        @Schema(description = "LOAD, or EMPTY_THEN_LOAD when the bowls in the column have to come out first; NONE when there is nothing to load.")
        RestockSuggestionResponse.Action action,
        @Schema(nullable = true, description = "Product of the column, or the last one loaded into an empty column; null when none was.") UUID productId,
        @Schema(nullable = true) String productName,
        @Schema(nullable = true, description = "Batch to load (first expiry first out); null without one.") UUID batchId,
        @Schema(nullable = true) String batchCode,
        @Schema(nullable = true) Instant batchExpiresAt,
        @Schema(description = "No batch has enough bowls left for suggestedQty.") boolean batchShort) {
}
