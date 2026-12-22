package com.fruitmachine.backend.customerreport.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fruitmachine.backend.customerreport.enums.ReportResolution;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** resolve: FIXED or NO_ACTION_NEEDED (issue #134: REFUNDED only through confirm-refund); reject: SPAM, DUPLICATE or NOT_VALID ("Không đúng sự thật", issue #164). */
@Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public record ReportDecisionRequest(@NotNull @Schema(requiredMode = Schema.RequiredMode.REQUIRED) ReportResolution resolution,
        @Size(max = 1000) @Schema(types = {"string", "null"}, maxLength = 1000, description = "Required to reject (issue #114).") String note,
        @io.swagger.v3.oas.annotations.media.Schema(types = {"integer", "null"}, format = "int64", description = "Issue #166: version from the last read; "
                + "stale -> 409 STALE_VERSION (params.currentVersion). Omitted: no check.") Long version) {
    public ReportDecisionRequest {
        note = note == null || note.isBlank() ? null : note.strip();
    }

    @JsonAnySetter
    public void rejectUnknownField(String field, Object value) {
        throw new com.fruitmachine.backend.common.error.UnknownRequestFieldException(field);
    }
}
