package com.fruitmachine.backend.product.batch.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.UUID;

@Schema(description = "Issue #107: one choice of a select box.")
public record ProductBatchOptionResponse(UUID id, String batchCode, UUID productId, Instant expiresAt,
        @Schema(description = "Bowls of the batch that can still be loaded: declared quantity minus bowls already loaded.") long remaining,
        @Schema(description = "Issue #114: off sale; loading it is 409 BATCH_SALE_BLOCKED.") boolean saleBlocked) {
}
