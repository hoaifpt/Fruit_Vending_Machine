package com.fruitmachine.backend.workorder.task.dto;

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
        @NotNull @Schema(requiredMode = Schema.RequiredMode.REQUIRED, example = "REMOVE_EXPIRED") WorkOrderTaskType type,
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
