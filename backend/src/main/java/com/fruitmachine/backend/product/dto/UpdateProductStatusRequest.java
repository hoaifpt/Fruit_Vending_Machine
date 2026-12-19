package com.fruitmachine.backend.product.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fruitmachine.backend.product.enums.ProductStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;

@Schema(description = "Activate/deactivate catalog product without deleting histories.",
        additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public record UpdateProductStatusRequest(
        @NotNull @Schema(description = "ACTIVE permits future use; INACTIVE disables new use without deletion.", example = "INACTIVE")
        ProductStatus status,
        @io.swagger.v3.oas.annotations.media.Schema(types = {"integer", "null"}, format = "int64", description = "Issue #166: version from the last read; "
                + "stale -> 409 STALE_VERSION (params.currentVersion). Omitted: no check.") Long version) {
    @JsonAnySetter
    public void rejectUnknownField(String field, Object value) {
        throw new com.fruitmachine.backend.common.error.UnknownRequestFieldException(field);
    }
}
