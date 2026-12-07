package com.fruitmachine.backend.inventory.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.*;
import java.util.UUID;

@Schema(description = "Issue #89: a bowl taken out by hand by the Staff executing an assigned IN_PROGRESS work order of the bowl's machine. The reason "
        + "is stored on the append-only per-item history, the work order as its reference. Actor is server-controlled.",
        additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public record RemoveInventoryRequest(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "The IN_PROGRESS work order of the bowl's machine assigned to the caller "
                + "(missing: 400 WORK_ORDER_REQUIRED).", format = "uuid") UUID workOrderId,
        @NotBlank @Size(min = 1, max = 500)
        @Schema(description = "Nonblank reason, stripped, maximum 500 characters.", example = "Expired fruit removed during maintenance") String reason) {
    public RemoveInventoryRequest { reason = reason == null ? null : reason.strip(); }
    @JsonAnySetter public void rejectUnknown(String field, Object value) { throw new IllegalArgumentException("Unknown request field"); }
}
