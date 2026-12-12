package com.fruitmachine.backend.workorder.enums;

import java.util.EnumSet;
import java.util.Set;

/**
 * Issue #109: OPEN -> ASSIGNED -> ACCEPTED -> IN_PROGRESS (check-in) -> DONE (check-out). CANCELLED from any unfinished state. DONE and
 * CANCELLED are final. PENDING_REVIEW only labels rows submitted before #109 until PendingReviewFinisher finishes them at startup.
 */
public enum WorkOrderStatus {
    OPEN, ASSIGNED, ACCEPTED, IN_PROGRESS, PENDING_REVIEW, DONE, CANCELLED;

    public static final Set<WorkOrderStatus> UNFINISHED = EnumSet.of(OPEN, ASSIGNED, ACCEPTED, IN_PROGRESS, PENDING_REVIEW);

    /** The statuses whose due time is still the executor's. */
    public static final Set<WorkOrderStatus> DUE_TRACKED = EnumSet.of(OPEN, ASSIGNED, ACCEPTED, IN_PROGRESS);

    public boolean finished() {
        return this == DONE || this == CANCELLED;
    }
}
