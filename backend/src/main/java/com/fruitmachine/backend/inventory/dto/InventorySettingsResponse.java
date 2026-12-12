package com.fruitmachine.backend.inventory.dto;

import com.fruitmachine.backend.pricing.dto.PricingActorResponse;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;

@Schema(description = "Issue #110: system-wide stock settings.")
public record InventorySettingsResponse(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, minimum = "0", maximum = "100", example = "2",
                description = "Low-stock threshold of every slot whose slot and machine set none.") int defaultLowStockThreshold,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Send it back on PUT; a stale value is 409.", example = "3") long version,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Instant updatedAt,
        @Schema(description = "Last Admin who changed it; null for the seeded value.", nullable = true) PricingActorResponse updatedBy) {
}
