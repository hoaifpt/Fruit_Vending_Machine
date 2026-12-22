package com.fruitmachine.backend.workorder.evidence.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;

@Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE,
        description = "Issue #82: the checklist template of a maintenance plan (replaces the current one; work orders already generated keep theirs).")
public record ReplacePlanChecklistRequest(
        @NotNull @Size(max = 30) @Valid @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "0..30 items in order; empty = no template.") List<ChecklistItemInput> items) {

    @JsonAnySetter
    public void rejectUnknownField(String field, Object value) {
        throw new com.fruitmachine.backend.common.error.UnknownRequestFieldException(field);
    }
}
