package com.fruitmachine.backend.common.error;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * Issue #147: every code an error response or a field error can carry. Codes are a contract: renaming or removing one is a breaking change.
 * The description of each is English for developers; the frontend shows its own sentence for the code and its params.
 */
@Schema(name = "ErrorCode", enumAsRef = true, description = "Issue #147: stable machine code of an error or a field error. See ErrorCode descriptions in x-enum-descriptions.")
public enum ErrorCode {
    // ---- Defaults per status ----
    BAD_REQUEST("400 with no more specific code."),
    UNAUTHORIZED("401: authentication required or the access token is invalid or expired."),
    FORBIDDEN("403: the caller lacks the permission."),
    NOT_FOUND("404: the resource does not exist or is not visible to the caller."),
    METHOD_NOT_ALLOWED("405: the HTTP method is not supported on this path."),
    NOT_ACCEPTABLE("406: no acceptable response type."),
    CONFLICT("409 with no more specific code, also a database foreign-key or check rule."),
    GONE("410: the link was valid once and has expired."),
    PAYLOAD_TOO_LARGE("413: the request body is too large."),
    UNSUPPORTED_MEDIA_TYPE("415: the request content type is not supported."),
    TOO_MANY_REQUESTS("429: too many requests; see Retry-After (params.retryAfterSeconds)."),
    INTERNAL_ERROR("500: unexpected error; details stay in the server log."),
    PAYMENT_PROVIDER_ERROR("502: the payment provider is unavailable or rejected the request."),
    STORAGE_UNAVAILABLE("503 with no more specific code."),

    // ---- Request validation (top-level and field codes) ----
    VALIDATION_FAILED("Top-level code of a 400 whose fieldErrors list the wrong fields."),
    MALFORMED_BODY("The request body is missing or is not readable JSON."),
    UNKNOWN_FIELD("The body has a property the operation does not accept (params.field)."),
    REQUIRED("Field: a value is required."),
    TOO_LONG("Field: longer than params.max (characters or items)."),
    TOO_SHORT("Field: shorter than params.min (characters or items)."),
    MIN("Field: smaller than params.min."),
    MAX("Field: larger than params.max."),
    POSITIVE("Field: must be positive (or zero where allowed)."),
    EMAIL("Field: not a valid email address."),
    PATTERN("Field: does not match the expected format."),
    DECIMAL_PLACES("Field: too many digits (params.integer, params.fraction)."),
    INVALID_VALUE("Field: not a valid value (params.allowed for enums)."),
    INVALID_ID("Field: not a valid UUID."),
    DUPLICATE("Field: the value is already in use (e.g. sku, batchCode, email)."),
    PASSWORD_POLICY("Field: the password breaks the policy (params.minLength, params.maxBytes)."),

    // ---- Authentication and accounts ----
    INVALID_CREDENTIALS("Login failed: wrong email or password, or the account is unavailable."),
    INVALID_REFRESH_TOKEN("The refresh token is unknown, used or revoked."),
    SESSION_REPLACED("401: the same ADMIN account signed in elsewhere and this session was ended. Do not refresh; go to the login page."),
    REFRESH_TOKEN_EXPIRED("The session ended; sign in again."),
    INVALID_RESET_TOKEN("The password reset link is invalid, used or expired."),
    TOO_MANY_ATTEMPTS("Too many wrong current passwords; see Retry-After."),
    SELF_STATUS_CHANGE("An administrator cannot disable or lock their own account."),
    LAST_ADMIN("The last active administrator cannot be disabled or locked."),
    SELF_PASSWORD_RESET("An administrator resets other users' passwords; use change password for the own account."),
    USER_INACTIVE("The account is INACTIVE."),
    MAIL_NOT_CONFIGURED("Email is not configured on the server; use a temporary password."),
    PASSWORD_CHANGE_REQUIRED("The password was reset by an administrator: change it first (only change-password, me, logout and refresh work)."),
    CURRENT_PASSWORD_WRONG("Field currentPassword: the current password is wrong."),
    PASSWORD_MISMATCH("Field confirmNewPassword: the two new passwords differ."),
    PASSWORD_UNCHANGED("Field newPassword: the new password equals the current one."),

    // ---- Products and batches ----
    PRODUCT_NOT_FOUND("The product does not exist."),
    PRODUCT_INACTIVE("The product is not ACTIVE."),
    EXPIRY_BEFORE_MANUFACTURE("The batch expires before (or when) it was prepared."),
    BATCH_EXPIRED("The batch is expired (params.expiresAt) or expires within the reservation hold."),
    BATCH_ALREADY_BLOCKED("The batch is already off sale."),
    BATCH_NOT_BLOCKED("The batch is on sale; there is nothing to unblock."),
    BATCH_SALE_BLOCKED("The batch is off sale."),
    BATCH_PRODUCT_MISMATCH("The batch is of another product than the line."),
    BATCH_NOT_LINE_BATCH("The line is loaded from its chosen batch only."),
    BATCH_REQUIRED("No batch of the product can be loaded; choose one."),
    BATCH_QUANTITY_EXCEEDED("More bowls than the batch has left (params.remaining)."),
    EXPIRY_INVERSION("The batch expires earlier than bowls already in the column; acknowledge to load it."),

    // ---- Machines, slots and kiosks ----
    MACHINE_INACTIVE("The machine is INACTIVE."),
    MACHINE_OFFLINE("The machine is not online (params.machineCode for a refused order)."),
    MACHINE_NOT_ACCEPTING_ORDERS("The machine takes no order: it is in MAINTENANCE or INACTIVE (params.reason)."),
    MACHINE_NOT_IN_MAINTENANCE("The operation needs the machine in MAINTENANCE."),
    MACHINE_HAS_ACTIVE_ORDERS("A customer order is still open on the machine."),
    MACHINE_COMMAND_IN_PROGRESS("Another maintenance command of the machine is not finished."),
    FIRMWARE_UNSUPPORTED("The machine firmware is too old for the operation."),
    THRESHOLD_ORDER("The minimum must be below the maximum (params.min, params.max)."),
    CREDENTIAL_PREFIX_RETRY("No free kiosk credential prefix was found; try again."),
    SLOT_INACTIVE("The slot is INACTIVE."),
    SLOT_EMPTY("The column holds no bowl."),
    HEAD_NOT_READY("A column has bowls but none in the selling position (params.slotCodes): open then close its upper gate (or Close all)."),
    SLOT_HAS_RESERVED_ITEM("A bowl of the column is reserved for an order."),
    SLOT_HOLDS_ANOTHER_PRODUCT("The column still holds bowls of another product (params.slotCode, params.products)."),
    SLOT_PLANNED_FOR_ANOTHER_PRODUCT("The work order already plans another product for the column (params.slotCode, params.product)."),
    SLOT_CAPACITY_EXCEEDED("More bowls than the slot holds (params.capacity, params.physical, params.requested)."),
    SLOT_CODE_OUT_OF_ORDER("Columns are added in order without gaps: the next one is params.expected."),
    SLOT_LIMIT_REACHED("The machine has the maximum number of columns (params.max)."),
    COLUMN_NOT_SUPPORTED("The machine cannot run the column, so it cannot be activated (params.slotCode; params.supported: how many columns it runs)."),
    CAPACITY_BELOW_STOCK("The new capacity is below the bowls in the column (params.slotCode, params.capacity, params.physical)."),
    INVALID_PAIRING_CODE("The kiosk pairing code is wrong or expired."),
    PAIRING_CODE_CLOSED("The pairing code was used or revoked."),
    KIOSK_ORDER_IN_PROGRESS("The machine already has an order waiting for payment (params.orderId, params.status)."),

    MQTT_ACCOUNT_EXISTS("The machine already has an account on the MQTT broker; reset its password instead (params.machineCode)."),
    MQTT_ACCOUNT_NOT_FOUND("The machine has no account on the MQTT broker."),
    MACHINE_CODE_NOT_USABLE("The machine code cannot be a broker account: only letters, digits, - and _ (params.machineCode)."),
    MQTT_ACCOUNTS_UNAVAILABLE("Broker accounts cannot be managed right now: the broker does not answer or the feature is off. Retry later."),

    // ---- Images and media ----
    IMAGE_TOO_LARGE("The image file is too large (params.maxBytes)."),
    IMAGE_TOO_MANY_PIXELS("The image has too many pixels (params.maxPixels)."),
    IMAGE_TYPE_UNSUPPORTED("The file is not a supported image (params.allowed)."),
    MEDIA_STORAGE_UNAVAILABLE("Media storage is unavailable; the request was rolled back. Retry later."),

    // ---- Restock ----
    EXCEEDS_FREE_SPACE("Planned bowls do not fit next to the bowls that stay (params.free, params.capacity, params.staying)."),
    LINE_EXCEEDS_FREE_SPACE("A restock line needs the space the emptying frees (params.slotCode, params.free)."),
    DUPLICATE_LINE("The work order already plans that product for that slot."),
    LINE_ALREADY_LOADED("Bowls were loaded against the line."),
    NOTHING_TO_RESTOCK("No slot of the machine needs restocking."),
    RESTOCK_WITHOUT_LINES("Plan at least one restock line before starting."),
    RESTOCK_VARIANCE_REASON_REQUIRED("A line loaded differently from the plan needs a reason."),
    REMOVAL_RESULT_REQUIRED("Record the bowls taken out of the column before loading (params.taskId)."),
    CONCURRENT_UPDATE("Someone else changed the data meanwhile; reload and try again."),

    // ---- Work orders and tasks ----
    ASSIGNEE_INVALID("The assignee must be an ACTIVE user holding WORK_ORDER_EXECUTE (field assigneeId)."),
    ASSIGNEE_CANNOT_OPERATE("The assignee cannot operate the columns the work order needs."),
    NOT_ASSIGNEE("Only the assignee can do this."),
    INVALID_WORK_ORDER_TRANSITION("The work order status does not allow the action."),
    WORK_ORDER_IN_PROGRESS("A work order of the machine is IN_PROGRESS."),
    WORK_ORDER_NOT_IN_PROGRESS("The work order is not IN_PROGRESS."),
    WORK_ORDER_NOT_FINISHED("The work log is available once the work order is DONE or CANCELLED."),
    WORK_ORDER_OTHER_MACHINE("The work order belongs to another machine."),
    WORK_ORDER_REQUIRED("Column operations are done under an IN_PROGRESS work order of the machine."),
    STOP_MACHINE_REQUIRED("The work order has column tasks; the machine must stop sales."),
    TASKS_INCOMPLETE("Finish or skip every task first."),
    TASK_CONDITION_NOT_MET("The task cannot be finished yet (e.g. gates open)."),
    TASK_DUPLICATE("The work order already has a task of that type on that slot."),
    TASK_TYPE_NOT_ALLOWED("Issue #168: the work order type does not take this column task type (params.workOrderType, taskType, allowed)."),
    TASK_IN_USE("Bowls were removed or commands sent for the task; skip it instead."),
    TASK_NOT_OPEN("The task is not OPEN."),
    TASK_NOT_REOPENABLE("Only a SKIPPED task or one marked DONE by hand can be reopened."),
    TASK_TYPE_RETIRED("Tasks of this type cannot be reopened."),
    RESULT_REQUIRED("Record the task result (bowls taken out) first."),
    RESULT_NOT_NEEDED("The task type takes no result."),
    INSPECTION_REQUIRED("Deprecated since issue #158 (no longer returned): damaged bowls are counted after opening."),
    INSPECTION_NOT_NEEDED("Only a REMOVE_DAMAGED task of damaged bowls is inspected."),
    USE_TASK_RESULT("The column's task is finished through its result; close the gate without counts."),
    EVIDENCE_INCOMPLETE("Required photos or checklist items are missing (fieldErrors name them)."),
    CHECKLIST_INCOMPLETE("Issue #170: required checklist items are not checked (params.items: their labels)."),
    CHECKLIST_PHOTO_REQUIRED("Issue #170: checklist items that ask for a photo have none (params.items: their labels)."),
    EVIDENCE_LIMIT_REACHED("The work order holds the maximum number of attachments."),
    CHECK_PHOTO_KEPT("Check-in and check-out photos stay with the work order."),
    CHECK_IN_PHOTO_REQUIRED("Field photo: the check-in needs a photo taken at the machine."),
    CHECK_OUT_PHOTO_REQUIRED("Field photos: the check-out needs at least one photo taken at the machine."),
    HAND_OVER_NOT_ALLOWED("The work order cannot be handed over now."),
    ORDER_SCOPE_RESTRICTED("Staff lists only the orders of their work."),
    DEFAULT_ASSIGNEE_REQUIRED("Choose the Staff member who receives the plan's work orders."),
    DEFAULT_ASSIGNEE_NOT_VALID("The plan's default assignee lacks the needed permission."),
    MAINTENANCE_PLAN_INACTIVE("The maintenance plan is inactive."),
    PLAN_HAS_OPEN_WORK_ORDER("The plan's previous work order is not finished."),
    OCCURRENCE_ALREADY_GENERATED("The occurrence already has a work order that is not CANCELLED."),
    STALE_VERSION("The data was changed meanwhile; reload and try again."),

    // ---- Maintenance commands and gates ----
    OPERATION_NOT_IN_TASKS("The column has no open task or restock line in the work order for the operation."),
    OPERATION_RETIRED("The operation was replaced by newer ones."),
    GATES_OPEN("Close the open gates first (params.GATES_OPEN lists them): activating a machine or a column. Issue #168: no longer returned by maintenance commands (several lower gates may be open)."),
    GATE_ALREADY_OPEN("The operation needs the gates it moves closed."),
    COLUMN_OPEN("Close the gates of the column first."),
    /** Issue #168: never returned (all six controls are allowed on every task column); kept so the contract does not break. */
    @Deprecated
    JAM_LOWER_GATE_ONLY("Deprecated (issue #168): never returned; all six controls are allowed on every task column."),
    REMOVED_COUNT_EXCEEDS_STOCK("More bowls than the column holds."),
    EFFECT_NOT_POSSIBLE("The command's effect can no longer be applied."),
    NOT_RECONCILABLE("Only a NEEDS_RECONCILIATION command can be reconciled."),
    IDEMPOTENCY_KEY_REUSED("The Idempotency-Key was already used for a different request."),
    DISPENSE_IN_PROGRESS("The order is being dispensed."),
    REFUND_REQUIRED("The order failed to dispense and is paid; refund it first."),

    // ---- Alerts ----
    ALERT_ALREADY_HANDLED("The alert is handled by another work order."),
    ALERT_RESOLVED("The alert is already resolved."),

    // ---- Payments and refunds ----
    PAYMENT_ALREADY_REFUNDED("The payment was already refunded."),
    PAYMENT_NOT_REFUNDABLE("The payment cannot be refunded."),
    REFUND_REASON_MISMATCH("The refund reason does not match the case."),
    REFUND_TRANSFER_REF_USED("The bank transfer reference was already used."),

    // ---- Customer reports ----
    REPORT_ALREADY_CLOSED("The report is already closed."),
    REPORT_ALREADY_EXISTS("The order already has a report: one report per order (params.reportCode)."),
    REPORT_HAS_NO_BATCH("The report has no batch."),
    REPORT_HAS_NO_ORDER("The report has no order."),
    REPORT_IS_FOLLOW_UP("The report is a follow-up of another report."),
    REPORT_LINK_NOT_CONFIGURED("The public report link is not configured."),
    REPORT_NOT_NEW("The report is no longer NEW."),
    REPORT_TYPE_NOT_ALLOWED("The report type is not allowed for this form.");

    private final String description;

    ErrorCode(String description) {
        this.description = description;
    }

    public String description() {
        return description;
    }
}
