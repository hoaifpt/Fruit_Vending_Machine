package com.fruitmachine.backend.workorder.event;

import java.util.UUID;

/**
 * Published inside a work order transaction; WorkOrderNotifier turns it into portal notifications after the commit.
 * {@code previousAssigneeId}: who no longer has the work order (UNASSIGNED, DECLINED); {@code reason}: why (DECLINED).
 */
public record WorkOrderNotice(UUID workOrderId, Kind kind, UUID actorId, UUID previousAssigneeId, String reason) {
    public enum Kind { ASSIGNED, SYSTEM_CREATED, CANCELLED, OVERDUE,
        /** Issue #93: a task was added to an IN_PROGRESS work order. */
        TASK_ADDED,
        /** Issue #106: the previous assignee lost the work order (unassigned or reassigned). */
        UNASSIGNED,
        /** Issue #106: an assigned work order was edited. */
        UPDATED,
        /** Issue #106: due within app.work-order.due-soon-before. */
        DUE_SOON,
        /** Issue #109: the assignee took the work, gave it back, or checked out. */
        ACCEPTED, DECLINED, DONE }

    public WorkOrderNotice(UUID workOrderId, Kind kind, UUID actorId) {
        this(workOrderId, kind, actorId, null, null);
    }
}
