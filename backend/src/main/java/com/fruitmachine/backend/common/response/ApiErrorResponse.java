package com.fruitmachine.backend.common.response;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fruitmachine.backend.common.error.ErrorCode;
import com.fruitmachine.backend.common.error.FieldErrorItem;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Every error the API answers. Issue #147: {@code code} is stable and never null; {@code params} carry the values for the sentence;
 * {@code fieldErrors} is a list of fields with their own codes. {@code message} stays English, for logs and developers.
 */
@Schema(name = "ApiErrorResponse", description = "Issue #147: every error response. Show text by `code` (+ `params`), never by `message`.")
public record ApiErrorResponse(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Instant timestamp,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, example = "409") int status,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, example = "Conflict") String error,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, example = "JAM_LOWER_GATE_ONLY") ErrorCode code,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, example = "JAM_LOWER_GATE_ONLY: column A1 only has a jammed-bowl task; use the lower gate",
                description = "English, for logs and developers; may change. A code prefix stays in front where it was.") String message,
        @JsonInclude(JsonInclude.Include.NON_EMPTY)
        @Schema(types = {"object", "null"}, example = "{\"slotCode\": \"A1\"}",
                description = "Values for the sentence of the code; omitted when empty. Never secrets.") Map<String, Object> params,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, example = "/api/v1/machines/3f0c.../maintenance-commands") String path,
        @JsonInclude(JsonInclude.Include.NON_EMPTY)
        @Schema(nullable = true, description = "The wrong fields, each with its code; omitted when empty (was an object field → message before issue #147).")
        List<FieldErrorItem> fieldErrors) {
    public ApiErrorResponse {
        if (code == null) throw new IllegalArgumentException("code is required");
        params = params == null || params.isEmpty() ? Map.of() : java.util.Collections.unmodifiableMap(new LinkedHashMap<>(params));
        fieldErrors = fieldErrors == null ? List.of() : List.copyOf(fieldErrors);
    }

    /** An error with no params or field errors. */
    public static ApiErrorResponse of(int status, String error, ErrorCode code, String message, String path) {
        return new ApiErrorResponse(Instant.now(), status, error, code, message, Map.of(), path, List.of());
    }
}
