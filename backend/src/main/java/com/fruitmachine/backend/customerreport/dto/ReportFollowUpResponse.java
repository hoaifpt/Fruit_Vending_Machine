package com.fruitmachine.backend.customerreport.dto;

import com.fruitmachine.backend.customerreport.enums.ReportType;
import com.fruitmachine.backend.customerreport.enums.ReportVerdict;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Schema(description = "Issue #113: a later submission for the same order while its report was open. Reviewed and closed together with that report.")
public record ReportFollowUpResponse(UUID id, String code, ReportType type, ReportVerdict verdict, String description, ReportContactResponse contact,
        @Schema(description = "Read the files with the follow-up's own id: GET /customer-reports/{followUpId}/photos/{photoId}.") List<ReportPhotoResponse> photos,
        Instant createdAt, @Schema(nullable = true, description = "Issue #114: the account given with this submission.") ReportBankResponse bank) {
}
