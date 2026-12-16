package com.fruitmachine.backend.product.batch.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

@Schema(description = "Issue #114: why the batch is sold again.", additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public record UnblockBatchSaleRequest(@NotBlank @Size(max = 500) @Schema(requiredMode = Schema.RequiredMode.REQUIRED, example = "Đã kiểm tra, lô bình thường") String note) {
    public UnblockBatchSaleRequest {
        note = note == null ? null : note.strip();
    }

    @JsonAnySetter
    public void rejectUnknownField(String field, Object value) {
        throw new com.fruitmachine.backend.common.error.UnknownRequestFieldException(field);
    }
}
