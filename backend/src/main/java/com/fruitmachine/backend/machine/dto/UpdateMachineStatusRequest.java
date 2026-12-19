package com.fruitmachine.backend.machine.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fruitmachine.backend.machine.enums.MachineStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;

@Schema(description = "Set administrative machine status without deleting histories.",
        additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public record UpdateMachineStatusRequest(
        @NotNull @Schema(description = "ACTIVE, INACTIVE or MAINTENANCE; administrative configuration, not connectivity.", example = "MAINTENANCE")
        MachineStatus status,
        @io.swagger.v3.oas.annotations.media.Schema(types = {"integer", "null"}, format = "int64", description = "Issue #166: version from the last read; "
                + "stale -> 409 STALE_VERSION (params.currentVersion). Omitted: no check.") Long version) {
    @JsonAnySetter
    public void rejectUnknownField(String field, Object value) {
        throw new com.fruitmachine.backend.common.error.UnknownRequestFieldException(field);
    }
}
