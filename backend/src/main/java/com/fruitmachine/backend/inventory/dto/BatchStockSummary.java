package com.fruitmachine.backend.inventory.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;

@Schema(description = "Issue #128: what is left to load, over every batch (or one product).")
public record BatchStockSummary(Instant asOf,
        @Schema(description = "Batches not expired with bowls left to load.") long batchesInStock,
        @Schema(description = "Their bowls left to load.") long boxesInStock,
        @Schema(description = "Part of boxesInStock whose batch expires within 2 days.") long boxesExpiringSoon,
        @Schema(description = "Bowls left to load of expired batches.") long boxesExpired) { }
