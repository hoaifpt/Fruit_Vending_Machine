package com.fruitmachine.backend.inventory.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;

@Schema(description = "Issue #128: one page of batch stock.")
public record BatchStockPage(List<BatchStockResponse> content, int page, int size, long totalElements, int totalPages) { }
