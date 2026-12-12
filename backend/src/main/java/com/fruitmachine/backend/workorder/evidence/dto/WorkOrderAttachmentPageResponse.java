package com.fruitmachine.backend.workorder.evidence.dto;

import java.util.List;

public record WorkOrderAttachmentPageResponse(List<WorkOrderAttachmentResponse> content, int page, int size, long totalElements, int totalPages) {
}
