package com.fruitmachine.backend.customerreport.dto;

import com.fruitmachine.backend.customerreport.enums.ReportStatus;
import com.fruitmachine.backend.customerreport.enums.ReportType;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Schema(description = "Issue #114: reports of other orders about the same batch in the last 7 days, newest first.")
public record SameBatchReportsResponse(@Schema(description = "All of them; the list holds at most 20.") long count, List<SameBatchReport> reports) {
    public record SameBatchReport(UUID id, String code, ReportType type, ReportStatus status, String orderCode, Instant createdAt) {
    }
}
