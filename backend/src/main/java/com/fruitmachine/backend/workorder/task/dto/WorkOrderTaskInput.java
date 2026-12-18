package com.fruitmachine.backend.workorder.task.dto;

import com.fruitmachine.backend.maintenance.enums.MaintenanceReason;
import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fruitmachine.backend.workorder.task.enums.WorkOrderTaskType;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.UUID;

@Schema(description = "Issue #93: a per-slot job of a work order (or a task template of a maintenance plan). Unknown fields are rejected.",
        additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public record WorkOrderTaskInput(
        @NotNull @Schema(requiredMode = Schema.RequiredMode.REQUIRED, format = "uuid", description = "A slot of the work order's machine.") UUID slotId,
        @NotNull @Schema(requiredMode = Schema.RequiredMode.REQUIRED, allowableValues = {"REFILL", "REMOVE_EXPIRED", "REMOVE_DAMAGED", "EMPTY_COLUMN", "REMOVE_JAMMED", "GATE_SERVICE"}, example = "REMOVE_EXPIRED",
                description = "Issue #125. REMOVE and CLEAR_JAM (issue #118) are 400 TASK_TYPE_RETIRED.") WorkOrderTaskType type,
        @Schema(types = {"string", "null"}, allowableValues = {"BATCH_BLOCKED"}, description = "Issue #125, REMOVE_DAMAGED only: the bowls of a batch taken off sale; "
                + "no inspection needed.")
        MaintenanceReason reasonHint,
        @Size(max = 500) @Schema(types = {"string", "null"}, maxLength = 500, description = "Optional instructions for the Staff. Blank means none.",
                example = "Lấy 2 hộp hết hạn ở đáy cột") String instructions) {
    public WorkOrderTaskInput {
        instructions = instructions == null || instructions.isBlank() ? null : instructions.strip();
    }

    @JsonAnySetter
    public void rejectUnknownField(String field, Object value) {
        throw new com.fruitmachine.backend.common.error.UnknownRequestFieldException(field);
    }
}
