package com.fruitmachine.backend.inventory.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Schema(description = "Issue #128: stock of one batch: what was declared, loaded, is in machines, sold or removed, and what is left to load.")
public record BatchStockResponse(UUID batchId, String batchCode, UUID productId, String productSku, String productName, Instant manufacturedAt, Instant expiresAt,
        @Schema(description = "expiresAt is now or earlier.") boolean expired, boolean saleBlocked,
        @Schema(description = "The batch's declared quantity.") long declared,
        @Schema(description = "Bowls created from the batch, whatever their status.") long loaded,
        @Schema(description = "AVAILABLE, RESERVED, EXPIRED and DISPENSE_FAILED bowls.") long inMachine,
        long sold, long removed,
        @Schema(description = "declared - loaded, never below 0.") long remaining) {

}
