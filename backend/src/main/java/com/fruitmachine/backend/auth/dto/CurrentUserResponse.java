package com.fruitmachine.backend.auth.dto;

import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.UUID;

@Schema(description = "The signed-in user with the roles and permissions currently stored in the database.")
public record CurrentUserResponse(
        @Schema(description = "User id.", requiredMode = Schema.RequiredMode.REQUIRED)
        UUID id,
        @Schema(example = "staff@example.com", requiredMode = Schema.RequiredMode.REQUIRED)
        String email,
        @Schema(example = "Example Staff", requiredMode = Schema.RequiredMode.REQUIRED)
        String fullName,
        @ArraySchema(arraySchema = @Schema(description = "Role names, sorted.", example = "[\"STAFF\"]", requiredMode = Schema.RequiredMode.REQUIRED))
        List<String> roles,
        @ArraySchema(arraySchema = @Schema(description = "Permission codes of those roles, sorted and distinct. Use them to show menus, routes and buttons; "
                + "every endpoint still checks its own permission.", example = "[\"ALERT_READ\", \"BATCH_READ\"]", requiredMode = Schema.RequiredMode.REQUIRED))
        List<String> permissions,
        @Schema(description = "Issue #160: a temporary password must be changed first (403 PASSWORD_CHANGE_REQUIRED on other endpoints).",
                requiredMode = Schema.RequiredMode.REQUIRED)
        boolean mustChangePassword) {
}
