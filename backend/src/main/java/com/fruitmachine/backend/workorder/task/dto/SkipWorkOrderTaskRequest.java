package com.fruitmachine.backend.workorder.task.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

@Schema(description = "Issue #93: why the task is not done (kept in the history).", additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public record SkipWorkOrderTaskRequest(
        @NotBlank @Size(max = 500) @Schema(requiredMode = Schema.RequiredMode.REQUIRED, maxLength = 500, example = "Cột kẹt, cần thợ") String reason) {
    public SkipWorkOrderTaskRequest {
        reason = reason == null ? null : reason.strip();
    }

    @JsonAnySetter
    public void rejectUnknownField(String field, Object value) {
        throw new com.fruitmachine.backend.common.error.UnknownRequestFieldException(field);
    }
}
