package com.fruitmachine.backend.workorder.enums;

import java.util.EnumSet;
import java.util.Set;

/**
 * OPEN -> ASSIGNED -> IN_PROGRESS -> PENDING_REVIEW (issue #82, submitted with evidence) -> DONE (approved); a rejection goes back to
 * IN_PROGRESS. CANCELLED from any unfinished state. DONE and CANCELLED are final.
 */
public enum WorkOrderStatus {
    OPEN, ASSIGNED, IN_PROGRESS, PENDING_REVIEW, DONE, CANCELLED;

    public static final Set<WorkOrderStatus> UNFINISHED = EnumSet.of(OPEN, ASSIGNED, IN_PROGRESS, PENDING_REVIEW);

    /** Issue #82: the statuses whose due time is the executor's (a work order waiting for review is not overdue for Staff). */
    public static final Set<WorkOrderStatus> DUE_TRACKED = EnumSet.of(OPEN, ASSIGNED, IN_PROGRESS);

    public boolean finished() {
        return this == DONE || this == CANCELLED;
    }
}
