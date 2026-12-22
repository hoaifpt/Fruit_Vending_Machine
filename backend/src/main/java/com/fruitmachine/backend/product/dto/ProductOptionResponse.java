package com.fruitmachine.backend.product.dto;

import com.fruitmachine.backend.product.enums.ProductStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.UUID;

@Schema(description = "Issue #107: one choice of a select box.")
public record ProductOptionResponse(UUID id, String sku, String name, ProductStatus status) {
}
