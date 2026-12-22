package com.fruitmachine.backend.customerreport.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.Map;
import com.fruitmachine.backend.customerreport.enums.ReportType;
import java.util.List;

/** What the public machine form needs: the machine, its report types with their required fields, and the limits. */
public record ReportFormResponse(@Schema(description = "Always MACHINE (issue #114).", allowableValues = "MACHINE") String kind, String machineName, String machineCode,
        List<ReportType> types, @Schema(description = "Per type the fields that must be filled in.") Map<ReportType, List<String>> requiredFields,
        @Schema(description = "Text the customer accepts with consent = true.") String consentText, int maxPhotos, int maxPhotoBytes) {
}
