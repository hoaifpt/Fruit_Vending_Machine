package com.fruitmachine.backend.workorder.task.enums;

import com.fruitmachine.backend.maintenance.enums.MaintenanceReason;

/** Issue #93: one physical job on one slot; what it allows and the reason it records are decided in TaskScope. */
public enum WorkOrderTaskType {
    /** EXPIRED bowls (status EXPIRED, or AVAILABLE past the batch expiry): REMOVE_ITEM while the head is expired, manual removal. */
    REMOVE_EXPIRED,
    /** DISPENSE_FAILED bowls: REMOVE_ITEM while the head is DISPENSE_FAILED, manual removal. */
    REMOVE_JAMMED,
    /** Any physical bowl the Staff finds damaged (note required on each removal); done only by the Staff. */
    REMOVE_DAMAGED,
    /** Every physical bowl: EMPTY_COLUMN + CLOSE_COLUMN, manual removal of any bowl. */
    EMPTY_COLUMN,
    /** The refill gate: OPEN_REFILL / CLOSE_REFILL, no stock change. */
    GATE_SERVICE;

    /** The reason recorded on removals of this task; null for GATE_SERVICE. EMPTY_COLUMN depends on the work order type. */
    public MaintenanceReason reason(boolean restock) {
        return switch (this) {
            case REMOVE_EXPIRED -> MaintenanceReason.EXPIRED;
            case REMOVE_JAMMED -> MaintenanceReason.DISPENSE_FAILED;
            case REMOVE_DAMAGED -> MaintenanceReason.DAMAGED;
            case EMPTY_COLUMN -> restock ? MaintenanceReason.RESTOCK : MaintenanceReason.INSPECTION;
            case GATE_SERVICE -> null;
        };
    }
}
