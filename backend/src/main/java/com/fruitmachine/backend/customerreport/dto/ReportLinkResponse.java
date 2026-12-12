package com.fruitmachine.backend.customerreport.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.UUID;

/** The public report URL of a machine or of one order (shown as a QR code by the kiosk). */
public record ReportLinkResponse(UUID machineId,
        @Schema(example = "https://staging.freshvend.vn/report/o/Q2x9…") String url,
        @Schema(description = "Issue #113: end of an order link (7 days after the order), UTC; null for a machine link.", types = {"string", "null"}, format = "date-time")
        java.time.Instant expiresAt) {
}
