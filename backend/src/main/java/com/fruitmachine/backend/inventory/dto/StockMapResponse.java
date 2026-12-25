package com.fruitmachine.backend.inventory.dto;

import com.fruitmachine.backend.inventory.enums.InventoryStatus;
import com.fruitmachine.backend.machine.enums.SlotStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Schema(description = "Issue #107: the stock of every column of a machine, from one database statement.")
public record StockMapResponse(UUID machineId, String machineCode,
        @Schema(description = "Instant the sellable counts refer to, UTC.") Instant generatedAt,
        @Schema(description = "Every column of the machine, by slot code.") List<StockMapSlot> slots) {

    public record StockMapSlot(UUID slotId, String slotCode, SlotStatus status, int capacity,
            @Schema(nullable = true, description = "Issue #110: threshold set for the slot; null = inherited.") Integer lowStockThreshold,
            @Schema(description = "Issue #110: slot threshold, else the machine's, else the system default.") int effectiveLowStockThreshold,
            @Schema(nullable = true, description = "Issue #110: refill target set for the slot; null = capacity.") Integer refillTarget, int effectiveRefillTarget,
            @Schema(description = "Issue #110: the LOW_STOCK condition: the column is ACTIVE and the bowls still to be sold (a bowl reserved for an open order included) are at most the effective threshold. "
                    + "Unlike counts.sellable it does not depend on the machine being ACTIVE or on the head bowl.") boolean belowThreshold,
            boolean lowerOpen, boolean upperOpen,
            @Schema(description = "Issue #118: false when the column holds bowls but none lies in the selling position: not sellable until FEED_ONE.") boolean headReady,
            StockMapCounts counts,
            @Schema(nullable = true, description = "The bowl above the lower gate, the next one out (earliest loaded); null for an empty column.") StockMapHead head,
            @Schema(description = "Bowls present per product, by name; more than one only while a column is being changed over.") List<StockMapProduct> products) {
    }

    @Schema(description = "Bowls present in the column by their status, as GET /inventory counts them. An AVAILABLE bowl past its expiry is still available here "
            + "until the expiry job marks it, but not sellable.")
    public record StockMapCounts(long available, long reserved, long expired, long dispenseFailed,
            @Schema(description = "AVAILABLE, unexpired bowls of an ACTIVE product while machine and column are ACTIVE (as sellableCount of the slot summary).") long sellable) {
    }

    public record StockMapHead(UUID itemId, InventoryStatus status, UUID productId, String productName, String batchCode,
            @Schema(description = "Expiry of its batch, UTC.") Instant expiresAt) {
    }

    public record StockMapProduct(UUID productId, String name, long count) {
    }
}
