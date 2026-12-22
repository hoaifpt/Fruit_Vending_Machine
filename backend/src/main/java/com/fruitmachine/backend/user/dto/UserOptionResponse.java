package com.fruitmachine.backend.user.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.UUID;

@Schema(description = "Issue #107: one choice of a select box.")
public record UserOptionResponse(UUID id, String fullName, String email, @Schema(description = "Role names, sorted.") List<String> roles) {
}
