package com.fruitmachine.backend.maintenance.dto;

import com.fruitmachine.backend.order.dto.HandedToCustomer;
import jakarta.validation.Valid;
import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fruitmachine.backend.maintenance.enums.MaintenanceOperation;
import com.fruitmachine.backend.maintenance.enums.MaintenanceReason;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.UUID;

@Schema(description = "A maintenance command for one column. RESET is not accepted here (POST /api/v1/machines/{machineId}/reset). Unknown fields are rejected.",
        additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public record CreateMaintenanceCommandRequest(
        @NotNull @Schema(requiredMode = Schema.RequiredMode.REQUIRED, allowableValues = {"REMOVE_ITEM", "EMPTY_COLUMN", "CLOSE_COLUMN", "OPEN_REFILL", "CLOSE_REFILL"},
                example = "REMOVE_ITEM") MaintenanceOperation operation,
        @Schema(description = "REMOVE_ITEM and EMPTY_COLUMN: issue #93, derived from the work order task (EXPIRED, DISPENSE_FAILED, DAMAGED; "
                + "EMPTY_COLUMN: RESTOCK in a RESTOCK work order, else INSPECTION); optional, a different value is 400 REASON_MISMATCH. Required "
                + "under a work order started before tasks existed. CLOSE_COLUMN inherits reason and note from its EMPTY_COLUMN (sending them: 400), "
                + "except when the column was reported open without one (then required). Not allowed otherwise.", types = {"string", "null"}, example = "DAMAGED") MaintenanceReason reason,
        @Size(max = 500) @Schema(description = "Optional, at most 500 characters; required when reason is OTHER and for a REMOVE_DAMAGED task. Blank means none.", types = {"string", "null"},
                maxLength = 500) String note,
        @Schema(description = "REMOVE_ITEM only, optional: must be the current head bowl of the column (409 NOT_HEAD_ITEM otherwise).",
                types = {"string", "null"}, format = "uuid") UUID inventoryItemId,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Issue #89, required: the IN_PROGRESS work order of this machine assigned to "
                + "the caller (missing: 400 WORK_ORDER_REQUIRED; not the assignee: 404; other machine: 409 WORK_ORDER_OTHER_MACHINE; not IN_PROGRESS: 409 "
                + "WORK_ORDER_NOT_IN_PROGRESS).", format = "uuid") UUID workOrderId,
        @Schema(description = "Issue #93, optional: the task of this work order and slot the operation is for, when several fit (e.g. REMOVE_EXPIRED "
                + "and REMOVE_DAMAGED). Without it the backend picks one. An operation no OPEN task allows is 409 OPERATION_NOT_IN_TASKS "
                + "(CLOSE_COLUMN and CLOSE_REFILL are always allowed). REMOVE_DAMAGED needs a note (400 NOTE_REQUIRED).",
                types = {"string", "null"}, format = "uuid") UUID taskId,
        @Valid @Schema(nullable = true, description = "Issue #116, REMOVE_ITEM for a REMOVE_JAMMED task only: the jammed head bowl is given to the customer of this "
                + "order; once the machine reports COMPLETED (or Staff reconciles DONE) the bowl is SOLD and the order COMPLETED. Left out: the bowl is discarded and "
                + "the order waits for a refund. 409 HAND_OVER_NOT_ALLOWED unless the bowl was reserved for this paid, DISPENSE_FAILED, not refunded order.")
        HandedToCustomer handedToCustomer) {
    public CreateMaintenanceCommandRequest {
        note = note == null || note.isBlank() ? null : note.strip();
    }

    @JsonAnySetter
    public void rejectUnknownField(String field, Object value) {
        throw new IllegalArgumentException("Unknown request field");
    }
}
