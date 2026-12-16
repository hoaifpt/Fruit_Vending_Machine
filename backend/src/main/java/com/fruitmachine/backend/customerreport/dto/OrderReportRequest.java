package com.fruitmachine.backend.customerreport.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fruitmachine.backend.customerreport.enums.ReportType;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * Issues #113, #114: the JSON part "report" of the order form. Order and machine come from the link: an order code is an unknown field (400).
 * Validated by PublicReportService, which names every missing field at once.
 */
@Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public record OrderReportRequest(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, allowableValues = {"PAID_NOT_RECEIVED", "WRONG_ITEM", "SPOILED_FRUIT"},
                description = "WRONG_ITEM and SPOILED_FRUIT need at least one photo.") ReportType type,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, maxLength = 1000, description = "Control characters are removed.") String description,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, maxLength = 100) String contactName,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "^(0|\\+84)[0-9]{9,10}$", example = "0901234567") String contactPhone,
        @Schema(types = {"string", "null"}, maxLength = 254) String contactEmail,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, maxLength = 100, example = "Vietcombank") String bankName,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "6 to 20 digits; spaces are removed. Stored encrypted.", example = "0123456789") String bankAccountNumber,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, maxLength = 100, description = "Stored encrypted, in upper case.", example = "NGUYEN VAN A") String bankAccountHolder,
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
        return "OrderReportRequest[" + type + "]";
    }
}
