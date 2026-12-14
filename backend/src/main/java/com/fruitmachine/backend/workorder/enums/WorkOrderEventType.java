package com.fruitmachine.backend.workorder.enums;

/**
 * One history row of a work order. Only on work orders from before issue #109: STARTED, COMPLETED (before #82), SUBMITTED, APPROVED,
 * REJECTED, REVIEW_REMINDER.
 */
public enum WorkOrderEventType {
    CREATED, ASSIGNED, UNASSIGNED, STARTED, COMPLETED, CANCELLED, UPDATED, NOTE, OVERDUE,
    ATTACHMENT_ADDED, ATTACHMENT_REMOVED, CHECKLIST_CHECKED, CHECKLIST_UNCHECKED, SUBMITTED, APPROVED, REJECTED, REVIEW_REMINDER,
    /** Issue #93. */
    TASK_ADDED, TASK_REMOVED, TASK_DONE, TASK_SKIPPED, TASK_REOPENED,
    /** Issue #109. AUTO_APPROVED: was waiting for a review when the review step was removed. */
    ACCEPTED, DECLINED, CHECKED_IN, CHECKED_OUT, AUTO_APPROVED,
    /** Issue #125. */
    TASK_INSPECTED, TASK_RESULT
}
