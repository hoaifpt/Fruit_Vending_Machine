package com.fruitmachine.backend.restock.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Schema(description = "One restock line with what was loaded against it.")
public record RestockLineResponse(UUID id, UUID workOrderId, UUID slotId, String slotCode, UUID productId, String productName,
        int plannedQuantity, int loadedQuantity,
        @Schema(nullable = true) String varianceReason,
        List<RestockLoad> loads,
        @Schema(nullable = true, description = "Issue #128: the batch to load: the one the Administrator chose, else the FEFO default; null when no batch can be loaded.")
        UUID batchId,
        @Schema(nullable = true) String batchCode,
        @Schema(nullable = true) Instant batchExpiresAt,
        @Schema(description = "Issue #128: true = chosen for this line (Staff loads it); false = the FEFO default.") boolean batchChosen,
        @Schema(description = "Issue #130: the column's bowls now and its free space.") SlotStock slotStock,
        @Schema(nullable = true, description = "Issue #130: the column's removal task in this work order (EMPTY_COLUMN, REMOVE_EXPIRED or REMOVE_DAMAGED; OPEN "
                + "first). A column that must be emptied always has one; while it is OPEN, loading is 409 REMOVAL_RESULT_REQUIRED. Null when the work order "
                + "has none.") RemovalTask removalTask,
        @Schema(description = "Issue #164 (L6): the line's batch (chosen or default) has fewer bowls left than the line still needs (planned − loaded); "
                + "the default is the first batch to expire with enough bowls, else the first to expire.") boolean batchShort) {

    @Schema(description = "Issue #130: bowls in the column now (AVAILABLE, RESERVED, EXPIRED, DISPENSE_FAILED); freeSpace = capacity - physical, at least 0.")
    public record SlotStock(long physical, int capacity, long freeSpace) { }

    @Schema(description = "Issue #130: the task whose result records the bowls taken out of the column before loading.")
    public record RemovalTask(UUID taskId,
            @Schema(allowableValues = {"EMPTY_COLUMN", "REMOVE_EXPIRED", "REMOVE_DAMAGED"}) String type,
            @Schema(allowableValues = {"OPEN", "DONE", "SKIPPED"}) String status,
            @Schema(nullable = true, description = "OPEN only: the bowls its result is compared with (null before the inspection of a damaged-bowl task); "
                    + "null once DONE or SKIPPED.") Integer expectedCount) { }

    public record RestockLoad(UUID batchId, String batchCode, long quantity, Instant loadedAt,
            @Schema(nullable = true) UUID actorId, @Schema(nullable = true) String actorName) { }
}
