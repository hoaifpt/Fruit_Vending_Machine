package com.fruitmachine.backend.workorder.event;

import java.util.UUID;

/**
 * Published inside a work order transaction; WorkOrderNotifier turns it into portal notifications after the commit.
 * {@code previousAssigneeId}: who lost the work order (UNASSIGNED only, issue #106).
 */
public record WorkOrderNotice(UUID workOrderId, Kind kind, UUID actorId, UUID previousAssigneeId) {
    public enum Kind { ASSIGNED, SYSTEM_CREATED, COMPLETED, CANCELLED, OVERDUE, SUBMITTED, APPROVED, REJECTED, REVIEW_REMINDER,
        /** Issue #93: a task was added to an IN_PROGRESS work order. */
        TASK_ADDED,
        /** Issue #106: the previous assignee lost the work order (unassigned or reassigned). */
        UNASSIGNED,
        /** Issue #106: an assigned work order was edited. */
        UPDATED,
        /** Issue #106: due within app.work-order.due-soon-before. */
        DUE_SOON }

    public WorkOrderNotice(UUID workOrderId, Kind kind, UUID actorId) {
        this(workOrderId, kind, actorId, null);
    }
}
