package com.fruitmachine.backend.workorder.evidence.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

@Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE, description = "Issue #82: one checklist item, in list order.")
public record ChecklistItemInput(
        @NotBlank @Size(max = 200) @Schema(requiredMode = Schema.RequiredMode.REQUIRED, maxLength = 200, example = "Vệ sinh khay A") String label,
        @Schema(types = {"boolean", "null"}, description = "Default true.") Boolean required,
        @Schema(types = {"boolean", "null"}, description = "A CHECKLIST photo is required. Default false.") Boolean photoRequired) {
    public ChecklistItemInput {
        label = label == null ? null : label.strip();
    }

    public boolean isRequired() {
        return required == null || required;
    }

    public boolean isPhotoRequired() {
        return photoRequired != null && photoRequired;
    }

    @JsonAnySetter
    public void rejectUnknownField(String field, Object value) {
        throw new com.fruitmachine.backend.common.error.UnknownRequestFieldException(field);
    }
}
