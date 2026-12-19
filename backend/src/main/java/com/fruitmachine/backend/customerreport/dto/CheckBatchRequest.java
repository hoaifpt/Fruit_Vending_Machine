package com.fruitmachine.backend.customerreport.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

@Schema(description = "Issue #114: why the batch is taken off sale.", additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public record CheckBatchRequest(@NotBlank @Size(max = 500) @Schema(requiredMode = Schema.RequiredMode.REQUIRED, example = "Hai khách báo trái cây hư") String reason,
        @Schema(types = {"integer", "null"}, format = "int64", description = "Issue #166: version of the report from the last read; "
                + "stale -> 409 STALE_VERSION (params.currentVersion). Omitted: no check.") Long version) {
    public CheckBatchRequest {
        reason = reason == null ? null : reason.strip();
    }

    @JsonAnySetter
    public void rejectUnknownField(String field, Object value) {
        throw new com.fruitmachine.backend.common.error.UnknownRequestFieldException(field);
    }
}
