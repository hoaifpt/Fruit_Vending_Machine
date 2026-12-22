package com.fruitmachine.backend.maintenanceplan.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.UUID;

@Schema(description = "Issue #82: one checklist template item of a maintenance plan.")
public record PlanChecklistItemResponse(UUID id, int position, @Schema(example = "Vệ sinh khay A") String label, boolean required, boolean photoRequired) {
}
