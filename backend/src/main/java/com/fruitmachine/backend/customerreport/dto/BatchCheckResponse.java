package com.fruitmachine.backend.customerreport.dto;

import com.fruitmachine.backend.product.batch.dto.ProductBatchResponse;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.UUID;

@Schema(description = "Issue #114: the batch, off sale, and one work order per machine that holds bowls of it.")
public record BatchCheckResponse(ProductBatchResponse batch, List<RecallWorkOrder> workOrders) {
    public record RecallWorkOrder(UUID id, String code, UUID machineId, String machineCode, @Schema(description = "Columns to empty.") List<String> slotCodes) {
    }
}
