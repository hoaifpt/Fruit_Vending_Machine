package com.fruitmachine.backend.maintenance.dto;

import com.fruitmachine.backend.maintenance.enums.MaintenanceCommandStatus;
import com.fruitmachine.backend.maintenance.enums.MaintenanceOperation;
import com.fruitmachine.backend.maintenance.enums.MaintenanceReason;
import com.fruitmachine.backend.maintenance.enums.ReconciliationOutcome;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.UUID;

@Schema(description = "A maintenance command and where it stands. Inventory changed only if status is COMPLETED, or RECONCILED with outcome DONE; "
        + "issue #91: EMPTY_COLUMN never changes inventory (it opens the column), CLOSE_COLUMN removes the column's bowls.")
public record MaintenanceCommandResponse(
        UUID id,
        @Schema(description = "MQTT commandId, MC- and 32 hex characters.", example = "MC-3f2a9c1b7d4e4f0a8b6c5d4e3f2a1b0c") String commandCode,
        UUID machineId, String machineCode,
        @Schema(nullable = true) UUID slotId,
        @Schema(nullable = true, description = "A or B; null for RESET.") String slotCode,
        MaintenanceOperation operation, MaintenanceCommandStatus status,
        @Schema(nullable = true) MaintenanceReason reason,
        @Schema(nullable = true) String note,
        @Schema(nullable = true, description = "REMOVE_ITEM: the head bowl when the command was created.") MaintenanceTargetItem targetItem,
        MaintenanceActor requestedBy,
        @Schema(nullable = true, description = "Issue #68: work order the command serves.") UUID workOrderId,
        @Schema(description = "Deliveries to the broker (re-sends use the same commandCode).") int attemptCount,
        Instant createdAt,
        @Schema(nullable = true) Instant sentAt,
        @Schema(nullable = true) Instant acceptedAt,
        @Schema(nullable = true) Instant finishedAt,
        @Schema(nullable = true, description = "ACCEPT_TIMEOUT, COMPLETE_TIMEOUT, HEAD_CHANGED, ACCEPTED_AFTER_TIMEOUT, CONTROLLER_FAULT, ABORTED[_<reason>], HAND_OVER_NOT_ALLOWED (issue #116: the order was refunded meanwhile) or a contract reason.")
        String failureReason,
        @Schema(nullable = true, description = "Bowls taken out of inventory by this command.") Integer removedCount,
        @Schema(nullable = true) ReconciliationOutcome reconciliationOutcome,
        @Schema(nullable = true) MaintenanceActor reconciledBy,
        @Schema(nullable = true) Instant reconciledAt,
        @Schema(nullable = true, description = "Issue #93: the work order task the command was done for; null under a work order started before "
                + "tasks existed, or for a safety command (CLOSE_COLUMN, CLOSE_REFILL) or a restock-line OPEN_REFILL without a task.", format = "uuid") UUID taskId,
        @Schema(nullable = true, description = "Issue #91, CLOSE_COLUMN only: the EMPTY_COLUMN it finishes (reason and note inherited from it); null when "
                + "the column was reported open at BOOT without an EMPTY_COLUMN.", format = "uuid") UUID parentCommandId,
        @Schema(nullable = true, description = "Issue #91, CLOSE_COLUMN only: bowls the machine's sensor counted while the column was open "
                + "(informational; stacked bowls may count as one).") Integer bowlCount,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Issue #91: bowlCount and removedCount are both known and differ. Not blocking: "
                + "to be checked on site.") boolean bowlCountMismatch,
        @Schema(nullable = true, format = "uuid", description = "Issue #116: REMOVE_ITEM that hands the jammed bowl to the customer of this order.") UUID handedToOrderId) {

    public record MaintenanceTargetItem(UUID inventoryItemId, UUID productId, String productName, UUID batchId, String batchCode) { }

    public record MaintenanceActor(UUID id, String fullName) { }
}
