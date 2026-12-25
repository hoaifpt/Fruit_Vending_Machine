// Typed endpoint functions. Types come from schema.d.ts, generated from api-contract/api.yaml (npm run gen:api).
import { api, request, requestBlob, requestFile } from './client.ts'
import type { CreateProductBatchRequestV, CreateProductRequestV } from './drafts/product-sku'
import type { CreateMaintenancePlanRequestV, MaintenancePlanV, UpdateMaintenancePlanRequestV } from './drafts/maintenance-repeat'
import type { BatchStockQueryV, BatchStockSummaryV, BatchStockV } from './drafts/batch-stock'
import type { RestockLineInputV, RestockLineV, RestockViewV, TaskInspectionBody, TaskResultBody, UpdateRestockLineBodyV, WorkOrderTaskV } from './drafts/staff-steps'
import type { components, operations } from './schema'
import type { CheckInInput, CheckOutInput, CheckOutResponse, WorkLog, WorkOrderFlow, WorkOrderFlowEvent, WorkOrderStatusRead } from './drafts/work-order-flow'
import type {
  AnyReportType, BatchV33, CheckBatchBody, CheckBatchResult, ConfirmRefundBody, CustomerReportDetailV33, KioskReportLinkV33, MachineReportForm, OrderReportForm, OrderReportSubmitted,
  RefundCandidateReportV33, RefundReasonV33, RejectReportBody,
} from './drafts/incident-refund'
import type {
  AlertWithDetails, InventorySettings, NotificationPage, NotificationQuery, NotificationWithTarget, SlotWithStock, StockMap, UpdateInventorySettingsBody, UpdateSlotWithStock,
} from './drafts/notifications-stock'
import type {
  GateCommandBody, MaintenanceCommandV33, MaintenanceOperationV33, OptionRow, OptionsQuery, OrderDeliveredManually, SlotGates,
} from './drafts/slot-control'

type S = components['schemas']
export type Product = S['ProductResponse']
export type Machine = S['MachineResponse']
/** Đợt 2 (drafts/notifications-stock.d.ts): lowStockThreshold and refillTarget of the slot. */
export type Slot = SlotWithStock & SlotGates
export type User = S['UserResponse']
export type Batch = BatchV33
// Near-expiry discount (FE 7.5, backend #61): a bowl only carries `discountEligibleToday`; prices and the discount live
// on order lines (originalUnitPrice, unitPrice, discountPercent, discountReason) and orders (discountAmount).
export type InventoryItem = S['InventoryItemResponse']
export type InventorySummary = S['InventorySummaryResponse']
export type InventoryTransaction = S['InventoryTransactionResponse']
export type KioskCredential = S['KioskCredentialResponse']
export type IssuedKioskCredential = S['IssuedKioskCredentialResponse']
export type OrderSummary = S['OrderSummaryResponse']
export type OrderLine = S['OrderItemDetailResponse']
/** Đợt 4 (ĐX-5): `deliveredManually` when staff handed the stuck bowl to the customer. */
export type OrderDetail = S['OrderDetailResponse'] & OrderDeliveredManually
export type Payment = S['PaymentResponse']
export type PaymentDetail = S['PaymentDetailResponse']
export type WebhookLogSummary = S['PaymentWebhookLogSummaryResponse']
export type WebhookLogDetail = S['PaymentWebhookLogDetailResponse']

export interface Page<T> { content: T[]; page: number; size: number; totalElements: number; totalPages: number }
type Query<K extends keyof operations> = operations[K] extends { parameters: { query?: infer Q } } ? NonNullable<Q> : never
type Q = Record<string, string | number | boolean | undefined | readonly string[]>

const id = encodeURIComponent
const list = <T>(path: string, query: Q, signal?: AbortSignal) => api.get<Page<T>>(path, query, signal)
/** Multipart body with one part `file` (backend #80/#82 uploads); the browser sets the boundary. */
const filePart = (file: File | Blob) => { const form = new FormData(); form.append('file', file); return form }
/** Uploads of up to 10 MB on a slow phone network need more than the client's default 20 s timeout. */
export const UPLOAD_TIMEOUT_MS = 120_000

export const authApi = {
  login: (body: S['LoginRequest']) => request<S['LoginResponse']>('POST', '/auth/login', { body, auth: false }),
  /** BE #141: any signed-in user; answers a new token pair (every other session is signed out). */
  changePassword: (body: S['ChangePasswordRequest']) => api.post<S['LoginResponse']>('/auth/change-password', body),
  /** BE #143, public: always 202 with the same answer, whether the email is registered or not. */
  forgotPassword: (body: S['ForgotPasswordRequest']) => request<void>('POST', '/auth/forgot-password', { body, auth: false }),
  verifyResetToken: (token: string) => request<S['ResetTokenResponse']>('POST', '/auth/reset-password/verify', { body: { token }, auth: false }),
  resetPassword: (body: S['ResetPasswordRequest']) => request<void>('POST', '/auth/reset-password', { body, auth: false }),
}

export const usersApi = {
  list: (query: Query<'listUsers'>, signal?: AbortSignal) => list<User>('/users', query, signal),
  create: (body: S['CreateUserRequest']) => api.post<User>('/users', body),
  update: (userId: string, body: S['UpdateUserRequest']) => api.put<User>(`/users/${id(userId)}`, body),
  setStatus: (userId: string, status: S['UpdateUserStatusRequest']['status']) => api.patch<User>(`/users/${id(userId)}/status`, { status }),
  /** BE #160: EMAIL sends a 24-hour reset link; TEMPORARY sets a password shown once. Every session of the user ends. */
  resetPassword: (userId: string, method: S['AdminPasswordResetRequest']['method']) => api.post<S['AdminPasswordResetResponse']>(`/users/${id(userId)}/reset-password`, { method }),
}

/** BE #166 (B8): adds the `version` last read to an edit body when the screen has it (none: the server does not check). */
export function withVersion<T extends object>(body: T, version: number | null | undefined): T & { version?: number } {
  return typeof version === 'number' ? { ...body, version } : body
}

export const productsApi = {
  list: (query: Query<'listProducts'>, signal?: AbortSignal) => list<Product>('/products', query, signal),
  create: (body: CreateProductRequestV) => api.post<Product>('/products', body),
  update: (productId: string, body: S['UpdateProductRequest']) => api.put<Product>(`/products/${id(productId)}`, body),
  /** BE #166: `version` last read (stale → 409 STALE_VERSION); left out, no check. */
  setStatus: (productId: string, status: S['UpdateProductStatusRequest']['status'], version?: number | null) => api.patch<Product>(`/products/${id(productId)}/status`, withVersion({ status }, version)),
  /** ADMIN (backend #80): multipart part `file`, JPEG/PNG ≤ 10 MB; answers the product with imageUrl/thumbnailUrl. */
  uploadImage: (productId: string, file: File | Blob) => request<Product>('PUT', `/products/${id(productId)}/image`, { body: filePart(file), timeoutMs: UPLOAD_TIMEOUT_MS }),
  /** ADMIN: removes the uploaded image (idempotent); the legacy imageUrl text shows again. */
  removeImage: (productId: string) => api.delete<Product>(`/products/${id(productId)}/image`),
}

export const machinesApi = {
  list: (query: Query<'listMachines'>, signal?: AbortSignal) => list<Machine>('/machines', query, signal),
  get: (machineId: string, signal?: AbortSignal) => api.get<Machine>(`/machines/${id(machineId)}`, undefined, signal),
  create: (body: S['CreateMachineRequest']) => api.post<Machine>('/machines', body),
  update: (machineId: string, body: S['UpdateMachineRequest']) => api.put<Machine>(`/machines/${id(machineId)}`, body),
  setStatus: (machineId: string, status: S['UpdateMachineStatusRequest']['status'], version?: number | null) => api.patch<Machine>(`/machines/${id(machineId)}/status`, withVersion({ status }, version)),
  /**
   * MACHINE_REPORT_LINK_MANAGE (ADMIN, backend #74): a new public report token; the old QR stops working at once (404).
   * Answers the new form URL; 409 REPORT_LINK_NOT_CONFIGURED when the server has no PUBLIC_REPORT_BASE_URL.
   */
  rotateReportToken: (machineId: string) => api.post<ReportLink>(`/machines/${id(machineId)}/report-token/rotate`),
  /** ADMIN (backend #80): multipart part `file`, JPEG/PNG ≤ 10 MB; answers the machine with imageUrl. */
  uploadImage: (machineId: string, file: File | Blob) => request<Machine>('PUT', `/machines/${id(machineId)}/image`, { body: filePart(file), timeoutMs: UPLOAD_TIMEOUT_MS }),
  /** ADMIN: removes the uploaded image (idempotent). */
  removeImage: (machineId: string) => api.delete<Machine>(`/machines/${id(machineId)}/image`),
}

export const slotsApi = {
  list: (machineId: string, query: Query<'listMachineSlots'>, signal?: AbortSignal) => list<Slot>(`/machines/${id(machineId)}/slots`, query, signal),
  create: (machineId: string, body: S['CreateMachineSlotRequest']) => api.post<Slot>(`/machines/${id(machineId)}/slots`, body),
  update: (machineId: string, slotId: string, body: UpdateSlotWithStock) => api.put<Slot>(`/machines/${id(machineId)}/slots/${id(slotId)}`, body),
  /** Đợt 2: every slot of the machine with its counts, head, gates, effective threshold and refill suggestion, in one call. */
  stockMap: (machineId: string, signal?: AbortSignal) => api.get<StockMap>(`/machines/${id(machineId)}/stock-map`, undefined, signal),
  setStatus: (machineId: string, slotId: string, status: S['UpdateMachineSlotStatusRequest']['status'], version?: number | null) => api.patch<Slot>(`/machines/${id(machineId)}/slots/${id(slotId)}/status`, withVersion({ status }, version)),
  summary: (machineId: string, slotId: string, signal?: AbortSignal) => api.get<InventorySummary>(`/machines/${id(machineId)}/slots/${id(slotId)}/inventory/summary`, undefined, signal),
}

export const kioskCredentialsApi = {
  list: (machineId: string, signal?: AbortSignal) => api.get<KioskCredential[]>(`/machines/${id(machineId)}/kiosk-credentials`, undefined, signal),
  issue: (machineId: string) => api.post<IssuedKioskCredential>(`/machines/${id(machineId)}/kiosk-credentials`),
  revoke: (machineId: string, credentialId: string) => api.post<KioskCredential>(`/machines/${id(machineId)}/kiosk-credentials/${id(credentialId)}/revoke`),
}

/** Broker account of a machine (BE PR 199, MACHINE_WRITE): its username is the machine code; a password is answered once, never read again. */
export type MqttAccount = S['MqttAccountResponse']
export type MqttAccountSecret = S['MqttAccountSecretResponse']
export const mqttAccountApi = {
  get: (machineId: string, signal?: AbortSignal) => api.get<MqttAccount>(`/machines/${id(machineId)}/mqtt-account`, undefined, signal),
  /** No body: the server generates the password. */
  create: (machineId: string) => api.post<MqttAccountSecret>(`/machines/${id(machineId)}/mqtt-account`),
  resetPassword: (machineId: string) => api.post<MqttAccountSecret>(`/machines/${id(machineId)}/mqtt-account/reset-password`),
  remove: (machineId: string) => api.delete<MqttAccount>(`/machines/${id(machineId)}/mqtt-account`),
}

// Kiosk pairing of backend #78 (docs/kiosk-setup.md): the admin creates a one-time code (KIOSK_PAIRING_MANAGE), the
// tablet exchanges it for the machine's key on the public endpoint (no Authorization header).
export type PairingCode = S['PairingCodeResponse']
export type PairingCodeCreated = S['PairingCodeCreatedResponse']
export type KioskPairingRequest = S['KioskPairingRequest']
export type KioskPairingResult = S['KioskPairingResponse']
export const kioskPairingApi = {
  list: (machineId: string, signal?: AbortSignal) => api.get<PairingCode[]>(`/machines/${id(machineId)}/kiosk-pairing-codes`, undefined, signal),
  create: (machineId: string) => api.post<PairingCodeCreated>(`/machines/${id(machineId)}/kiosk-pairing-codes`),
  cancel: (machineId: string, codeId: string) => api.post<PairingCode>(`/machines/${id(machineId)}/kiosk-pairing-codes/${id(codeId)}/cancel`),
  pair: (body: KioskPairingRequest, signal?: AbortSignal) => request<KioskPairingResult>('POST', '/public/kiosk-pairings', { body, auth: false, signal }),
}

export const batchesApi = {
  list: (query: Query<'listProductBatches'>, signal?: AbortSignal) => list<Batch>('/product-batches', query, signal),
  create: (body: CreateProductBatchRequestV) => api.post<Batch>('/product-batches', body),
  /** Issue #114: sell the batch again after "Kiểm tra lô" or the automatic stop; `note` (why, 1–500 characters) is required and audited. */
  unblockSale: (batchId: string, note: string, version?: number | null) => api.post<Batch>(`/product-batches/${id(batchId)}/unblock-sale`, withVersion({ note }, version)),
}

export const inventoryApi = {
  list: (query: Query<'listInventory'>, signal?: AbortSignal) => list<InventoryItem>('/inventory', query, signal),
  history: (query: Query<'listInventoryTransactions'>, signal?: AbortSignal) => list<InventoryTransaction>('/inventory/transactions', query, signal),
  load: (body: S['LoadInventoryRequest']) => api.post<S['InventoryLoadResponse']>('/inventory/load', body),
  /**
   * #89/#93: a bowl taken out by hand, by the STAFF assignee of an IN_PROGRESS work order of its machine
   * (INVENTORY_REMOVE_EXECUTE). Under tasks the reason comes from the task (optional, must match); the free reason only
   * under a work order started before tasks existed (legacyColumnScope).
   */
  remove: (itemId: string, body: RemoveInventoryBody) => api.post<InventoryItem>(`/inventory/${id(itemId)}/remove`, body),
  /** Draft (BE spec 9c): what is left in the warehouse of each batch, and where its loaded boxes are now. */
  batchStock: (query: BatchStockQueryV, signal?: AbortSignal) => list<BatchStockV>('/inventory/batch-stock', query, signal),
  batchStockSummary: (query: { productId?: string }, signal?: AbortSignal) => api.get<BatchStockSummaryV>('/inventory/batch-stock/summary', query, signal),
}
export type BatchStock = BatchStockV
export type BatchStockSummary = BatchStockSummaryV
export type BatchStockFilter = BatchStockQueryV['stock']
export type RemoveInventoryBody = S['RemoveInventoryRequest']

export const ordersApi = {
  list: (query: Query<'listOrders'>, signal?: AbortSignal) => list<OrderSummary>('/orders', query, signal),
  get: (orderId: string, signal?: AbortSignal) => api.get<OrderDetail>(`/orders/${id(orderId)}`, undefined, signal),
}

export const paymentsApi = {
  list: (query: Query<'listPayments'>, signal?: AbortSignal) => list<Payment>('/payments', query, signal),
  get: (paymentId: string, signal?: AbortSignal) => api.get<PaymentDetail>(`/payments/${id(paymentId)}`, undefined, signal),
}

// Audit log (screen A4): GET /audit-logs of api.yaml, AUDIT_LOG_READ (ADMIN), read only.
export type AuditLog = S['AuditLogResponse']
export const auditLogsApi = {
  list: (query: Query<'listAuditLogs'>, signal?: AbortSignal) => list<AuditLog>('/audit-logs', query, signal),
}

export const webhookLogsApi = {
  list: (query: Query<'listPaymentWebhookLogs'>, signal?: AbortSignal) => list<WebhookLogSummary>('/payment-webhook-logs', query, signal),
  get: (logId: string, signal?: AbortSignal) => api.get<WebhookLogDetail>(`/payment-webhook-logs/${id(logId)}`, undefined, signal),
}

// Alerts (screen O2 and the alert bell, FE 6.3): GET/POST /alerts of api-contract/api.yaml (backend #58). ALERT_READ to
// read, ALERT_MANAGE to acknowledge/resolve. The list has no `sort` (CRITICAL, WARNING, INFO, then newest first) and,
// without `status`, only returns alerts that are not RESOLVED. POST /alerts/{alertId}/work-orders (WORK_ORDER_MANAGE)
// opens a work order for the alert (workOrdersApi below for the rest).
/** Đợt 2: `details` of a LOW_STOCK alert (sellable, threshold, suggestedQty, productId, batchId). */
export type Alert = AlertWithDetails
export type AlertListQuery = Query<'listAlerts'>
export type ResolveAlertBody = S['ResolveAlertRequest']
/** selfAssign (ĐX-1 "Tự làm"): the work order is created ACCEPTED for the caller (needs WORK_ORDER_EXECUTE too). */
export type CreateWorkOrderFromAlertBody = S['CreateWorkOrderFromAlertRequest'] & { selfAssign?: boolean }
/** V33 flow (drafts/work-order-flow.d.ts): status ACCEPTED, no PENDING_REVIEW, accept / check-in / check-out times. */
export type WorkOrder = WorkOrderFlow

export const alertsApi = {
  list: (query: AlertListQuery, signal?: AbortSignal) => list<Alert>('/alerts', query, signal),
  get: (alertId: string, signal?: AbortSignal) => api.get<Alert>(`/alerts/${id(alertId)}`, undefined, signal),
  /** OPEN → ACKNOWLEDGED, no body; an ACKNOWLEDGED alert comes back unchanged (200); RESOLVED is 409. */
  acknowledge: (alertId: string) => api.post<Alert>(`/alerts/${id(alertId)}/acknowledge`),
  /** OPEN/ACKNOWLEDGED → RESOLVED; the note (at most 500) is only sent when there is one. 409 when already resolved. */
  resolve: (alertId: string, body: ResolveAlertBody) => api.post<Alert>(`/alerts/${id(alertId)}/resolve`, body),
  /** Work order for the alert (source ALERT, its machine); an OPEN alert becomes ACKNOWLEDGED. 409 ALERT_RESOLVED / ALERT_ALREADY_HANDLED. */
  createWorkOrder: (alertId: string, body: CreateWorkOrderFromAlertBody) => api.post<WorkOrder>(`/alerts/${id(alertId)}/work-orders`, body),
}

// Telemetry and events of a machine (tab "Cảm biến & Sự kiện" of C3, FE 6.4): api-contract/api.yaml (backend #53, #56),
// MACHINE_READ. There is no heartbeat endpoint: connectivity and the last heartbeat's diagnostics (firmware, uptime,
// Wi-Fi RSSI, free heap) are fields of MachineResponse (machinesApi.get).
export type TelemetryReading = S['TelemetryReadingResponse']
export type TelemetryLatest = S['TelemetryLatestResponse']
export type MachineEvent = S['MachineEventResponse']
export type TelemetryQuery = Query<'listTelemetry'>
export type MachineEventQuery = Query<'listMachineEvents'>

export const telemetryApi = {
  /** Latest reading with LOW/NORMAL/HIGH against the machine thresholds; reading fields null when there is none yet. */
  latest: (machineId: string, signal?: AbortSignal) => api.get<TelemetryLatest>(`/machines/${id(machineId)}/telemetry/latest`, undefined, signal),
  /** History, newest first; `from` and `to` are required (to after from, at most 31 days). */
  readings: (machineId: string, query: TelemetryQuery, signal?: AbortSignal) => list<TelemetryReading>(`/machines/${id(machineId)}/telemetry`, query, signal),
  /** Event timeline, newest first; MACHINE payloads are untrusted device data (render escaped). */
  events: (machineId: string, query: MachineEventQuery, signal?: AbortSignal) => list<MachineEvent>(`/machines/${id(machineId)}/events`, query, signal),
}

// Manual refunds (screen T3 / W-12, FE 8.1): api.yaml (backend #72, docs/refunds.md). REFUND_READ lists the payments
// waiting for a refund (candidates, with the payer's account from the verified webhook), the recorded refunds and their
// totals; PAYMENT_REFUND (ADMIN) records one: the full amount of the payment, never sent by the client. from/to are
// Vietnam calendar days (inclusive).
export type RefundReason = RefundReasonV33
export type Refund = S['RefundResponse']
export type RefundCandidate = Omit<S['RefundCandidateResponse'], 'customerReport'> & { customerReport?: RefundCandidateReportV33 }
export type RefundCandidateType = NonNullable<RefundCandidate['type']>
export type RefundSummary = S['RefundSummaryResponse']
export type OrderRefund = S['OrderRefundResponse']
export type RefundBody = Omit<S['RefundPaymentRequest'], 'reason'> & { reason: RefundReason }
export type RefundListQuery = Query<'listRefunds'>
export type RefundCandidateQuery = Query<'listRefundCandidates'>
export type RefundSummaryQuery = Query<'getRefundSummary'>

export const refundsApi = {
  /** REFUNDED payments, newest refund first (no sort parameter). */
  list: (query: RefundListQuery, signal?: AbortSignal) => list<Refund>('/refunds', query, signal),
  /** SUCCESS payments of finished orders still to refund, oldest waiting first (no sort parameter). */
  candidates: (query: RefundCandidateQuery, signal?: AbortSignal) => list<RefundCandidate>('/refunds/candidates', query, signal),
  summary: (query: RefundSummaryQuery, signal?: AbortSignal) => api.get<RefundSummary>('/refunds/summary', query, signal),
  /**
   * PAYMENT_REFUND: payment SUCCESS → REFUNDED (and its order when it is the paying payment of a DISPENSE_FAILED or
   * COMPLETED order). Answers the payment detail with its `refund` block. 409 PAYMENT_ALREADY_REFUNDED,
   * REFUND_TRANSFER_REF_USED, DISPENSE_IN_PROGRESS, REFUND_REASON_MISMATCH, PAYMENT_NOT_REFUNDABLE. Never retried.
   */
  record: (paymentId: string, body: RefundBody) => api.post<PaymentDetail>(`/payments/${id(paymentId)}/refund`, body),
}

// Work orders (screens O3/O4, FE 7.1/7.2): /work-orders of api-contract/api.yaml (backend #66, #68, #70, #74).
// WORK_ORDER_READ_ALL lists everyone's (GET /work-orders), WORK_ORDER_READ_ASSIGNED the caller's own (GET /me), the detail
// and its history; someone else's work order is 404 without READ_ALL. WORK_ORDER_MANAGE creates, edits, assigns,
// unassigns, cancels and links alerts; WORK_ORDER_EXECUTE accepts, checks in, adds notes and checks out (STAFF only their own,
// ADMIN any). Edit, assign, unassign and cancel send the `version` last read (stale → 409 STALE_VERSION).
export type WorkOrderStatus = WorkOrderStatusRead
export type WorkOrderType = NonNullable<WorkOrder['type']>
export type WorkOrderPriority = NonNullable<WorkOrder['priority']>
export type WorkOrderSource = NonNullable<WorkOrder['source']>
// V33 (drafts/work-order-flow.d.ts): status filters take ACCEPTED too.
export type WorkOrderListQuery = Omit<Query<'listWorkOrders'>, 'status'> & { status?: WorkOrderStatus[] }
export type MyWorkOrderQuery = Omit<Query<'listMyWorkOrders'>, 'status'> & { status?: WorkOrderStatus[] }
export type WorkOrderEvent = WorkOrderFlowEvent
export type UpdateWorkOrderBody = S['UpdateWorkOrderRequest']
export type AssignWorkOrderBody = S['AssignWorkOrderRequest']
export type { CheckInInput, CheckOutInput, CheckOutResponse, WorkLog }
/** selfAssign (ĐX-1 "Tự làm"): created ACCEPTED and assigned to the caller. */
export type CreateWorkOrderBody = S['CreateWorkOrderRequest'] & { selfAssign?: boolean }
export type CancelWorkOrderBody = S['CancelWorkOrderRequest']
/** Check-out (#124): one RESTOCK line loaded differently than planned, sent as JSON text in `lineVariances`. */
export interface LineVariance { lineId: string; reason: string }

export const workOrdersApi = {
  /** WORK_ORDER_READ_ALL. URGENT first, then due time (none last), then oldest; `status` may repeat. */
  list: (query: WorkOrderListQuery, signal?: AbortSignal) => list<WorkOrder>('/work-orders', query, signal),
  /** WORK_ORDER_READ_ASSIGNED: the caller's own work orders, same order and paging. */
  mine: (query: MyWorkOrderQuery, signal?: AbortSignal) => list<WorkOrder>('/work-orders/me', query, signal),
  get: (workOrderId: string, signal?: AbortSignal) => api.get<WorkOrder>(`/work-orders/${id(workOrderId)}`, undefined, signal),
  /** Append-only history, oldest first. */
  events: (workOrderId: string, signal?: AbortSignal) => api.get<WorkOrderEvent[]>(`/work-orders/${id(workOrderId)}/events`, undefined, signal),
  /** Đợt 4 (ĐX-9): the same history one page at a time, newest first. */
  eventsPage: (workOrderId: string, query: { page: number; size: number }, signal?: AbortSignal) =>
    api.get<Page<WorkOrderEvent>>(`/work-orders/${id(workOrderId)}/events`, query, signal),
  /** Source MANUAL; OPEN, ASSIGNED with an assignee, or ACCEPTED for the caller with selfAssign. RESTOCK lines need RESTOCK_PLAN too. */
  create: (body: CreateWorkOrderBody) => api.post<WorkOrder>('/work-orders', body),
  /** Partial edit of an unfinished work order (title, description, priority, dueAt) with its version. */
  update: (workOrderId: string, body: UpdateWorkOrderBody) => api.patch<WorkOrder>(`/work-orders/${id(workOrderId)}`, body),
  /** OPEN/ASSIGNED/ACCEPTED → ASSIGNED (the new assignee accepts again), IN_PROGRESS stays (reassignment). */
  assign: (workOrderId: string, body: AssignWorkOrderBody) => api.post<WorkOrder>(`/work-orders/${id(workOrderId)}/assign`, body),
  /** ASSIGNED/ACCEPTED → OPEN. */
  unassign: (workOrderId: string, version: number) => api.post<WorkOrder>(`/work-orders/${id(workOrderId)}/unassign`, { version }),
  /** V33: ASSIGNED → ACCEPTED, the assignee only. */
  accept: (workOrderId: string, version: number) => api.post<WorkOrder>(`/work-orders/${id(workOrderId)}/accept`, { version }),
  /** V33: ASSIGNED → OPEN (unassigned) with a reason, the assignee only. */
  decline: (workOrderId: string, version: number, reason: string) => api.post<WorkOrder>(`/work-orders/${id(workOrderId)}/decline`, { version, reason }),
  /** V33: ACCEPTED → IN_PROGRESS with a photo taken at the machine (400 CHECK_IN_PHOTO_REQUIRED without one). */
  checkIn: (workOrderId: string, input: CheckInInput) => {
    const form = new FormData()
    form.append('photo', input.photo)
    form.append('version', String(input.version))
    if (input.stopMachine) form.append('stopMachine', 'true')
    return request<WorkOrder>('POST', `/work-orders/${id(workOrderId)}/check-in`, { body: form, timeoutMs: UPLOAD_TIMEOUT_MS })
  },
  note: (workOrderId: string, note: string) => api.post<WorkOrder>(`/work-orders/${id(workOrderId)}/notes`, { note }),
  /**
   * V33: IN_PROGRESS → DONE with at least one photo and a result note; the machine goes back ACTIVE (machineStatus).
   * RESTOCK: lineVariances for lines loaded ≠ planned.
   */
  checkOut: (workOrderId: string, input: CheckOutInput) => {
    const form = new FormData()
    for (const photo of input.photos) form.append('photos', photo)
    form.append('version', String(input.version))
    form.append('note', input.note)
    if (input.resolveLinkedAlerts === false) form.append('resolveLinkedAlerts', 'false')
    if (input.lineVariances?.length) form.append('lineVariances', JSON.stringify(input.lineVariances))
    return request<CheckOutResponse>('POST', `/work-orders/${id(workOrderId)}/check-out`, { body: form, timeoutMs: UPLOAD_TIMEOUT_MS })
  },
  /** V33: what the assignee did (times, photos, commands, columns, notes, alerts closed), for the admin to check later. */
  workLog: (workOrderId: string, signal?: AbortSignal) => api.get<WorkLog>(`/work-orders/${id(workOrderId)}/work-log`, undefined, signal),
  /** Any unfinished state → CANCELLED, with a reason and the version. */
  cancel: (workOrderId: string, body: CancelWorkOrderBody) => api.post<WorkOrder>(`/work-orders/${id(workOrderId)}/cancel`, body),
  linkAlert: (workOrderId: string, alertId: string) => api.post<WorkOrder>(`/work-orders/${id(workOrderId)}/alerts`, { alertId }),
}

// Work order tasks (backend #93, docs/work-orders.md "Việc theo cột"): what may be done on which column. Anyone who may
// read the work order lists them (with allowedOperations / blockedReason computed now); WORK_ORDER_MANAGE adds, edits
// (with version) and deletes (only while unused); the assignee marks done, skips with a reason or reopens.
export type WorkOrderTask = WorkOrderTaskV
export type WorkOrderTaskType = NonNullable<WorkOrderTask['type']>
export type WorkOrderTaskStatus = NonNullable<WorkOrderTask['status']>
export type WorkOrderTaskInput = S['WorkOrderTaskInput']
export type WorkOrderTaskAdded = S['WorkOrderTaskAddedResponse']
export type WorkOrderTaskSummary = S['WorkOrderTaskSummary']
export type TaskCommand = S['TaskCommand']
export type PlanTask = S['PlanTaskResponse']

export const workOrderTasksApi = {
  list: (workOrderId: string, signal?: AbortSignal) => api.get<WorkOrderTask[]>(`/work-orders/${id(workOrderId)}/tasks`, undefined, signal),
  /** 409 TASK_DUPLICATE (same slot and type); 400 ASSIGNEE_CANNOT_OPERATE when assigned to someone who may not operate columns. */
  add: (workOrderId: string, body: WorkOrderTaskInput) => api.post<WorkOrderTaskAdded>(`/work-orders/${id(workOrderId)}/tasks`, body),
  update: (workOrderId: string, taskId: string, body: S['UpdateWorkOrderTaskRequest']) => api.patch<WorkOrderTask>(`/work-orders/${id(workOrderId)}/tasks/${id(taskId)}`, body),
  /** Only while nothing was removed or commanded for it (409 TASK_IN_USE). */
  remove: (workOrderId: string, taskId: string) => api.delete<void>(`/work-orders/${id(workOrderId)}/tasks/${id(taskId)}`),
  /** 409 TASK_CONDITION_NOT_MET while the column still holds bowls in scope (or the refill gate is open). */
  done: (workOrderId: string, taskId: string) => api.post<WorkOrderTask>(`/work-orders/${id(workOrderId)}/tasks/${id(taskId)}/done`),
  skip: (workOrderId: string, taskId: string, reason: string) => api.post<WorkOrderTask>(`/work-orders/${id(workOrderId)}/tasks/${id(taskId)}/skip`, { reason }),
  /** SKIPPED or DONE by hand → OPEN (met automatically: 409 TASK_NOT_REOPENABLE). */
  reopen: (workOrderId: string, taskId: string) => api.post<WorkOrderTask>(`/work-orders/${id(workOrderId)}/tasks/${id(taskId)}/reopen`),
  /** Đợt 4 (drafts/staff-steps.d.ts): REMOVE_DAMAGED, how many bowls of the column must go and what is wrong, before the gates. */
  inspect: (workOrderId: string, taskId: string, body: TaskInspectionBody) => api.post<WorkOrderTask>(`/work-orders/${id(workOrderId)}/tasks/${id(taskId)}/inspection`, body),
  /** Đợt 4: bowls taken out, typed once after the gates (every gate of the column closed); a difference needs a note. */
  result: (workOrderId: string, taskId: string, body: TaskResultBody) => api.post<WorkOrderTask>(`/work-orders/${id(workOrderId)}/tasks/${id(taskId)}/result`, body),
}

// Work order evidence (backend #82, docs/work-order-evidence.md). WORK_ORDER_EXECUTE (assignee or Admin) uploads photos
// and ticks the checklist while IN_PROGRESS; WORK_ORDER_MANAGE replaces the checklist while OPEN/ASSIGNED (with version);
// The review step is gone (V33): check-out ends the work order (workOrdersApi.checkOut).
export type WorkOrderAttachment = S['WorkOrderAttachmentResponse']
export type WorkOrderAttachmentPage = S['WorkOrderAttachmentPageResponse']
/** The server's largest page of photos (a work order holds at most 15). */
export const ATTACHMENT_PAGE_SIZE = 100
export type WorkOrderAttachmentPhase = NonNullable<WorkOrderAttachment['phase']>
export type WorkOrderAttachmentFlag = NonNullable<WorkOrderAttachment['flags']>[number]
export type WorkOrderChecklistItem = S['WorkOrderChecklistItemResponse']
export type ChecklistItemInput = S['ChecklistItemInput']
export type PlanChecklistItem = S['PlanChecklistItemResponse']
export type ReplaceChecklistBody = S['ReplaceChecklistRequest']
export type CheckChecklistItemBody = S['CheckChecklistItemRequest']
export interface UploadAttachmentInput {
  file: File | Blob
  phase: WorkOrderAttachmentPhase
  /** Required for phase CHECKLIST. */
  checklistItemId?: string
  /** At most 300 characters. */
  caption?: string
}

export const workOrderEvidenceApi = {
  /**
   * Photos not removed, with fresh signed url/thumbnailUrl (they expire after a few minutes: list again). The server
   * answers a page (backend #107, size up to 100, uploadedAt ascending); a work order holds at most 15 photos, so one
   * page of 100 is the whole list.
   */
  listAttachments: (workOrderId: string, signal?: AbortSignal) =>
    api.get<WorkOrderAttachmentPage | WorkOrderAttachment[]>(`/work-orders/${id(workOrderId)}/attachments`, { page: 0, size: ATTACHMENT_PAGE_SIZE }, signal)
      .then(list => (Array.isArray(list) ? list : list?.content ?? [])),
  /** IN_PROGRESS only (409 WORK_ORDER_NOT_IN_PROGRESS); at most 15 photos (409 EVIDENCE_LIMIT_REACHED); phase etc. go as query. */
  uploadAttachment: (workOrderId: string, input: UploadAttachmentInput) => request<WorkOrderAttachment>('POST', `/work-orders/${id(workOrderId)}/attachments`, {
    query: { phase: input.phase, checklistItemId: input.checklistItemId || undefined, caption: input.caption?.trim() || undefined },
    body: filePart(input.file), timeoutMs: UPLOAD_TIMEOUT_MS,
  }),
  /** Only the uploader, IN_PROGRESS; idempotent soft delete. */
  removeAttachment: (workOrderId: string, attachmentId: string) => api.delete<void>(`/work-orders/${id(workOrderId)}/attachments/${id(attachmentId)}`),
  /** WORK_ORDER_MANAGE, OPEN/ASSIGNED, 0..30 items with the version (409 STALE_VERSION). */
  replaceChecklist: (workOrderId: string, body: ReplaceChecklistBody) => api.put<WorkOrder>(`/work-orders/${id(workOrderId)}/checklist`, body),
  /** Tick/untick an item while IN_PROGRESS. */
  checkItem: (workOrderId: string, itemId: string, body: CheckChecklistItemBody) => api.post<WorkOrder>(`/work-orders/${id(workOrderId)}/checklist/${id(itemId)}/check`, body),
}

// Restock of a RESTOCK work order (FE 7.2, backend #68). RESTOCK_PLAN (ADMIN): suggestions, work order from suggestions,
// planned lines (only while nothing was loaded against them). RESTOCK_EXECUTE: bowls loaded per line from one batch,
// while the work order is IN_PROGRESS. Old bowls are taken out with maintenance commands carrying workOrderId.
export type RestockView = RestockViewV
export type RestockLine = RestockLineV
export type RestockLoad = S['RestockLoad']
export type LinkedMaintenanceCommand = S['LinkedMaintenanceCommand']
export type RestockSuggestions = S['RestockSuggestionResponse']
export type SlotSuggestion = S['SlotSuggestion']
export type RestockLineInput = RestockLineInputV
export type UpdateRestockLineBody = UpdateRestockLineBodyV
export type RestockLoadBody = S['RestockLoadRequest']
export type RestockLoadResult = S['RestockLoadResponse']
export type CreateRestockWorkOrderBody = S['CreateRestockWorkOrderRequest']

export const restockApi = {
  /** Lines with their loads, linked maintenance commands and bowls removed by reason (same visibility as the work order). */
  view: (workOrderId: string, signal?: AbortSignal) => api.get<RestockView>(`/work-orders/${id(workOrderId)}/restock`, undefined, signal),
  suggestions: (machineId: string, signal?: AbortSignal) => api.get<RestockSuggestions>(`/machines/${id(machineId)}/restock-suggestions`, undefined, signal),
  /** One line per slot whose suggestion is not NONE; 409 NOTHING_TO_RESTOCK when nothing needs it. */
  createFromSuggestions: (machineId: string, body: CreateRestockWorkOrderBody) => api.post<WorkOrder>(`/machines/${id(machineId)}/restock-work-orders`, body),
  addLine: (workOrderId: string, body: RestockLineInput) => api.post<RestockLine>(`/work-orders/${id(workOrderId)}/restock-lines`, body),
  /** Only while nothing was loaded against the line (409 LINE_ALREADY_LOADED). */
  updateLine: (workOrderId: string, lineId: string, body: UpdateRestockLineBody) => api.patch<RestockLine>(`/work-orders/${id(workOrderId)}/restock-lines/${id(lineId)}`, body),
  /** Takes a planned line out of the plan, only while nothing was loaded against it (409 LINE_ALREADY_LOADED). */
  removeLine: (workOrderId: string, lineId: string) => api.delete<void>(`/work-orders/${id(workOrderId)}/restock-lines/${id(lineId)}`),
  /** Bowls physically placed in the line's column from one batch; never retried automatically. */
  load: (workOrderId: string, lineId: string, body: RestockLoadBody) => api.post<RestockLoadResult>(`/work-orders/${id(workOrderId)}/restock-lines/${id(lineId)}/loads`, body),
}

// Maintenance plans (screen O5, FE 7.3): /maintenance-plans of api.yaml (backend #70). MAINTENANCE_PLAN_READ reads,
// MAINTENANCE_PLAN_MANAGE (ADMIN) changes. Dates are Vietnam calendar days; never deleted, only deactivated.
export type MaintenancePlan = MaintenancePlanV
export type MaintenancePlanListQuery = Query<'listMaintenancePlans'>
export type UpcomingPlanQuery = Query<'listUpcomingMaintenance'>
export type CreateMaintenancePlanBody = CreateMaintenancePlanRequestV
export type UpdateMaintenancePlanBody = UpdateMaintenancePlanRequestV
export type { RepeatUnit } from './drafts/maintenance-repeat'
export type PlanWorkOrder = S['PlanWorkOrderResponse']

export const maintenancePlansApi = {
  /** By next due date (no sort parameter). */
  list: (query: MaintenancePlanListQuery, signal?: AbortSignal) => list<MaintenancePlan>('/maintenance-plans', query, signal),
  get: (planId: string, signal?: AbortSignal) => api.get<MaintenancePlan>(`/maintenance-plans/${id(planId)}`, undefined, signal),
  /** Active plans due within `days` (1..90), overdue ones included. */
  upcoming: (query: UpcomingPlanQuery, signal?: AbortSignal) => api.get<MaintenancePlan[]>('/maintenance-plans/upcoming', query, signal),
  create: (body: CreateMaintenancePlanBody) => api.post<MaintenancePlan>('/maintenance-plans', body),
  /** Partial change with the version last read. */
  update: (planId: string, body: UpdateMaintenancePlanBody) => api.patch<MaintenancePlan>(`/maintenance-plans/${id(planId)}`, body),
  activate: (planId: string) => api.post<MaintenancePlan>(`/maintenance-plans/${id(planId)}/activate`),
  deactivate: (planId: string) => api.post<MaintenancePlan>(`/maintenance-plans/${id(planId)}/deactivate`),
  /** The work order of the current occurrence now, regardless of lead days. */
  generateNow: (planId: string) => api.post<WorkOrder>(`/maintenance-plans/${id(planId)}/generate-now`),
  /** Work orders generated by the plan, newest occurrence first. */
  workOrders: (planId: string, signal?: AbortSignal) => api.get<PlanWorkOrder[]>(`/maintenance-plans/${id(planId)}/work-orders`, undefined, signal),
  /** MAINTENANCE_PLAN_MANAGE (backend #82): replaces the checklist template (0..30 items); generated work orders keep theirs. */
  replaceChecklist: (planId: string, body: S['ReplacePlanChecklistRequest']) => api.put<MaintenancePlan>(`/maintenance-plans/${id(planId)}/checklist`, body),
  /** MAINTENANCE_PLAN_MANAGE (backend #93): replaces the task templates (0..20) copied into every generated work order. */
  replaceTasks: (planId: string, body: S['ReplacePlanTasksRequest']) => api.put<MaintenancePlan>(`/maintenance-plans/${id(planId)}/tasks`, body),
}

// Maintenance commands (tab "Bảo trì" of C3, FE 7.4; also the restock of FE 7.2): api.yaml (backend #64, #68).
// MAINTENANCE_COMMAND_EXECUTE sends a column command and reconciles; MACHINE_RESET (ADMIN) resets the controller;
// MAINTENANCE_COMMAND_READ lists. POSTs need an Idempotency-Key: one per click, the same one when retrying that click.
/** Đợt 4 (drafts/slot-control.d.ts): six gate operations and what a close recorded. */
export type MaintenanceCommand = MaintenanceCommandV33
export type MaintenanceOperation = MaintenanceOperationV33
export type MaintenanceCommandStatus = NonNullable<MaintenanceCommand['status']>
export type MaintenanceReason = NonNullable<S['CreateMaintenanceCommandRequest']['reason']>
/** Column command body. The pre-#118 operations (OPEN_REFILL … CLOSE_COLUMN, REMOVE_ITEM with inventoryItemId) are refused by the backend now. */
export type CreateMaintenanceCommandBody = Omit<S['CreateMaintenanceCommandRequest'], 'operation'> & { operation: MaintenanceOperation; inventoryItemId?: string }
export type ResetMachineBody = S['ResetMachineRequest']
export type ReconcileMaintenanceCommandBody = S['ReconcileMaintenanceCommandRequest']
export type MaintenanceCommandQuery = Query<'listMaintenanceCommands'>
const idempotent = (key: string) => ({ 'Idempotency-Key': key })

export const maintenanceCommandsApi = {
  /** Newest first. */
  list: (query: MaintenanceCommandQuery, signal?: AbortSignal) => list<MaintenanceCommand>('/maintenance-commands', query, signal),
  get: (commandId: string, signal?: AbortSignal) => api.get<MaintenanceCommand>(`/maintenance-commands/${id(commandId)}`, undefined, signal),
  /** PENDING command for one column; the same key and body answer the existing command (200). */
  create: (machineId: string, slotId: string, body: CreateMaintenanceCommandBody, idempotencyKey: string) =>
    api.post<MaintenanceCommand>(`/machines/${id(machineId)}/slots/${id(slotId)}/maintenance-commands`, body, idempotent(idempotencyKey)),
  /** Đợt 4 (ĐX-5): one of the six gate buttons; a close carries what the person did (removed, loads or handedToCustomer). */
  gate: (machineId: string, slotId: string, body: GateCommandBody, idempotencyKey: string) =>
    api.post<MaintenanceCommand>(`/machines/${id(machineId)}/slots/${id(slotId)}/maintenance-commands`, body, idempotent(idempotencyKey)),
  /** RESET of the controller (MACHINE_RESET). */
  reset: (machineId: string, body: ResetMachineBody, idempotencyKey: string) =>
    api.post<MaintenanceCommand>(`/machines/${id(machineId)}/reset`, body, idempotent(idempotencyKey)),
  /** NEEDS_RECONCILIATION → RECONCILED with what Staff found at the machine. */
  reconcile: (commandId: string, body: ReconcileMaintenanceCommandBody) => api.post<MaintenanceCommand>(`/maintenance-commands/${id(commandId)}/reconcile`, body),
}

// Near-expiry discount setting (FE 7.5, backend #61): PRICING_READ reads, PRICING_MANAGE (ADMIN) replaces it with the
// version last read (stale → 409).
export type NearExpiryDiscount = S['NearExpiryDiscountResponse']
export type UpdateNearExpiryDiscountBody = S['UpdateNearExpiryDiscountRequest']
// Đợt 2 (ĐX-8): portal notifications of the signed-in user, each with the page that handles it (actionPath).
export type Notification = NotificationWithTarget
export type { NotificationPage, NotificationQuery, InventorySettings, StockMap, UpdateInventorySettingsBody }
export type { OrderReportType, MachineReportType, ReportFormKind, OrderReportBody, OrderReportForm, OrderReportSubmitted, ReportBankAccount, ReportBatchV33, CheckBatchResult } from './drafts/incident-refund'
export type { NotificationType, NotificationTargetType, StockMapSlot, LowStockDetails, UpdateSlotWithStock } from './drafts/notifications-stock'
export const notificationsApi = {
  mine: (query: NotificationQuery, signal?: AbortSignal) => api.get<NotificationPage>('/notifications/me', { ...query }, signal),
  unreadCount: (signal?: AbortSignal) => api.get<{ unread: number }>('/notifications/me/unread-count', undefined, signal),
  /** Idempotent: `marked` is 0 when it was already read. */
  read: (notificationId: string) => api.post<{ marked: number }>(`/notifications/${id(notificationId)}/read`),
  readAll: () => api.post<{ marked: number }>('/notifications/me/read-all'),
}
// Đợt 2 (ĐX-4): the system-wide low-stock threshold (ADMIN).
export const inventorySettingsApi = {
  get: (signal?: AbortSignal) => api.get<InventorySettings>('/inventory-settings', undefined, signal),
  update: (body: UpdateInventorySettingsBody) => api.put<InventorySettings>('/inventory-settings', body),
}

export const pricingApi = {
  get: (signal?: AbortSignal) => api.get<NearExpiryDiscount>('/pricing/near-expiry-discount', undefined, signal),
  update: (body: UpdateNearExpiryDiscountBody) => api.put<NearExpiryDiscount>('/pricing/near-expiry-discount', body),
}

export type { Q as QueryParams }

// Customer incident reports (backend #74, docs/customer-reports.md).
// Public form (no account, no Authorization): the token of the machine's QR names the machine; the report goes as
// multipart/form-data (part `report` = PublicReportRequest JSON, 0..3 `photos`), built by features/incident/incident.ts.
export type ReportType = AnyReportType
export type ReportForm = MachineReportForm
export type ReportSubmitted = S['ReportSubmittedResponse']
export type PublicReportBody = Omit<S['PublicReportRequest'], 'type'> & { type: ReportType }
export type ReportLink = KioskReportLinkV33

/** One order report form, whether the order comes nested (draft, mock) or flat (backend #113). */
export function orderReportForm(data: OrderReportForm | S['OrderReportFormResponse']): OrderReportForm {
  if ('order' in data && data.order) return data
  const flat = data as S['OrderReportFormResponse']
  return {
    kind: 'ORDER', machineCode: flat.machineCode ?? '', machineName: flat.machineName ?? null,
    order: {
      orderCode: flat.orderCode ?? '', status: '', createdAt: flat.purchasedAt ?? '', totalAmount: flat.amount ?? 0,
      items: flat.productName ? [{ productName: flat.productName, quantity: 1 }] : [],
    },
    expiresAt: flat.expiresAt ?? '', types: (flat.types ?? []).filter((type): type is OrderReportForm['types'][number] => type === 'PAID_NOT_RECEIVED' || type === 'WRONG_ITEM' || type === 'SPOILED_FRUIT'),
    maxPhotos: flat.maxPhotos ?? 3, maxPhotoBytes: flat.maxPhotoBytes ?? 2 * 1024 * 1024,
    existingReportCode: flat.existingReportCode ?? null,
  }
}

export const publicReportsApi = {
  /** Machine name and code, report types and photo limits; 404 for an unknown or rotated token (or INACTIVE machine). */
  form: (reportToken: string, signal?: AbortSignal) => request<ReportForm>('GET', `/public/report-forms/${id(reportToken)}`, { auth: false, signal }),
  /** 201 with the same body for every accepted report; 400, 404, 413 (over 7 MB), 429 with Retry-After. */
  submit: (reportToken: string, form: FormData, signal?: AbortSignal) =>
    request<ReportSubmitted>('POST', `/public/report-forms/${id(reportToken)}/reports`, { body: form, auth: false, signal, timeoutMs: 60_000 }),
  /** Đợt 3 (ĐX-6) Form 1: the order of the link, read-only; 404 unknown token, 410 after the 7 days. */
  /** The backend (#113) sends the order flat (orderCode, productName, amount, purchasedAt): read into the page's shape. */
  orderForm: (orderToken: string, signal?: AbortSignal) =>
    request<OrderReportForm | S['OrderReportFormResponse']>('GET', `/public/order-reports/${id(orderToken)}`, { auth: false, signal }).then(orderReportForm),
  /** multipart like `submit` (part `report` = OrderReportBody); 201, `appended` when added to the order's open report. */
  orderSubmit: (orderToken: string, form: FormData, signal?: AbortSignal) =>
    request<OrderReportSubmitted>('POST', `/public/order-reports/${id(orderToken)}/reports`, { body: form, auth: false, signal, timeoutMs: 60_000 }),
}

// Management side: CUSTOMER_REPORT_READ lists and reads (STAFF: only reports of work orders assigned to them, others
// 404; contact always masked); CUSTOMER_REPORT_MANAGE (ADMIN) sees the full contact and reviews, resolves, rejects.
export type CustomerReport = Omit<S['CustomerReportSummaryResponse'], 'type' | 'resolution'> & { type?: ReportType; resolution?: NonNullable<S['CustomerReportSummaryResponse']['resolution']> }
export type CustomerReportDetail = CustomerReportDetailV33
export type CustomerReportListQuery = Query<'listCustomerReports'>
export type ReportDecisionBody = S['ReportDecisionRequest']
export type ReportStatus = NonNullable<CustomerReport['status']>
export type ReportVerdict = NonNullable<CustomerReport['verdict']>
/** Plus NOT_VALID ("Không đúng sự thật", L1, asked of the backend 16/12/2026). */
export type ReportResolution = NonNullable<CustomerReport['resolution']> | 'NOT_VALID'

export const customerReportsApi = {
  /** Newest first, no sort parameter. */
  list: (query: CustomerReportListQuery, signal?: AbortSignal) => list<CustomerReport>('/customer-reports', query, signal),
  get: (reportId: string, signal?: AbortSignal) => api.get<CustomerReportDetail>(`/customer-reports/${id(reportId)}`, undefined, signal),
  /** The re-encoded image (JPEG/PNG) read with the session token: show it through an object URL, never a raw <img src>. */
  photo: (reportId: string, photoId: string, signal?: AbortSignal) => requestBlob(`/customer-reports/${id(reportId)}/photos/${id(photoId)}`, signal),
  /** NEW → IN_REVIEW, no body; 409 REPORT_NOT_NEW / REPORT_ALREADY_CLOSED. */
  review: (reportId: string) => api.post<CustomerReportDetail>(`/customer-reports/${id(reportId)}/review`),
  /** → RESOLVED with FIXED, NO_ACTION_NEEDED or REFUNDED (final). */
  resolve: (reportId: string, body: ReportDecisionBody) => api.post<CustomerReportDetail>(`/customer-reports/${id(reportId)}/resolve`, body),
  /** → REJECTED with SPAM, DUPLICATE or NOT_VALID (final). */
  reject: (reportId: string, body: RejectReportBody) => api.post<CustomerReportDetail>(`/customer-reports/${id(reportId)}/reject`, body),
  /**
   * Đợt 3 (ĐX-7, PAYMENT_REFUND): the admin transferred the money to the account the customer gave; the paying payment
   * is refunded (reason from the report type) and the report RESOLVED / REFUNDED. 409 like POST /payments/{id}/refund.
   */
  confirmRefund: (reportId: string, body: ConfirmRefundBody) => api.post<CustomerReportDetail>(`/customer-reports/${id(reportId)}/confirm-refund`, body),
  /** Đợt 3: the batch of the report stops selling, and a work order takes its bowls out of each machine holding them. */
  /** Backend #114: the reason is required (no body: 415, blank: 400). */
  checkBatch: (reportId: string, body: CheckBatchBody) => api.post<CheckBatchResult>(`/customer-reports/${id(reportId)}/check-batch`, body),
}

// Dashboard and sales reports (backend #76, docs/reports.md). Every figure is computed by the server; the web only
// shows it. from / to are inclusive business-zone dates (yyyy-MM-dd, at most 366 days); machineId and productId repeat
// (at most 20 each, an unknown id is 400). A sale is a delivered order at completed_at; refunds count at refunded_at.
export type DashboardOverview = S['DashboardOverviewResponse']
export type DashboardMachine = S['MachineDetail']
export type SalesSummary = S['SalesSummary']
export type SalesSeries = S['SalesSeries']
export type SalesBucket = S['SalesBucket']
export type SalesGranularity = NonNullable<SalesSeries['granularity']>
export type PeakHours = S['PeakHours']
export type PeakHour = S['PeakHour']
export type ProductReport = S['ProductReport']
export type ProductSales = S['ProductSales']
export type ProductSort = NonNullable<ProductReport['sortBy']>
export type MachineReport = S['MachineReport']
export type MachineSales = S['MachineSales']
export type SalesQuery = Query<'getSalesSummary'>
export type SalesExportFormat = Query<'exportSalesReport'>['format']

export const dashboardApi = {
  /** DASHBOARD_READ (ADMIN, STAFF); `today` and `refunds` only with REPORT_SALES_READ (absent otherwise). Poll every 30 s. */
  overview: (signal?: AbortSignal) => api.get<DashboardOverview>('/dashboard/overview', undefined, signal),
}

export const salesReportsApi = {
  summary: (query: SalesQuery, signal?: AbortSignal) => api.get<SalesSummary>('/reports/sales/summary', query, signal),
  timeseries: (query: Query<'getSalesTimeseries'>, signal?: AbortSignal) => api.get<SalesSeries>('/reports/sales/timeseries', query, signal),
  peakHours: (query: Query<'getSalesPeakHours'>, signal?: AbortSignal) => api.get<PeakHours>('/reports/sales/peak-hours', query, signal),
  products: (query: Query<'getSalesByProduct'>, signal?: AbortSignal) => api.get<ProductReport>('/reports/sales/products', query, signal),
  machines: (query: Query<'getSalesByMachine'>, signal?: AbortSignal) => api.get<MachineReport>('/reports/sales/machines', query, signal),
  /** REPORT_EXPORT: the CSV / PDF attachment (freshvend-sales_<from>_<to>.<ext>), read with the session token. */
  export: (query: Query<'exportSalesReport'>, signal?: AbortSignal) =>
    requestFile('/reports/sales/export', { query, accept: query.format === 'PDF' ? 'application/pdf, application/json' : 'text/csv, application/json', signal, timeoutMs: 60_000 }),
}

// Đợt 4 (ĐX-9): pickers search on the server (at most 20 short rows) instead of loading 100 records.
// The rows of the BE differ by kind (UserOptionResponse: fullName/email, ProductOptionResponse: sku/name,
// ProductBatchOptionResponse: batchCode/remaining, MachineOptionResponse: code/name): `toOptionRow` turns each into the
// one OptionRow the pickers read, so a staff account never shows as a blank choice. BE has no `activeOnly`: it returns
// ACTIVE rows unless includeInactive=true, so activeOnly: false (filters) asks for the inactive ones too.
type RawOptionRow = Partial<OptionRow> & { fullName?: string | null; email?: string | null; sku?: string | null; batchCode?: string | null; remaining?: number | null; expiresAt?: string | null }
export function toOptionRow(row: RawOptionRow): OptionRow {
  const code = row.code ?? row.sku ?? row.batchCode ?? row.email ?? null
  const batchName = row.batchCode != null && row.name == null ? (row.remaining != null ? `còn ${row.remaining} hộp` : row.batchCode) : undefined
  const name = row.name ?? row.fullName ?? batchName ?? row.email ?? code ?? ''
  return { id: row.id ?? '', code: code === name ? null : code, name, detail: row.detail ?? row.expiresAt ?? null }
}
const optionsOf = (path: string) => (query: OptionsQuery = {}, signal?: AbortSignal) =>
  api.get<RawOptionRow[] | null>(path, {
    q: query.q?.trim() || undefined, productId: query.productId || undefined, role: query.role || undefined,
    includeInactive: query.activeOnly === false ? true : undefined,
  }, signal).then(rows => (rows ?? []).map(toOptionRow).filter(row => row.id))
export const optionsApi = {
  machines: optionsOf('/machines/options'),
  products: optionsOf('/products/options'),
  batches: optionsOf('/product-batches/options'),
  users: optionsOf('/users/options'),
}
export type { GateCommandBody, GateOperation, LoadedBowls, OptionRow, OptionsQuery, RemovedBowls, StuckOrder } from './drafts/slot-control'
export type { TaskInspectionBody, TaskResultBody } from './drafts/staff-steps'
