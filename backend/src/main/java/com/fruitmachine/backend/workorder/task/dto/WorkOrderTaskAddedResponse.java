package com.fruitmachine.backend.workorder.task.dto;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "Issue #93: the added task.")
public record WorkOrderTaskAddedResponse(WorkOrderTaskResponse task) { }
