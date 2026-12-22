package com.fruitmachine.backend.inventory.dto;

import com.fruitmachine.backend.order.dto.HandedToCustomer;
import jakarta.validation.Valid;
import com.fasterxml.jackson.annotation.JsonAnySetter;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.*;
import java.util.UUID;

@Schema(description = "Issue #89: a bowl taken out by hand by the Staff executing an assigned IN_PROGRESS work order of the bowl's machine. Issue #93: "
        + "the removal belongs to an OPEN task of that work order on the bowl's slot (issue #125: REMOVE_EXPIRED: an expired bowl; REMOVE_DAMAGED: any, with "
        + "BATCH_BLOCKED a bowl of that batch; EMPTY_COLUMN: any but a jammed one; REMOVE_JAMMED: a DISPENSE_FAILED bowl), else 409 OPERATION_NOT_IN_TASKS; the task gives the default reason and is the history "
        + "reference. Under a work order started before tasks existed the reason is free and the work order is the reference. Actor is server-controlled.",
        additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public record RemoveInventoryRequest(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "The IN_PROGRESS work order of the bowl's machine assigned to the caller "
                + "(missing: 400 WORK_ORDER_REQUIRED).", format = "uuid") UUID workOrderId,
        @Size(min = 1, max = 500)
        @Schema(types = {"string", "null"}, description = "Issue #118: EXPIRED, DAMAGED, DISPENSE_FAILED, RESTOCK, INSPECTION, BATCH_BLOCKED or "
                + "OTHER (needs a note); left out: the default of the task. Free text and required (nonblank, at most 500 characters) under a work order started "
                + "before tasks existed.", example = "EXPIRED") String reason,
        @Schema(types = {"string", "null"}, format = "uuid", description = "Issue #93, optional: the task the removal is for when several fit.") UUID taskId,
        @Size(max = 450) @Schema(types = {"string", "null"}, maxLength = 450, description = "Issue #93: what was found; required with "
                + "reason OTHER. Stored after the reason in the history.") String note,
        @Valid @Schema(nullable = true, description = "Issue #116, DISPENSE_FAILED bowl of a REMOVE_JAMMED task only: it is given to the customer of this order: the bowl becomes SOLD and "
                + "the order COMPLETED. Left out: the bowl is REMOVED and the order waits for a refund. 409 HAND_OVER_NOT_ALLOWED unless the bowl was reserved "
                + "for this paid, DISPENSE_FAILED, not refunded order.") HandedToCustomer handedToCustomer) {
    public RemoveInventoryRequest {
        reason = reason == null || reason.isBlank() ? null : reason.strip();
        note = note == null || note.isBlank() ? null : note.strip();
    }
    @JsonAnySetter public void rejectUnknown(String field, Object value) { throw new com.fruitmachine.backend.common.error.UnknownRequestFieldException(field); }
}
