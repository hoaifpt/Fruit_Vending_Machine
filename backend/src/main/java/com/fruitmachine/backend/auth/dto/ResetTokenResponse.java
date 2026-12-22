package com.fruitmachine.backend.auth.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;

/** Issue #143: a reset link that can still be used, and until when. */
public record ResetTokenResponse(@Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "When the link stops working.") Instant expiresAt) {
}
