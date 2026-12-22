package com.fruitmachine.backend.restock.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Schema(description = "Restock suggestions of a machine: one entry per slot. Read-only, nothing is locked.")
public record RestockSuggestionResponse(UUID machineId, String machineCode,
        @Schema(description = "Threshold of the machine's slots that set none (issue #110); each slot carries the one it uses.") int lowStockThreshold,
        List<SlotSuggestion> slots) {

    public enum Action { NONE, LOAD, EMPTY_THEN_LOAD }

    public record CurrentProduct(UUID id, String name) { }

    @Schema(description = "Issue #110: batch to load, first expiry first out.")
    public record SuggestedBatch(UUID id, String code, Instant expiresAt,
            @Schema(description = "Declared quantity minus the bowls already loaded.") long remaining) { }

    public record SlotSuggestion(UUID slotId, String slotCode, int capacity, String slotStatus, boolean lowerOpen, boolean upperOpen,
            @Schema(description = "Issue #118: false: bowls in the column but none in the selling position (FEED_ONE).") boolean headReady,
            @Schema(description = "Bowls in the column (AVAILABLE, RESERVED, EXPIRED, DISPENSE_FAILED).") long physicalCount,
            @Schema(description = "Bowls a customer can buy now (0 when the head blocks the column).") long sellableCount,
            long expiredCount, long expiringTodayCount, long dispenseFailedCount,
            @Schema(nullable = true, description = "Status of the head bowl (EXPIRED when its batch expired); null for an empty column.") String headStatus,
            @Schema(nullable = true, description = "Product of the most recently loaded bowl still in the column; null when empty.") CurrentProduct currentProduct,
            Action suggestedAction,
            @Schema(description = "Refill target minus the bowls left after the suggested action.") int suggestedLoadQuantity,
            List<String> openAlerts,
            @Schema(description = "Issue #110: effective low-stock threshold of the slot.") int lowStockThreshold,
            @Schema(description = "Issue #110: effective refill target of the slot.") int refillTarget,
            @Schema(nullable = true, description = "Issue #110: product to load: currentProduct, or the last one an empty column held; null when none was.") CurrentProduct suggestedProduct,
            @Schema(nullable = true, description = "Issue #110: its batch expiring first (after today) with enough bowls left, else the one with the most; null when "
                    + "nothing is to be loaded or no batch is left.") UUID suggestedBatchId,
            @Schema(nullable = true) String suggestedBatchCode,
            @Schema(nullable = true) SuggestedBatch suggestedBatch,
            @Schema(description = "No batch has enough bowls left for suggestedLoadQuantity.") boolean batchShort,
            @Schema(description = "Issue #114: bowls of a batch taken off sale; they have to come out first.") long saleBlockedCount) { }
}
