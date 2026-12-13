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
        @NotNull @Schema(requiredMode = Schema.RequiredMode.REQUIRED, allowableValues = {"REFILL", "REMOVE", "CLEAR_JAM"}, example = "REMOVE",
                description = "Issue #118. The older types are 400 TASK_TYPE_RETIRED.") WorkOrderTaskType type,
        @Schema(types = {"string", "null"}, allowableValues = {"EXPIRED", "DAMAGED", "BATCH_BLOCKED"}, description = "Issue #118, REMOVE only: which bowls to take "
                + "out; the default reason when they are removed, and when the task is met (no such bowl left; DAMAGED: marked by hand). Left out: the whole column.")
        MaintenanceReason reasonHint,
        @Size(max = 500) @Schema(types = {"string", "null"}, maxLength = 500, description = "Optional instructions for the Staff. Blank means none.",
                example = "Lấy 2 tô hết hạn ở đáy cột") String instructions) {
    public WorkOrderTaskInput {
        instructions = instructions == null || instructions.isBlank() ? null : instructions.strip();
    }

    @JsonAnySetter
    public void rejectUnknownField(String field, Object value) {
        throw new IllegalArgumentException("Unknown request field");
    }
}
