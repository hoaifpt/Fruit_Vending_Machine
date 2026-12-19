package com.fruitmachine.backend.maintenance.dto;

import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fruitmachine.backend.inventory.dto.InventoryQuantityDeserializer;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.util.List;
import com.fruitmachine.backend.order.dto.HandedToCustomer;
import jakarta.validation.Valid;
import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fruitmachine.backend.maintenance.enums.MaintenanceOperation;
import com.fruitmachine.backend.maintenance.enums.MaintenanceReason;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.UUID;

@Schema(description = "A control of one column (issue #118). Stock changes only through what is entered when a gate is closed, once the machine confirms. RESET is not "
        + "accepted here (POST /api/v1/machines/{machineId}/reset); REMOVE_ITEM is 400 OPERATION_RETIRED. Unknown fields are rejected.",
        additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public record CreateMaintenanceCommandRequest(
        @NotNull @Schema(requiredMode = Schema.RequiredMode.REQUIRED,
                allowableValues = {"OPEN_LOWER", "CLOSE_LOWER", "OPEN_UPPER", "CLOSE_UPPER", "OPEN_ALL", "CLOSE_ALL", "FEED_ONE"},
                example = "CLOSE_ALL") MaintenanceOperation operation,
        @Min(0) @Max(1000) @JsonDeserialize(using = InventoryQuantityDeserializer.class)
        @Schema(types = {"integer", "null"}, minimum = "0", maximum = "1000", example = "3", description = "CLOSE_ALL: required, the bowls taken out (the head first). "
                + "CLOSE_LOWER: 0 or 1, required without handedToCustomer. More than the column holds: 409 REMOVED_COUNT_EXCEEDS_STOCK. Not allowed otherwise. "
                + "Issue #172: on a column with a jammed bowl and an OPEN REMOVE_JAMMED task, CLOSE_LOWER or CLOSE_ALL with 0 puts the bowl back for sale and 1 "
                + "(reason DISPENSE_FAILED) discards it first, also when another task of the column finishes through its result (else 409 USE_TASK_RESULT).") Integer removedCount,
        @Schema(description = "Why the bowls were taken out; only with removedCount > 0. Left out: the hint of the task, DISPENSE_FAILED for CLEAR_JAM, else RESTOCK "
                + "in a RESTOCK work order and INSPECTION otherwise. Required under a work order started before tasks existed.", types = {"string", "null"}, example = "EXPIRED")
        MaintenanceReason reason,
        @Size(max = 500) @Schema(description = "Optional, at most 500 characters; required when reason is OTHER. Blank means none.", types = {"string", "null"},
                maxLength = 500) String note,
        @Valid @Schema(nullable = true, description = "Issues #116, #118, CLOSE_LOWER only, instead of removedCount: the jammed bowl was given to the customer of this order; once "
                + "the machine confirms (or Staff reconciles DONE) the bowl is SOLD and the order COMPLETED. Discarded instead: removedCount 1, the order waits for a refund. "
                + "409 HAND_OVER_NOT_ALLOWED unless the bowl was reserved for this paid, DISPENSE_FAILED, not refunded order.") HandedToCustomer handedToCustomer,
        @Valid @Schema(nullable = true, description = "Issue #124, CLOSE_LOWER: the same as removedCount and reason, as one object; with them: 400.") RemovedBowls removed,
        @Valid @Size(max = 50) @Schema(types = {"array", "null"}, description = "CLOSE_UPPER only, may be left out or empty: the bowls loaded per restock line of this slot, in "
                + "loading order (403 without RESTOCK_EXECUTE).") List<@NotNull @Valid MaintenanceLoadInput> loads,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Issue #89, required: the IN_PROGRESS work order of this machine; the caller is its "
                + "assignee (issue #132; missing: 400 WORK_ORDER_REQUIRED; another caller: 403 NOT_ASSIGNEE, or 404 when they cannot see it; other machine: 409 WORK_ORDER_OTHER_MACHINE; not IN_PROGRESS: 409 "
                + "WORK_ORDER_NOT_IN_PROGRESS).", format = "uuid") UUID workOrderId,
        @Schema(description = "Issue #93, optional: the task of this work order and slot the control is used for, when several fit. Without it the backend picks one. "
                + "An opening no OPEN task allows is 409 OPERATION_NOT_IN_TASKS; closing is always allowed.",
                types = {"string", "null"}, format = "uuid") UUID taskId) {
    public CreateMaintenanceCommandRequest {
        note = note == null || note.isBlank() ? null : note.strip();
    }

    @Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
    public record RemovedBowls(
            @Min(0) @Max(1) @JsonDeserialize(using = InventoryQuantityDeserializer.class) @Schema(requiredMode = Schema.RequiredMode.REQUIRED, minimum = "0", maximum = "1") Integer count,
            @Schema(types = {"string", "null"}) MaintenanceReason reason) {
        @JsonAnySetter
        public void rejectUnknownField(String field, Object value) {
            throw new com.fruitmachine.backend.common.error.UnknownRequestFieldException(field);
        }
    }

    @JsonAnySetter
    public void rejectUnknownField(String field, Object value) {
        throw new com.fruitmachine.backend.common.error.UnknownRequestFieldException(field);
    }
}
