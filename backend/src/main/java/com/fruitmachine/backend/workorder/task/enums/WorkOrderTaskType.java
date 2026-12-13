package com.fruitmachine.backend.workorder.task.enums;

import com.fruitmachine.backend.maintenance.enums.MaintenanceOperation;
import java.util.EnumSet;
import java.util.Set;

/** Issue #118: one physical job on one slot and the column controls it allows. The old types only exist on finished tasks. */
public enum WorkOrderTaskType {
    /** Load bowls through the upper gate. */
    REFILL(MaintenanceOperation.OPEN_UPPER, MaintenanceOperation.CLOSE_UPPER, MaintenanceOperation.FEED_ONE),
    /** Take bowls out; the hint says which (expired, damaged, batch off sale; none: the whole column). */
    REMOVE(MaintenanceOperation.OPEN_ALL, MaintenanceOperation.CLOSE_ALL, MaintenanceOperation.OPEN_LOWER, MaintenanceOperation.CLOSE_LOWER,
            MaintenanceOperation.FEED_ONE),
    /** A jammed bowl: discarded or handed to its customer when the lower gate is closed. */
    CLEAR_JAM(MaintenanceOperation.OPEN_LOWER, MaintenanceOperation.CLOSE_LOWER, MaintenanceOperation.FEED_ONE),

    REMOVE_EXPIRED, REMOVE_JAMMED, REMOVE_DAMAGED, EMPTY_COLUMN, GATE_SERVICE;

    private final Set<MaintenanceOperation> operations;

    WorkOrderTaskType(MaintenanceOperation... operations) {
        this.operations = operations.length == 0 ? Set.of() : java.util.Collections.unmodifiableSet(EnumSet.copyOf(java.util.List.of(operations)));
    }

    /** In the order of the enum: lower, upper, all, feed. */
    public Set<MaintenanceOperation> operations() {
        return operations;
    }

    public boolean allows(MaintenanceOperation operation) {
        return operations.contains(operation);
    }

    public boolean retired() {
        return operations.isEmpty();
    }
}
