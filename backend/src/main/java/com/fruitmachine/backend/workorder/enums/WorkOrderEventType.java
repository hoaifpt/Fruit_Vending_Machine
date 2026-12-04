package com.fruitmachine.backend.workorder.enums;

/** One history row of a work order. COMPLETED: direct completion before issue #82; since then SUBMITTED + APPROVED. */
public enum WorkOrderEventType {
    CREATED, ASSIGNED, UNASSIGNED, STARTED, COMPLETED, CANCELLED, UPDATED, NOTE, OVERDUE,
    ATTACHMENT_ADDED, ATTACHMENT_REMOVED, CHECKLIST_CHECKED, CHECKLIST_UNCHECKED, SUBMITTED, APPROVED, REJECTED, REVIEW_REMINDER
}
