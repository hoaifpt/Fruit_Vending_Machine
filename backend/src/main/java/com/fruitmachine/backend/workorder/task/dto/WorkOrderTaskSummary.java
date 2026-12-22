package com.fruitmachine.backend.workorder.task.dto;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "Issue #93: task counts of a work order.")
public record WorkOrderTaskSummary(long open, long done, long skipped) { }
