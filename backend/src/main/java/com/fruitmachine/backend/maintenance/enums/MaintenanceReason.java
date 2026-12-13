package com.fruitmachine.backend.maintenance.enums;

/** Why bowls are taken out; OTHER requires a note. */
public enum MaintenanceReason {
    EXPIRED, DAMAGED, DISPENSE_FAILED, RESTOCK, INSPECTION,
    /** Issue #118: the batch was taken off sale (issue #114). */
    BATCH_BLOCKED, OTHER
}
