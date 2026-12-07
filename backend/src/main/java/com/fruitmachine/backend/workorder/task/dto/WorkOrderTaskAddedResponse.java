package com.fruitmachine.backend.workorder.task.dto;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "Issue #93: the added task, with a warning when REMOVE_ITEM cannot reach every in-scope bowl.")
public record WorkOrderTaskAddedResponse(
        WorkOrderTaskResponse task,
        @Schema(description = "Same as task.requiresEmptyColumn: the Admin should add an EMPTY_COLUMN task on this slot.") boolean requiresEmptyColumn) { }
