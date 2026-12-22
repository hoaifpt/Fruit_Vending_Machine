package com.fruitmachine.backend.maintenanceplan.dto;

import java.util.List;

public record PlanWorkOrderPageResponse(List<PlanWorkOrderResponse> content, int page, int size, long totalElements, int totalPages) {
}
