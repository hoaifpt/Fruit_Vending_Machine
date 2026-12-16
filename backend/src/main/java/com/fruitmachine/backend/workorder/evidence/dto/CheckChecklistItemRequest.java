package com.fruitmachine.backend.workorder.evidence.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

@Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE, description = "Issue #82: tick or untick a checklist item.")
public record CheckChecklistItemRequest(
        @NotNull @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Boolean checked,
        @Size(max = 500) @Schema(types = {"string", "null"}, maxLength = 500, example = "Đã lau sạch") String note) {
    public CheckChecklistItemRequest {
        note = note == null || note.isBlank() ? null : note.strip();
    }

    @JsonAnySetter
    public void rejectUnknownField(String field, Object value) {
        throw new com.fruitmachine.backend.common.error.UnknownRequestFieldException(field);
    }
}
