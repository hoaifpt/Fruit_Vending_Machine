package com.fruitmachine.backend.common.error;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.LinkedHashMap;
import java.util.Map;

/** Issue #147: one wrong request field, with a stable code and the values for the sentence. */
@Schema(name = "FieldErrorItem", description = "Issue #147: one wrong request field. `code` is stable (see ErrorCode); `message` is English for logs.")
public record FieldErrorItem(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, example = "plannedQuantity",
                description = "The request field (body property, query or path parameter, multipart part; nested as a.b or a[0].b).") String field,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, example = "EXCEEDS_FREE_SPACE") ErrorCode code,
        @JsonInclude(JsonInclude.Include.NON_EMPTY)
        @Schema(types = {"object", "null"}, example = "{\"free\": 3, \"capacity\": 8, \"staying\": 5}",
                description = "Values for the sentence (e.g. max, min, allowed); omitted when empty.") Map<String, Object> params,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, example = "plannedQuantity exceeds the free space") String message) {
    public FieldErrorItem {
        params = params == null || params.isEmpty() ? Map.of() : java.util.Collections.unmodifiableMap(new LinkedHashMap<>(params));
    }

    public static FieldErrorItem of(String field, ErrorCode code, String message) {
        return new FieldErrorItem(field, code, Map.of(), message);
    }

    public static FieldErrorItem of(String field, ErrorCode code, Map<String, ?> params, String message) {
        return new FieldErrorItem(field, code, params == null ? Map.of() : new LinkedHashMap<>(params), message);
    }
}
