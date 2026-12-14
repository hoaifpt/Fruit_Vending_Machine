package com.fruitmachine.backend.workorder.task.enums;

/**
 * Issue #125: one job on one column, stored and sent under its job name. Every active type allows the six gate controls and FEED_ONE on
 * its column; the bowls taken out are counted once, through the task result (REMOVE_EXPIRED, REMOVE_DAMAGED, EMPTY_COLUMN). REMOVE and
 * CLEAR_JAM (issue #118) only exist on finished tasks.
 */
public enum WorkOrderTaskType {
    REFILL, REMOVE_EXPIRED, REMOVE_DAMAGED, EMPTY_COLUMN, REMOVE_JAMMED, GATE_SERVICE,
    REMOVE, CLEAR_JAM;

    public boolean retired() {
        return this == REMOVE || this == CLEAR_JAM;
    }

    /** Finished through POST .../result with the count of bowls taken out. */
    public boolean needsResult() {
        return this == REMOVE_EXPIRED || this == REMOVE_DAMAGED || this == EMPTY_COLUMN;
    }
}
