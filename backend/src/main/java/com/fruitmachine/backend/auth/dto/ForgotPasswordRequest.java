package com.fruitmachine.backend.auth.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** Issue #143: the email of the account whose password was forgotten (trimmed, lower-cased). */
@Schema(description = "The account email. The answer is the same whether it is registered or not.")
public record ForgotPasswordRequest(
        @NotBlank @Email @Size(max = 254)
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, format = "email", maxLength = 254, example = "staff@example.com") String email) {
    public ForgotPasswordRequest {
        email = email == null ? null : email.strip().toLowerCase(java.util.Locale.ROOT);
    }

    @JsonAnySetter
    public void rejectUnknownField(String field, Object value) {
        throw new com.fruitmachine.backend.common.error.UnknownRequestFieldException(field);
    }

    @Override
    public String toString() {
        return "ForgotPasswordRequest[email=REDACTED]";
    }
}
