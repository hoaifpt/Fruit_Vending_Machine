package com.fruitmachine.backend.machine.dto.slot;

import com.fruitmachine.backend.machine.enums.SlotStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.UUID;

@Schema(description = "Slot identity, parent UUID, capacity, stock thresholds and status only; no nested entities or current stock.")
public record MachineSlotResponse(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Slot UUID.") UUID id,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Immutable owning machine UUID.") UUID machineId,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Immutable physical column of the machine: A or B, unique within the machine.", allowableValues = {"A", "B"}, example = "A") String slotCode,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Maximum physical capacity, not inventory quantity.", minimum = "1", maximum = "2147483647") Integer capacity,
        @Schema(description = "Issue #110: low-stock threshold set for this slot; null = inherited.", types = {"integer", "null"}, format = "int32") Integer lowStockThreshold,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Issue #110: the slot is low at this many sellable bowls or fewer: the slot's threshold, else the machine's, else the system default.") int effectiveLowStockThreshold,
        @Schema(description = "Issue #110: refill target set for this slot; null = capacity.", types = {"integer", "null"}, format = "int32") Integer refillTarget,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Issue #110: bowls the column should hold after a refill.") int effectiveRefillTarget,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Administrative slot status; independent of machine status.") SlotStatus status,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Issue #64: the refill (upper) gate is open; the slot does not sell and cannot be set ACTIVE until CLOSE_REFILL completes.") boolean refillGateOpen,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Issue #91: both gates of the column are open (EMPTY_COLUMN completed); the "
                + "slot does not sell, the machine runs no other command and no slot or machine can be activated until CLOSE_COLUMN completes.") boolean columnOpen,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Creation instant, UTC.") Instant createdAt,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Modification instant, UTC.") Instant updatedAt) {}
