package com.fruitmachine.backend.maintenance.service;

/**
 * What a machine reported about a maintenance command (events channel). {@code reason} is the contract §6.1 reason (optional);
 * {@code state} is the controller state older firmware sends instead (e.g. HOLD_LOWER, FAULT); {@code bowlCount} is the optional
 * {@code details.bowlCount} of MAINTENANCE_CLOSE_COLUMN_COMPLETED (issue #91).
 */
public record MaintenanceReport(String eventType, String commandCode, String reason, String state, Integer bowlCount) {
    public MaintenanceReport(String eventType, String commandCode, String reason, String state) {
        this(eventType, commandCode, reason, state, null);
    }
}
