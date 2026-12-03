package com.fruitmachine.backend.workorder.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.UUID;

@Schema(description = "Issue #82: one checklist item of a work order.")
public record WorkOrderChecklistItemResponse(
        UUID id,
        @Schema(description = "1-based order.") int position,
        @Schema(example = "Vệ sinh khay A") String label,
        @Schema(description = "Must be checked before submit (CHECKLIST_INCOMPLETE).") boolean required,
        @Schema(description = "Needs a CHECKLIST photo before submit (CHECKLIST_PHOTO_REQUIRED).") boolean photoRequired,
        boolean checked,
        @Schema(nullable = true) Instant checkedAt,
        @Schema(nullable = true) WorkOrderResponse.WorkOrderUser checkedBy,
        @Schema(nullable = true) String note,
        @Schema(description = "CHECKLIST photos attached to this item (not deleted).") long photoCount) {
}
