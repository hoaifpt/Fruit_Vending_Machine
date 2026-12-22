package com.fruitmachine.backend.alert.event;

import java.util.UUID;

/**
 * A new alert was inserted (not a de-duplicated repeat). Published inside that transaction; notifications are created after commit.
 * {@code stopsMachine}: the problem puts the machine in MAINTENANCE (unsafe dispense failure, multiple bowls, maintenance faults,
 * temperature breach), so the system opens a work order for it after commit.
 */
public record AlertRaisedEvent(UUID alertId, boolean stopsMachine) {
}
