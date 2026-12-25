package com.fruitmachine.backend.audit.service;

import java.util.List;

/** Issue #137: every audit_logs action and entity type the backend writes (documented in api.yaml as AuditAction / AuditEntityType). */
public final class AuditActions {
    private AuditActions() { }

    // ---- products and batches ----
    public static final String PRODUCT_CREATED = "PRODUCT_CREATED";
    public static final String PRODUCT_UPDATED = "PRODUCT_UPDATED";
    public static final String PRODUCT_STATUS_CHANGED = "PRODUCT_STATUS_CHANGED";
    public static final String PRODUCT_IMAGE_UPDATED = "PRODUCT_IMAGE_UPDATED";
    public static final String PRODUCT_IMAGE_REMOVED = "PRODUCT_IMAGE_REMOVED";
    public static final String BATCH_CREATED = "BATCH_CREATED";
    public static final String BATCH_SALE_BLOCKED = "BATCH_SALE_BLOCKED";
    public static final String BATCH_SALE_UNBLOCKED = "BATCH_SALE_UNBLOCKED";
    // ---- machines ----
    /** An administrator registered, configured or switched a machine or one of its columns (entity = the machine; new_value.slotCode names the column). */
    public static final String MACHINE_CREATED = "MACHINE_CREATED";
    public static final String MACHINE_UPDATED = "MACHINE_UPDATED";
    public static final String MACHINE_STATUS_CHANGED = "MACHINE_STATUS_CHANGED";
    public static final String MACHINE_SLOT_CREATED = "MACHINE_SLOT_CREATED";
    public static final String MACHINE_SLOT_UPDATED = "MACHINE_SLOT_UPDATED";
    public static final String MACHINE_SLOT_STATUS_CHANGED = "MACHINE_SLOT_STATUS_CHANGED";
    public static final String MACHINE_MAINTENANCE_AUTO = "MACHINE_MAINTENANCE_AUTO";
    public static final String MACHINE_ACTIVATED_AUTO = "MACHINE_ACTIVATED_AUTO";
    /** Issue #195: the machine reported fewer columns, so the ones beyond were set INACTIVE (no actor; new_value.slotCodes). */
    public static final String MACHINE_COLUMNS_DEACTIVATED_AUTO = "MACHINE_COLUMNS_DEACTIVATED_AUTO";
    public static final String MACHINE_IMAGE_UPDATED = "MACHINE_IMAGE_UPDATED";
    public static final String MACHINE_IMAGE_REMOVED = "MACHINE_IMAGE_REMOVED";
    public static final String MACHINE_REPORT_TOKEN_ROTATED = "MACHINE_REPORT_TOKEN_ROTATED";
    public static final String KIOSK_PAIRING_CODE_CREATED = "KIOSK_PAIRING_CODE_CREATED";
    public static final String KIOSK_PAIRING_CODE_CANCELLED = "KIOSK_PAIRING_CODE_CANCELLED";
    public static final String KIOSK_PAIRED = "KIOSK_PAIRED";
    public static final String MACHINE_MQTT_ACCOUNT_CREATED = "MACHINE_MQTT_ACCOUNT_CREATED";
    public static final String MACHINE_MQTT_PASSWORD_RESET = "MACHINE_MQTT_PASSWORD_RESET";
    public static final String MACHINE_MQTT_ACCOUNT_DELETED = "MACHINE_MQTT_ACCOUNT_DELETED";
    public static final String INVENTORY_SETTINGS_UPDATED = "INVENTORY_SETTINGS_UPDATED";
    public static final String PRICING_NEAR_EXPIRY_UPDATED = "PRICING_NEAR_EXPIRY_UPDATED";
    // ---- machine work ----
    public static final String MAINTENANCE_COMMAND_RECONCILED = "MAINTENANCE_COMMAND_RECONCILED";
    public static final String MAINTENANCE_PLAN_CREATED = "MAINTENANCE_PLAN_CREATED";
    public static final String MAINTENANCE_PLAN_UPDATED = "MAINTENANCE_PLAN_UPDATED";
    public static final String MAINTENANCE_PLAN_ACTIVATED = "MAINTENANCE_PLAN_ACTIVATED";
    public static final String MAINTENANCE_PLAN_DEACTIVATED = "MAINTENANCE_PLAN_DEACTIVATED";
    public static final String MAINTENANCE_PLAN_CHECKLIST_UPDATED = "MAINTENANCE_PLAN_CHECKLIST_UPDATED";
    public static final String MAINTENANCE_PLAN_TASKS_UPDATED = "MAINTENANCE_PLAN_TASKS_UPDATED";
    public static final String WORK_ORDER_CREATED = "WORK_ORDER_CREATED";
    public static final String WORK_ORDER_UPDATED = "WORK_ORDER_UPDATED";
    public static final String WORK_ORDER_ASSIGNED = "WORK_ORDER_ASSIGNED";
    public static final String WORK_ORDER_UNASSIGNED = "WORK_ORDER_UNASSIGNED";
    public static final String WORK_ORDER_ACCEPTED = "WORK_ORDER_ACCEPTED";
    public static final String WORK_ORDER_DECLINED = "WORK_ORDER_DECLINED";
    public static final String WORK_ORDER_CHECKED_IN = "WORK_ORDER_CHECKED_IN";
    public static final String WORK_ORDER_CHECKED_OUT = "WORK_ORDER_CHECKED_OUT";
    public static final String WORK_ORDER_CANCELLED = "WORK_ORDER_CANCELLED";
    public static final String WORK_ORDER_ALERT_LINKED = "WORK_ORDER_ALERT_LINKED";
    public static final String WORK_ORDER_ALERT_UNLINKED = "WORK_ORDER_ALERT_UNLINKED";
    public static final String WORK_ORDER_TASK_ADDED = "WORK_ORDER_TASK_ADDED";
    public static final String WORK_ORDER_TASK_UPDATED = "WORK_ORDER_TASK_UPDATED";
    public static final String WORK_ORDER_TASK_DELETED = "WORK_ORDER_TASK_DELETED";
    public static final String WORK_ORDER_TASK_DONE = "WORK_ORDER_TASK_DONE";
    public static final String WORK_ORDER_TASK_SKIPPED = "WORK_ORDER_TASK_SKIPPED";
    public static final String WORK_ORDER_TASK_REOPENED = "WORK_ORDER_TASK_REOPENED";
    public static final String WORK_ORDER_TASK_INSPECTED = "WORK_ORDER_TASK_INSPECTED";
    public static final String WORK_ORDER_TASK_RESULT = "WORK_ORDER_TASK_RESULT";
    public static final String RESTOCK_LINE_ADDED = "RESTOCK_LINE_ADDED";
    public static final String RESTOCK_LINE_UPDATED = "RESTOCK_LINE_UPDATED";
    public static final String RESTOCK_LINE_DELETED = "RESTOCK_LINE_DELETED";
    // ---- alerts ----
    public static final String ALERT_ACKNOWLEDGED = "ALERT_ACKNOWLEDGED";
    public static final String ALERT_RESOLVED = "ALERT_RESOLVED";
    // ---- sales, payments, reports ----
    public static final String DISPENSE_LATE_RESULT_CONFLICT = "DISPENSE_LATE_RESULT_CONFLICT";
    public static final String DISPENSE_SUCCESS_AFTER_REFUND = "DISPENSE_SUCCESS_AFTER_REFUND";
    public static final String PAYMENT_REFUNDED = "PAYMENT_REFUNDED";
    public static final String PAYMENT_LATE = "PAYMENT_LATE";
    public static final String PAYMENT_DUPLICATE = "PAYMENT_DUPLICATE";
    public static final String PAYMENT_AMOUNT_MISMATCH = "PAYMENT_AMOUNT_MISMATCH";
    public static final String PAYMENT_TRANSACTION_CONFLICT = "PAYMENT_TRANSACTION_CONFLICT";
    public static final String CUSTOMER_REPORT_REVIEWED = "CUSTOMER_REPORT_REVIEWED";
    public static final String CUSTOMER_REPORT_RESOLVED = "CUSTOMER_REPORT_RESOLVED";
    public static final String CUSTOMER_REPORT_REJECTED = "CUSTOMER_REPORT_REJECTED";
    public static final String CUSTOMER_REPORT_FOLLOW_UP = "CUSTOMER_REPORT_FOLLOW_UP";
    public static final String REPORT_EXPORTED = "REPORT_EXPORTED";
    /** Issue #141: a user changed their own password (no password data in the row). */
    public static final String PASSWORD_CHANGED = "PASSWORD_CHANGED";
    /** Issue #143: a user set a new password through a reset link (actor = that user; no token, no password). */
    public static final String PASSWORD_RESET = "PASSWORD_RESET";
    /** Issue #155: a successful login (actor = the user; user agent in new_value). */
    public static final String LOGIN = "LOGIN";
    /** Issue #155: a failed login on an existing account (no actor; new_value.reason WRONG_PASSWORD, DISABLED or LOCKED). */
    public static final String LOGIN_FAILED = "LOGIN_FAILED";
    /** Issue #155: the user ended a session (new_value.familyId). */
    public static final String LOGOUT = "LOGOUT";
    /** Issue #155: a session ended by the backend (new_value.familyId, reason REUSE_DETECTED, ACCOUNT_UNAVAILABLE, PASSWORD_CHANGED, PASSWORD_RESET). */
    public static final String SESSION_REVOKED = "SESSION_REVOKED";
    /** An administrator created, edited or switched an account (no email, phone, or password in the row; new_value.phoneChanged). */
    public static final String USER_CREATED = "USER_CREATED";
    public static final String USER_UPDATED = "USER_UPDATED";
    public static final String USER_STATUS_CHANGED = "USER_STATUS_CHANGED";
    /** Issue #160: an Administrator reset a user's password (actor = the Administrator; new_value.method EMAIL or TEMPORARY; no password, no token). */
    public static final String USER_PASSWORD_RESET = "USER_PASSWORD_RESET";
    /** Legacy: role permission edits, written until issue #104 (V34) removed the editing API; old rows keep it. */
    public static final String ROLE_PERMISSIONS_CHANGED = "ROLE_PERMISSIONS_CHANGED";

    // ---- entity types ----
    public static final String PRODUCT = "Product";
    public static final String PRODUCT_BATCH = "ProductBatch";
    public static final String MACHINE = "Machine";
    public static final String WORK_ORDER = "WorkOrder";
    public static final String WORK_ORDER_TASK = "WorkOrderTask";
    public static final String RESTOCK_LINE = "RestockLine";
    public static final String ALERT = "Alert";
    public static final String MAINTENANCE_COMMAND = "MaintenanceCommand";
    public static final String MAINTENANCE_PLAN = "MAINTENANCE_PLAN";
    public static final String DISPENSE_COMMAND = "DispenseCommand";
    public static final String PAYMENT = "Payment";
    public static final String CUSTOMER_REPORT = "CustomerReport";
    public static final String SALES_REPORT = "SalesReport";
    public static final String INVENTORY_SETTINGS = "INVENTORY_SETTINGS";
    public static final String PRICING_SETTINGS = "PRICING_SETTINGS";
    public static final String USER = "User";
    /** Legacy (see ROLE_PERMISSIONS_CHANGED). */
    public static final String ROLE = "Role";

    /** Every action, in the order of api.yaml's AuditAction. */
    public static final List<String> ALL = List.of(PRODUCT_CREATED, PRODUCT_UPDATED, PRODUCT_STATUS_CHANGED, PRODUCT_IMAGE_UPDATED, PRODUCT_IMAGE_REMOVED,
            BATCH_CREATED, BATCH_SALE_BLOCKED, BATCH_SALE_UNBLOCKED,
            MACHINE_CREATED, MACHINE_UPDATED, MACHINE_STATUS_CHANGED, MACHINE_SLOT_CREATED, MACHINE_SLOT_UPDATED, MACHINE_SLOT_STATUS_CHANGED,
            MACHINE_MAINTENANCE_AUTO, MACHINE_ACTIVATED_AUTO, MACHINE_COLUMNS_DEACTIVATED_AUTO, MACHINE_IMAGE_UPDATED,
            MACHINE_IMAGE_REMOVED, MACHINE_REPORT_TOKEN_ROTATED, KIOSK_PAIRING_CODE_CREATED, KIOSK_PAIRING_CODE_CANCELLED, KIOSK_PAIRED,
            MACHINE_MQTT_ACCOUNT_CREATED, MACHINE_MQTT_PASSWORD_RESET, MACHINE_MQTT_ACCOUNT_DELETED,
            INVENTORY_SETTINGS_UPDATED, PRICING_NEAR_EXPIRY_UPDATED, MAINTENANCE_COMMAND_RECONCILED, MAINTENANCE_PLAN_CREATED, MAINTENANCE_PLAN_UPDATED,
            MAINTENANCE_PLAN_ACTIVATED, MAINTENANCE_PLAN_DEACTIVATED, MAINTENANCE_PLAN_CHECKLIST_UPDATED, MAINTENANCE_PLAN_TASKS_UPDATED,
            WORK_ORDER_CREATED, WORK_ORDER_UPDATED, WORK_ORDER_ASSIGNED, WORK_ORDER_UNASSIGNED, WORK_ORDER_ACCEPTED, WORK_ORDER_DECLINED,
            WORK_ORDER_CHECKED_IN, WORK_ORDER_CHECKED_OUT, WORK_ORDER_CANCELLED, WORK_ORDER_ALERT_LINKED, WORK_ORDER_ALERT_UNLINKED,
            WORK_ORDER_TASK_ADDED, WORK_ORDER_TASK_UPDATED, WORK_ORDER_TASK_DELETED, WORK_ORDER_TASK_DONE, WORK_ORDER_TASK_SKIPPED,
            WORK_ORDER_TASK_REOPENED, WORK_ORDER_TASK_INSPECTED, WORK_ORDER_TASK_RESULT, RESTOCK_LINE_ADDED, RESTOCK_LINE_UPDATED, RESTOCK_LINE_DELETED,
            ALERT_ACKNOWLEDGED, ALERT_RESOLVED, DISPENSE_LATE_RESULT_CONFLICT, DISPENSE_SUCCESS_AFTER_REFUND, PAYMENT_REFUNDED, PAYMENT_LATE,
            PAYMENT_DUPLICATE, PAYMENT_AMOUNT_MISMATCH, PAYMENT_TRANSACTION_CONFLICT, CUSTOMER_REPORT_REVIEWED, CUSTOMER_REPORT_RESOLVED,
            CUSTOMER_REPORT_REJECTED, CUSTOMER_REPORT_FOLLOW_UP, REPORT_EXPORTED, PASSWORD_CHANGED, PASSWORD_RESET, LOGIN, LOGIN_FAILED, LOGOUT, SESSION_REVOKED,
            USER_CREATED, USER_UPDATED, USER_STATUS_CHANGED, USER_PASSWORD_RESET,
            ROLE_PERMISSIONS_CHANGED);

    public static final List<String> ENTITY_TYPES = List.of(PRODUCT, PRODUCT_BATCH, MACHINE, WORK_ORDER, WORK_ORDER_TASK, RESTOCK_LINE, ALERT,
            MAINTENANCE_COMMAND, MAINTENANCE_PLAN, DISPENSE_COMMAND, PAYMENT, CUSTOMER_REPORT, SALES_REPORT, INVENTORY_SETTINGS, PRICING_SETTINGS, USER, ROLE);
}
