package com.fruitmachine.backend.notification.enums;

/** Issue #106: what a notification is about. Stored as a code (VARCHAR, no CHECK), so a new type needs no migration. */
public enum NotificationType {
    /** A new alert: ALERT_NOTIFY holders; a CRITICAL one also the people working on that machine. */
    ALERT,
    CUSTOMER_REPORT,
    /** Issue #114: several spoiled-fruit reports about one batch; blocking it stays the Admin's decision. */
    BATCH_SPOILAGE_SUSPECTED,
    REFUND_CANDIDATE,
    LATE_SUCCESS_AFTER_REFUND,
    WORK_ORDER_ASSIGNED,
    WORK_ORDER_UNASSIGNED,
    WORK_ORDER_UPDATED,
    WORK_ORDER_CANCELLED,
    WORK_ORDER_DUE_SOON,
    WORK_ORDER_OVERDUE,
    WORK_ORDER_SYSTEM_CREATED,
    WORK_ORDER_TASK_ADDED,
    WORK_ORDER_ACCEPTED,
    WORK_ORDER_DECLINED,
    /** Issue #109: checked out. */
    WORK_ORDER_DONE,
    /** Rows from before #109, when a review followed the work; no longer sent. */
    WORK_ORDER_SUBMITTED,
    WORK_ORDER_REVIEW_REMINDER,
    WORK_ORDER_APPROVED,
    WORK_ORDER_REJECTED,
    COLUMN_OPEN_TOO_LONG,
    COMMAND_ATTENTION,
    PLAN_SKIPPED,
    /** Rows from before #106 about neither an alert nor a work order. */
    SYSTEM
}
