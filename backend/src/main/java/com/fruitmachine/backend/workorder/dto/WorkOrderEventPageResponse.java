package com.fruitmachine.backend.workorder.dto;

import java.util.List;

public record WorkOrderEventPageResponse(List<WorkOrderEventResponse> content, int page, int size, long totalElements, int totalPages) {
}
