package com.fruitmachine.backend.config;

import com.fruitmachine.backend.common.error.ErrorCode;
import com.fruitmachine.backend.common.error.ErrorCodes;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springdoc.core.customizers.OpenApiCustomizer;

/**
 * Issue #147: the error contract in the OpenAPI document. ErrorCode lists every code with its description (x-enum-descriptions and the
 * description); the error examples written per area get their code and the list form of fieldErrors. OpenApiConfig registers it last.
 */
public final class ErrorContractOpenApi {
    /** Example messages without a code prefix → their code. */
    private static final Map<String, ErrorCode> EXAMPLE_CODES = Map.ofEntries(
            Map.entry("Request body is missing or malformed", ErrorCode.MALFORMED_BODY),
            Map.entry("Request validation failed", ErrorCode.VALIDATION_FAILED),
            Map.entry("Invalid email or password", ErrorCode.INVALID_CREDENTIALS),
            Map.entry("Email is already in use", ErrorCode.DUPLICATE),
            Map.entry("SKU is already in use", ErrorCode.DUPLICATE),
            Map.entry("Machine code is already in use", ErrorCode.DUPLICATE),
            Map.entry("Slot code is already in use for this machine", ErrorCode.DUPLICATE),
            Map.entry("Batch code is already in use", ErrorCode.DUPLICATE),
            Map.entry("You cannot disable or lock your own account", ErrorCode.SELF_STATUS_CHANGE),
            Map.entry("The last active administrator cannot be disabled or locked", ErrorCode.LAST_ADMIN),
            Map.entry("Product not found", ErrorCode.PRODUCT_NOT_FOUND),
            Map.entry("Product must be ACTIVE to create a batch", ErrorCode.PRODUCT_INACTIVE),
            Map.entry("Alert is already resolved", ErrorCode.ALERT_RESOLVED));

    private ErrorContractOpenApi() {
    }

    /** Registered last in OpenApiConfig, so it sees the examples the other customizers wrote. */
    public static OpenApiCustomizer customizer() {
        return api -> {
            if (api.getComponents() != null && api.getComponents().getSchemas() != null) {
                @SuppressWarnings("rawtypes")
                Schema codes = api.getComponents().getSchemas().get("ErrorCode");
                if (codes != null) {
                    codes.setDescription("Issue #147: stable machine code of an error or a field error. Codes are a contract: renaming one is a "
                            + "breaking change. Show text by code and params, never by message.\n\n"
                            + Arrays.stream(ErrorCode.values()).map(c -> "- `" + c.name() + "`: " + c.description()).collect(Collectors.joining("\n")));
                    codes.addExtension("x-enum-descriptions", Arrays.stream(ErrorCode.values()).map(ErrorCode::description).toList());
                }
            }
            if (api.getPaths() == null) return;
            api.getPaths().values().forEach(path -> path.readOperations().forEach(operation -> {
                if (operation.getResponses() == null) return;
                operation.getResponses().forEach((status, response) -> {
                    if (!status.matches("[45]\\d\\d")) return;
                    Content content = response.getContent();
                    if (content == null) return;
                    MediaType json = content.get("application/json");
                    if (json == null) return;
                    if (json.getExample() instanceof Map<?, ?> example) json.setExample(upgrade(example, Integer.parseInt(status)));
                    if (json.getExamples() != null) json.getExamples().values().forEach(e -> {
                        if (e.getValue() instanceof Map<?, ?> value) e.setValue(upgrade(value, Integer.parseInt(status)));
                    });
                });
            }));
        };
    }

    /** An error example in the issue #147 shape (unchanged when it already has a code or is not an error body). */
    static Object upgrade(Map<?, ?> example, int status) {
        if (!example.containsKey("message") || !example.containsKey("status") || example.containsKey("code")) return example;
        String message = String.valueOf(example.get("message"));
        ErrorCode code = ErrorCodes.fromMessage(message).orElse(EXAMPLE_CODES.getOrDefault(message, ErrorCodes.forStatus(status)));
        Map<String, Object> out = new LinkedHashMap<>();
        for (String key : List.of("timestamp", "status", "error")) if (example.containsKey(key)) out.put(key, example.get(key));
        out.put("code", code.name());
        out.put("message", example.get("message"));
        if (example.get("params") != null) out.put("params", example.get("params"));
        if (example.containsKey("path")) out.put("path", example.get("path"));
        Object fields = example.get("fieldErrors");
        if (fields instanceof Map<?, ?> map && !map.isEmpty()) {
            List<Map<String, Object>> list = new ArrayList<>();
            map.forEach((field, text) -> {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("field", String.valueOf(field));
                item.put("code", fieldCode(String.valueOf(text), code).name());
                item.put("message", String.valueOf(text));
                list.add(item);
            });
            out.put("fieldErrors", list);
        } else if (fields instanceof List<?> list && !list.isEmpty()) {
            out.put("fieldErrors", list);
        }
        return out;
    }

    private static ErrorCode fieldCode(String text, ErrorCode top) {
        String t = text.toLowerCase(java.util.Locale.ROOT);
        if (t.startsWith("must not be blank") || t.startsWith("must not be null") || t.startsWith("must not be empty") || t.endsWith(" is required")) return ErrorCode.REQUIRED;
        if (t.contains("well-formed email")) return ErrorCode.EMAIL;
        if (t.startsWith("size must be between") || t.contains("must not exceed") || t.contains("at most")) return ErrorCode.TOO_LONG;
        if (t.startsWith("must be greater than or equal")) return ErrorCode.MIN;
        if (t.startsWith("must be less than or equal")) return ErrorCode.MAX;
        if (t.startsWith("must be greater than 0") || t.startsWith("must be greater than or equal to 0")) return ErrorCode.POSITIVE;
        if (top != ErrorCode.VALIDATION_FAILED && top != ErrorCode.BAD_REQUEST && top != ErrorCode.MALFORMED_BODY) return top;
        return ErrorCode.INVALID_VALUE;
    }
}
