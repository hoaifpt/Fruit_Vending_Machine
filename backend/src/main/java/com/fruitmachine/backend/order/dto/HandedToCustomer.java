package com.fruitmachine.backend.order.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import java.util.UUID;

@Schema(description = "Issue #116: the jammed bowl is given to the customer who paid for it instead of being discarded.",
        additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public record HandedToCustomer(@NotNull @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "The DISPENSE_FAILED order this bowl was reserved for.") UUID orderId) {
    @JsonAnySetter
    public void rejectUnknownField(String field, Object value) {
        throw new com.fruitmachine.backend.common.error.UnknownRequestFieldException(field);
    }
}
