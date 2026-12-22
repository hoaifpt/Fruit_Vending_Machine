package com.fruitmachine.backend.customerreport.dto;

import com.fruitmachine.backend.customerreport.enums.ReportResolution;
import com.fruitmachine.backend.customerreport.enums.ReportStatus;
import com.fruitmachine.backend.customerreport.enums.ReportType;
import com.fruitmachine.backend.customerreport.enums.ReportVerdict;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record CustomerReportDetailResponse(UUID id, String code, ReportType type, ReportStatus status, ReportVerdict verdict,
        UUID machineId, String machineCode, String machineName, String description,
        @Schema(description = "The order code as typed (normalised), or the code of the order of the link.") String orderCodeInput,
        @Schema(description = "The verified order; null when not found or not checked.") ReportOrderResponse order,
        @Schema(description = "WRONG_ITEM and SPOILED_FRUIT: the batch of the sold bowl.") ReportBatchResponse batch,
        ReportContactResponse contact, List<ReportPhotoResponse> photos, ReportWorkOrderResponse workOrder,
        ReportResolution resolution, String resolutionNote, ReportActorResponse resolvedBy, Instant resolvedAt,
        Instant createdAt, Instant updatedAt,
        @Schema(types = {"string", "null"}, format = "uuid", description = "Issue #113: set on a follow-up: the report it belongs to.") UUID parentReportId,
        @Schema(description = "Issue #113: later submissions for the same order, oldest first.") List<ReportFollowUpResponse> followUps,
        @Schema(nullable = true, description = "Issue #114: null for a report from before the two forms.") com.fruitmachine.backend.customerreport.enums.ReportForm form,
        @Schema(nullable = true, description = "Issue #114: the column the sold bowl came from.") ReportSlotResponse slot,
        @Schema(nullable = true, description = "Issue #114: in full for PAYMENT_REFUND holders; null without one or once deleted.") ReportBankResponse bank,
        @Schema(types = {"string", "null"}, format = "date-time", description = "Issue #114: when the bank details were deleted (30 days after the report was closed or the order refunded).")
        Instant bankPurgedAt,
        @Schema(nullable = true, description = "Issue #114: null when the report has no batch.") SameBatchReportsResponse sameBatchReports,
        @io.swagger.v3.oas.annotations.media.Schema(requiredMode = io.swagger.v3.oas.annotations.media.Schema.RequiredMode.REQUIRED, description = "Issue #166: "
                + "send it back with an edit (stale -> 409 STALE_VERSION).") long version) {
}
