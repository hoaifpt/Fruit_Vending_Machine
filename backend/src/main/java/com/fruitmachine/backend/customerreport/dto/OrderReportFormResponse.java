package com.fruitmachine.backend.customerreport.dto;

import com.fruitmachine.backend.customerreport.enums.ReportType;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;
import java.util.Map;

@Schema(description = "Issue #113: what the report page of an order shows, read-only. Nothing about the payment or the payer.")
public record OrderReportFormResponse(
        @Schema(description = "Always ORDER: the form of one order.", allowableValues = "ORDER") String kind,
        String machineName, String machineCode,
        @Schema(example = "ORD-20261212-K7QF2M9A") String orderCode, String productName,
        @Schema(description = "Amount of the order, VND.", example = "17500") long amount,
        @Schema(description = "When the order was created, UTC.") Instant purchasedAt,
        @Schema(description = "The link answers 410 from this instant on, UTC.") Instant expiresAt,
        List<ReportType> types,
        @Schema(description = "Per type the fields that must be filled in; photos = at least one photo.") Map<ReportType, List<String>> requiredFields,
        @Schema(description = "Text the customer accepts with consent = true; it names the bank details (issue #114).") String consentText,
        int maxPhotos, int maxPhotoBytes,
        @Schema(description = "Issue #164: the report already sent for this order (one report per order); null when none. A new submission "
                + "answers 409 REPORT_ALREADY_EXISTS.", types = {"string", "null"}, example = "RPT-20261216-K7QF") String existingReportCode) {
}
