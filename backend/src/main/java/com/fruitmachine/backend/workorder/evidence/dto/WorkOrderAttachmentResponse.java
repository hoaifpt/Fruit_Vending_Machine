package com.fruitmachine.backend.workorder.evidence.dto;

import com.fruitmachine.backend.workorder.dto.WorkOrderResponse;
import com.fruitmachine.backend.workorder.evidence.enums.AttachmentPhase;
import com.fruitmachine.backend.workorder.evidence.enums.EvidenceFlag;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Schema(description = "Issue #82: a photo of a work order. url and thumbnailUrl are signed read-only links that expire after a few minutes: list "
        + "again for fresh ones.")
public record WorkOrderAttachmentResponse(
        UUID id, UUID workOrderId, AttachmentPhase phase,
        @Schema(nullable = true, description = "Set for phase CHECKLIST.") UUID checklistItemId,
        @Schema(nullable = true) String caption,
        WorkOrderResponse.WorkOrderUser uploadedBy,
        Instant uploadedAt,
        @Schema(nullable = true, description = "EXIF capture time read before the metadata was removed; null when the photo had none.") Instant capturedAt,
        @Schema(example = "image/jpeg") String contentType,
        int width, int height,
        @Schema(description = "Signals about the photo; they never block anything.") List<EvidenceFlag> flags,
        @Schema(nullable = true, description = "The attachment of another work order with the same image (flag DUPLICATE_PHOTO).") DuplicateOf duplicateOf,
        @Schema(example = "https://stfreshvendstg.blob.core.windows.net/private/work-orders/7c1e/9b2f.jpg?sv=...&sig=...") String url,
        @Schema(example = "https://stfreshvendstg.blob.core.windows.net/private/work-orders/7c1e/9b2f-thumb.jpg?sv=...&sig=...") String thumbnailUrl) {

    public record DuplicateOf(UUID attachmentId, UUID workOrderId, String workOrderCode) { }
}
