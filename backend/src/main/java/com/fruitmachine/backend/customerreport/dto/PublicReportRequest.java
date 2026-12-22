package com.fruitmachine.backend.customerreport.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fruitmachine.backend.customerreport.enums.ReportType;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * The JSON part "report" of the machine form. Validation is done by PublicReportService in a fixed order (the honeypot first), so the fields
 * carry no bean-validation annotations; unknown fields are rejected while reading.
 */
@Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public record PublicReportRequest(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, allowableValues = {"MACHINE_FAULT", "SCREEN_FAULT", "OTHER"},
                description = "A type of the order form is 400 REPORT_TYPE_NOT_ALLOWED.") ReportType type,
        @Schema(types = {"string", "null"}, deprecated = true, description = "Ignored since issue #114: reports about an order use the link of the order.") String orderCode,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, maxLength = 1000, description = "Control characters are removed.") String description,
        @Schema(types = {"string", "null"}, maxLength = 100) String contactName,
        @Schema(types = {"string", "null"}, description = "Optional; ^(0|\\+84)[0-9]{9,10}$.", example = "0901234567") String contactPhone,
        @Schema(types = {"string", "null"}, maxLength = 254) String contactEmail,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Must be true: the customer accepted consentText of the form.") Boolean consent,
        @Schema(types = {"string", "null"}, description = "Honeypot: leave empty. A filled value is accepted silently and nothing is stored.")
        String website) {

    @JsonAnySetter
    public void rejectUnknownField(String field, Object value) {
        throw new com.fruitmachine.backend.common.error.UnknownRequestFieldException(field);
    }

    /** Personal data: never printed. */
    @Override
    public String toString() {
        return "PublicReportRequest[" + type + "]";
    }
}
