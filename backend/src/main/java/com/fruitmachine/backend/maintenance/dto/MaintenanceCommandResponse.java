package com.fruitmachine.backend.maintenance.dto;

import java.util.List;
import com.fruitmachine.backend.maintenance.enums.MaintenanceCommandStatus;
import com.fruitmachine.backend.maintenance.enums.MaintenanceOperation;
import com.fruitmachine.backend.maintenance.enums.MaintenanceReason;
import com.fruitmachine.backend.maintenance.enums.ReconciliationOutcome;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.UUID;

@Schema(description = "A column control and where it stands. Gates and stock changed only if status is COMPLETED, or RECONCILED with outcome DONE; "
        + "issue #118: only closes change stock, by what the person entered. REMOVE_ITEM is history from before issue #118.")
public record MaintenanceCommandResponse(
        UUID id,
        @Schema(description = "MQTT commandId, MC- and 32 hex characters.", example = "MC-3f2a9c1b7d4e4f0a8b6c5d4e3f2a1b0c") String commandCode,
        UUID machineId, String machineCode,
        @Schema(nullable = true) UUID slotId,
        @Schema(nullable = true, description = "Column, A to Z; null for RESET.") String slotCode,
        MaintenanceOperation operation, MaintenanceCommandStatus status,
        @Schema(nullable = true) MaintenanceReason reason,
        @Schema(nullable = true) String note,
        @Schema(nullable = true, description = "REMOVE_ITEM (history only): the head bowl when the command was created.") MaintenanceTargetItem targetItem,
        MaintenanceActor requestedBy,
        @Schema(nullable = true, description = "Issue #68: work order the command serves.") UUID workOrderId,
        @Schema(description = "Deliveries to the broker (re-sends use the same commandCode).") int attemptCount,
        Instant createdAt,
        @Schema(nullable = true) Instant sentAt,
        @Schema(nullable = true) Instant acceptedAt,
        @Schema(nullable = true) Instant finishedAt,
        @Schema(nullable = true, description = "ACCEPT_TIMEOUT, COMPLETE_TIMEOUT, LOADS_NOT_POSSIBLE (issue #118: the batch or the column changed meanwhile), ACCEPTED_AFTER_TIMEOUT, CONTROLLER_FAULT, ABORTED[_<reason>], HAND_OVER_NOT_ALLOWED (history: a hand-over whose order was refunded meanwhile) or a contract reason.")
        String failureReason,
        @Schema(nullable = true, description = "Issue #118: bowls taken out, as entered when the gate was closed; limited to the stock of the column when it took effect.") Integer removedCount,
        @Schema(nullable = true) ReconciliationOutcome reconciliationOutcome,
        @Schema(nullable = true) MaintenanceActor reconciledBy,
        @Schema(nullable = true) Instant reconciledAt,
        @Schema(nullable = true, description = "Issue #93: the work order task the command was done for; null under a work order started before "
                + "tasks existed, or for a restock line or a close without a task.", format = "uuid") UUID taskId,
        @Schema(nullable = true, description = "Closes only: the open they finish; null when the gate was reported open at BOOT or was closed already.", format = "uuid") UUID parentCommandId,
        @Schema(nullable = true, description = "CLOSE_LOWER and CLOSE_ALL: bowls the machine's sensor counted while the gate was open "
                + "(informational; stacked bowls may count as one).") Integer bowlCount,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Issue #118: the sensor count, or the stock of the column, differs from what the person entered. "
                + "Not blocking: to be checked on site.") boolean countMismatch,
        @Schema(nullable = true, format = "uuid", description = "History, no longer written (issue #208): the jammed bowl was to be given to the customer of this order (issue #116).") UUID handedToOrderId,
        @Schema(description = "CLOSE_UPPER: what was loaded, in loading order; empty otherwise.") List<MaintenanceLoad> loads) {

    public record MaintenanceLoad(UUID lineId, UUID batchId, String batchCode, int quantity) { }

    public record MaintenanceTargetItem(UUID inventoryItemId, UUID productId, String productName, UUID batchId, String batchCode) { }

    public record MaintenanceActor(UUID id, String fullName) { }
}
