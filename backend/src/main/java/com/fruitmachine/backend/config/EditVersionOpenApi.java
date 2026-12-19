package com.fruitmachine.backend.config;

import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.responses.ApiResponse;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.springdoc.core.customizers.OpenApiCustomizer;

/**
 * Issue #166: every edit of a product, batch, machine, slot or customer report documents 409 STALE_VERSION (the optional version of the form is
 * stale). Registered before ErrorContractOpenApi.
 */
public final class EditVersionOpenApi {
    static final Set<String> OPERATIONS = Set.of("updateProduct", "updateProductStatus", "uploadProductImage", "deleteProductImage", "unblockProductBatchSale",
            "updateMachine", "updateMachineStatus", "uploadMachineImage", "deleteMachineImage", "updateMachineSlot", "updateMachineSlotStatus",
            "reviewCustomerReport", "confirmCustomerReportRefund", "checkCustomerReportBatch", "resolveCustomerReport", "rejectCustomerReport");
    static final String TEXT = "STALE_VERSION (issue #166): the version sent is not the current one (params.currentVersion); nothing changed, reload";

    private EditVersionOpenApi() {
    }

    public static OpenApiCustomizer customizer() {
        return api -> {
            if (api.getPaths() == null) return;
            api.getPaths().forEach((path, item) -> item.readOperations().forEach(operation -> {
                if (!OPERATIONS.contains(operation.getOperationId()) || operation.getResponses() == null) return;
                ApiResponse conflict = operation.getResponses().get("409");
                if (conflict == null) {
                    Map<String, Object> example = new LinkedHashMap<>();
                    example.put("timestamp", "2026-12-19T00:00:00Z");
                    example.put("status", 409);
                    example.put("error", "Conflict");
                    example.put("code", "STALE_VERSION");
                    example.put("message", "STALE_VERSION: the record was changed meanwhile (version 3); reload and try again");
                    example.put("params", Map.of("currentVersion", 3));
                    example.put("path", path);
                    operation.getResponses().addApiResponse("409", new ApiResponse().description(TEXT).content(new Content().addMediaType("application/json",
                            new MediaType().schema(new Schema<>().$ref("#/components/schemas/ApiErrorResponse")).example(example))));
                } else if (conflict.getDescription() == null || !conflict.getDescription().contains("STALE_VERSION")) {
                    conflict.setDescription((conflict.getDescription() == null ? "" : conflict.getDescription() + "; ") + TEXT);
                }
            }));
        };
    }
}
