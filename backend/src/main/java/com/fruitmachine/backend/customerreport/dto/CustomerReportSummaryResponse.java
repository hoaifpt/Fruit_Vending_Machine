package com.fruitmachine.backend.customerreport.dto;

import com.fruitmachine.backend.customerreport.enums.ReportResolution;
import com.fruitmachine.backend.customerreport.enums.ReportStatus;
import com.fruitmachine.backend.customerreport.enums.ReportType;
import com.fruitmachine.backend.customerreport.enums.ReportVerdict;
import java.time.Instant;
import java.util.UUID;

public record CustomerReportSummaryResponse(UUID id, String code, ReportType type, ReportStatus status, ReportVerdict verdict, UUID machineId,
        String machineCode, String orderCode, UUID orderId, ReportContactResponse contact, ReportWorkOrderResponse workOrder,
        ReportResolution resolution, Instant createdAt, Instant resolvedAt,
        @io.swagger.v3.oas.annotations.media.Schema(description = "Issue #113: later submissions for the same order; they are not listed on their own.") long followUpCount,
        @io.swagger.v3.oas.annotations.media.Schema(nullable = true, description = "Issue #114: always masked in a list.") ReportBankResponse bank,
        @io.swagger.v3.oas.annotations.media.Schema(requiredMode = io.swagger.v3.oas.annotations.media.Schema.RequiredMode.REQUIRED, description = "Issue #166: "
                + "send it back with an edit (stale -> 409 STALE_VERSION).") long version) {
}
