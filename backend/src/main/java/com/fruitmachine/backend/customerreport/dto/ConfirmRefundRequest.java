package com.fruitmachine.backend.customerreport.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fruitmachine.backend.payment.refund.dto.RefundPaymentRequest;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

@Schema(description = "Issue #114: the transfer the administrator already made in the banking app.", additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public record ConfirmRefundRequest(
        @NotBlank @Pattern(regexp = RefundPaymentRequest.TRANSFER_REF) @Schema(requiredMode = Schema.RequiredMode.REQUIRED, pattern = RefundPaymentRequest.TRANSFER_REF,
                minLength = 4, maxLength = 64, example = "FT26317123456789") String transferReference,
        @Size(max = 500) @Schema(types = {"string", "null"}, maxLength = 500) String note,
        @io.swagger.v3.oas.annotations.media.Schema(types = {"integer", "null"}, format = "int64", description = "Issue #166: version from the last read; "
                + "stale -> 409 STALE_VERSION (params.currentVersion). Omitted: no check.") Long version) {
    public ConfirmRefundRequest {
        transferReference = transferReference == null ? null : transferReference.strip();
        note = note == null || note.isBlank() ? null : note.strip();
    }

    @JsonAnySetter
    public void rejectUnknownField(String field, Object value) {
        throw new com.fruitmachine.backend.common.error.UnknownRequestFieldException(field);
    }
}
