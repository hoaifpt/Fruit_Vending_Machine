package com.fruitmachine.backend.customerreport.dto;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "Issue #114: the bank account the customer declared for the refund. Masked: the last 4 digits and the initials of the holder.")
public record ReportBankResponse(String bankName, @Schema(example = "****6789") String accountNumber, @Schema(example = "N.V.A") String accountHolder,
        @Schema(description = "false only for PAYMENT_REFUND holders in the detail of a report or of one refund candidate.") boolean masked) {

    /** Never the account itself, whatever prints the object. */
    @Override
    public String toString() {
        return "ReportBankResponse[masked=" + masked + "]";
    }
}
