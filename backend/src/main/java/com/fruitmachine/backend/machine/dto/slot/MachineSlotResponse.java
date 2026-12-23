package com.fruitmachine.backend.machine.dto.slot;

import com.fruitmachine.backend.machine.enums.SlotStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.UUID;

@Schema(description = "Slot identity, parent UUID, capacity, stock thresholds and status only; no nested entities or current stock.")
public record MachineSlotResponse(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Slot UUID.") UUID id,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Immutable owning machine UUID.") UUID machineId,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Immutable physical column of the machine: one letter A to Z in hardware order, unique within the machine.", pattern = "[A-Z]", example = "A") String slotCode,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Maximum physical capacity, not inventory quantity.", minimum = "1", maximum = "2147483647") Integer capacity,
        @Schema(description = "Issue #110: low-stock threshold set for this slot; null = inherited.", types = {"integer", "null"}, format = "int32") Integer lowStockThreshold,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Issue #110: the slot is low at this many sellable bowls or fewer: the slot's threshold, else the machine's, else the system default.") int effectiveLowStockThreshold,
        @Schema(description = "Issue #110: refill target set for this slot; null = capacity.", types = {"integer", "null"}, format = "int32") Integer refillTarget,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Issue #110: bowls the column should hold after a refill.") int effectiveRefillTarget,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Administrative slot status; independent of machine status.") SlotStatus status,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Issue #195: the machine can run the column (its position is within supportedColumns of the machine). "
                + "false: it cannot be activated.") boolean supported,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Issue #118: the lower gate is open. While any gate of the machine is open it sells nothing, "
                + "and no slot or machine can be activated.") boolean lowerOpen,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Issue #118: the upper gate is open.") boolean upperOpen,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Issue #118: false when the column holds bowls but none lies in the selling position; the slot "
                + "does not sell until FEED_ONE.") boolean headReady,
        @Schema(nullable = true, description = "Issue #124: when the first gate that is open now was opened; null while all are closed.") java.time.Instant gateOpenedAt,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Creation instant, UTC.") Instant createdAt,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Modification instant, UTC.") Instant updatedAt,
        @io.swagger.v3.oas.annotations.media.Schema(requiredMode = io.swagger.v3.oas.annotations.media.Schema.RequiredMode.REQUIRED, description = "Issue #166: "
                + "the edit version (system updates do not change it); send it back with an edit (stale -> 409 STALE_VERSION).") long version) {}
