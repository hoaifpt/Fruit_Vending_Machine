package com.fruitmachine.backend.maintenance.event;

import java.time.Instant;
import java.util.UUID;

/** Issue #174: the machine completed a step of a command; the next step is sent at {@code dueAt} (now, or after FEED_ONE's feed-hold). */
public record MaintenanceStepReadyEvent(UUID commandId, Instant dueAt) {
}
