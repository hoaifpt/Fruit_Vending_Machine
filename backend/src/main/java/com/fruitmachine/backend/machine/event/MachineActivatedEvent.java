package com.fruitmachine.backend.machine.event;

import java.util.UUID;

/** Issue #109: the system moved a machine from MAINTENANCE back to ACTIVE; published inside that transaction, consume it after commit. */
public record MachineActivatedEvent(UUID machineId, String machineCode, String reason) {
}
