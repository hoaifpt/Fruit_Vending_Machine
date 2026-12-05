package com.fruitmachine.backend.sensor.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.time.Instant;

@Schema(description = "One stored telemetry reading (temperature only).")
public record TelemetryReadingResponse(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Backend receive instant, UTC.") Instant recordedAt,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Temperature in Celsius, 2 decimals.", example = "4.70") BigDecimal temperature) { }
