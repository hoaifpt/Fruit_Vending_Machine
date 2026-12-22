// Đợt 2 (ĐX-8) of the mock, as drafts/notifications-stock.d.ts: portal notifications of the signed-in user
// (GET /notifications/me, GET /notifications/me/unread-count, POST /notifications/{id}/read, POST
// /notifications/me/read-all). Each carries type, targetType, targetId and actionPath, the page that handles it,
// computed for the recipient's role. Created from the seed (open alerts, assigned and cancelled work orders) and when
// things happen: a new alert, a work order assigned, changed, cancelled or declined, a customer report.
import { MockHttpError, ok } from './http.ts'
import type { HandlerContext, Route } from './handlers.ts'
import type { MockAlert, MockStore } from './seed.ts'
import type { NotificationTargetType, NotificationType, NotificationWithTarget } from '../drafts/notifications-stock'

export interface MockNotification {
  id: string
  userId: string
  type: NotificationType
  targetType: NotificationTargetType
  targetId: string
  /** Machine of the target (low stock: the restock form of that machine). */
  machineId: string | null
  /** An ALERT about low stock: its page is the prefilled restock form. */
  lowStock?: boolean
  title: string
  message: string | null
  severity: 'INFO' | 'WARNING' | 'CRITICAL'
  alertId: string | null
  workOrderId: string | null
  createdAt: string
  readAt: string | null
}

const NOTIFICATION_TYPES: readonly NotificationType[] = [
  'ALERT', 'CUSTOMER_REPORT', 'BATCH_SPOILAGE_SUSPECTED', 'REFUND_CANDIDATE', 'LATE_SUCCESS_AFTER_REFUND', 'WORK_ORDER_ASSIGNED', 'WORK_ORDER_UNASSIGNED',
  'WORK_ORDER_UPDATED', 'WORK_ORDER_CANCELLED', 'WORK_ORDER_DUE_SOON', 'WORK_ORDER_OVERDUE', 'WORK_ORDER_SYSTEM_CREATED', 'WORK_ORDER_TASK_ADDED',
  'WORK_ORDER_ACCEPTED', 'WORK_ORDER_DECLINED', 'WORK_ORDER_DONE', 'WORK_ORDER_SUBMITTED', 'WORK_ORDER_REVIEW_REMINDER', 'WORK_ORDER_APPROVED',
  'WORK_ORDER_REJECTED', 'COLUMN_OPEN_TOO_LONG', 'COMMAND_ATTENTION', 'PLAN_SKIPPED', 'SYSTEM',
]
const SEVERITY_RANK: Readonly<Record<MockNotification['severity'], number>> = { INFO: 0, WARNING: 1, CRITICAL: 2 }
const iso = (ms: number) => new Date(ms).toISOString()
const newId = () => crypto.randomUUID()
const decode = (value: string) => decodeURIComponent(value)
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i
function route(method: string, template: string, policy: Route['policy'], handle: Route['handle']): Route {
  const source = template.replace(/:(\w+)/g, '(?<$1>[^/]+)')
  return { method, pattern: new RegExp(`^${source}/?$`), policy, handle }
}

const listOf = (store: MockStore) => (store.notifications ??= [])
/** Active accounts with the ADMIN role (the receivers of alerts, customer reports, refunds and declines). */
export const adminIds = (store: MockStore) => store.users.filter(user => user.status === 'ACTIVE' && user.roles.some(role => role.replace(/^ROLE_/, '') === 'ADMIN')).map(user => user.id!)

export function notify(store: MockStore, userIds: readonly (string | null | undefined)[], input: Omit<MockNotification, 'id' | 'userId' | 'createdAt' | 'readAt'>, now: number) {
  for (const userId of new Set(userIds.filter((value): value is string => !!value))) {
    listOf(store).push({ id: newId(), userId, createdAt: iso(now), readAt: null, ...input })
  }
}

/** Page of the management web that handles the notification, for this recipient (BE computes it; FE only navigates). */
export function actionPathOf(notification: MockNotification): string {
  const target = encodeURIComponent(notification.targetId)
  switch (notification.type) {
    case 'ALERT': return notification.lowStock
      ? `/admin/tickets?new=restock&machineId=${encodeURIComponent(notification.machineId ?? '')}&alertId=${target}`
      : `/admin/alerts/${target}`
    case 'CUSTOMER_REPORT': return `/admin/customer-reports/${target}`
    case 'REFUND_CANDIDATE': return `/admin/refunds?paymentId=${target}`
    case 'COLUMN_OPEN_TOO_LONG': return `/admin/tickets/${target}`
    default: return `/admin/tickets/${target}`
  }
}
/** BE #162: the work order of the notification (its own, else the one handling its alert) as it is now. */
function workOrderOf(store: MockStore, notification: MockNotification) {
  const order = notification.workOrderId ? store.workOrders.find(row => row.id === notification.workOrderId)
    : notification.alertId ? store.workOrders.filter(row => row.alertIds.includes(notification.alertId!) && row.status !== 'CANCELLED').at(-1) : undefined
  if (!order) return { workOrderId: notification.workOrderId }
  return {
    workOrderId: order.id, workOrderCode: order.code, workOrderType: order.type, workOrderStatus: order.status,
    assigneeName: store.users.find(user => user.id === order.assigneeId)?.fullName ?? null,
  }
}
const view = (store: MockStore, notification: MockNotification): NotificationWithTarget => ({
  id: notification.id, alertId: notification.alertId, title: notification.title, message: notification.message, ...workOrderOf(store, notification),
  severity: notification.severity, read: !!notification.readAt, readAt: notification.readAt, createdAt: notification.createdAt,
  type: notification.type, targetType: notification.targetType, targetId: notification.targetId, actionPath: actionPathOf(notification),
  machineId: notification.machineId, machineCode: store.machines.find(machine => machine.id === notification.machineId)?.code ?? null,
})

// ---- events that notify

export function notifyAlert(store: MockStore, alert: MockAlert, now: number) {
  const lowStock = alert.type === 'LOW_STOCK'
  notify(store, adminIds(store), {
    type: 'ALERT', ...(lowStock ? { lowStock } : {}), targetType: 'ALERT', targetId: alert.id!, machineId: alert.machineId ?? null,
    title: alert.title ?? 'Cảnh báo', message: alert.message ?? null, severity: alert.severity, alertId: alert.id!, workOrderId: null,
  }, now)
}

interface OrderLike { id: string; code?: string | null; title?: string | null; machineId?: string | null; assigneeId?: string | null }
/** A work order event that someone must hear about: assigned (assignee), changed / cancelled (assignee), declined (admins). */
export function notifyWorkOrderEvent(store: MockStore, order: OrderLike, type: string, actorId: string | null, now: number, extra: { note?: string | null; assigneeId?: string | null } = {}) {
  const base = { targetType: 'WORK_ORDER' as const, targetId: order.id, machineId: order.machineId ?? null, alertId: null, workOrderId: order.id }
  const label = `${order.code ?? 'Phiếu'} · ${order.title ?? ''}`.trim()
  const assignee = extra.assigneeId ?? order.assigneeId ?? null
  const toAssignee = assignee && assignee !== actorId ? [assignee] : []
  if (type === 'ASSIGNED') notify(store, toAssignee, { ...base, type: 'WORK_ORDER_ASSIGNED', title: `Bạn được giao phiếu ${label}`, message: 'Mở phiếu và bấm “Nhận việc” hoặc “Từ chối”.', severity: 'INFO' }, now)
  else if (type === 'UPDATED') notify(store, toAssignee, { ...base, type: 'WORK_ORDER_UPDATED', title: `Phiếu ${label} vừa được sửa`, message: null, severity: 'INFO' }, now)
  else if (type === 'CANCELLED') notify(store, toAssignee, { ...base, type: 'WORK_ORDER_CANCELLED', title: `Phiếu ${label} đã bị hủy`, message: extra.note ?? null, severity: 'WARNING' }, now)
  else if (type === 'DECLINED') {
    const who = store.users.find(user => user.id === actorId)?.fullName ?? 'Nhân viên'
    notify(store, adminIds(store).filter(id => id !== actorId), { ...base, type: 'WORK_ORDER_DECLINED', title: `${who} từ chối phiếu ${label}`, message: extra.note ?? null, severity: 'WARNING' }, now)
  }
}

export function notifyCustomerReport(store: MockStore, report: { id: string; code: string; machineId: string; type?: string | null }, now: number) {
  const machine = store.machines.find(candidate => candidate.id === report.machineId)
  notify(store, adminIds(store), {
    type: 'CUSTOMER_REPORT', targetType: 'CUSTOMER_REPORT', targetId: report.id, machineId: report.machineId, alertId: null, workOrderId: null,
    title: `Khách báo sự cố ${report.code}`, message: machine ? `Máy ${machine.code}` : null, severity: 'WARNING',
  }, now)
}

export function notifyRefundCandidate(store: MockStore, paymentId: string, orderCode: string, machineId: string | null, now: number) {
  notify(store, adminIds(store), {
    type: 'REFUND_CANDIDATE', targetType: 'PAYMENT', targetId: paymentId, machineId, alertId: null, workOrderId: null,
    title: `Cần hoàn tiền đơn ${orderCode}`, message: null, severity: 'WARNING',
  }, now)
}

/** Notifications of the seed: open alerts for the admins, the unfinished work orders given to staff, one refund to do. */
export function seedNotifications(store: MockStore, nowMs: number, refundable: { paymentId: string; orderCode: string; machineId: string | null; at: number }[] = []) {
  store.notifications = []
  for (const alert of store.alerts.filter(row => row.status !== 'RESOLVED')) notifyAlert(store, alert, Date.parse(alert.triggeredAt ?? iso(nowMs)))
  for (const event of store.workOrderEvents) {
    const order = store.workOrders.find(row => row.id === event.workOrderId)
    if (!order || (event.type !== 'ASSIGNED' && event.type !== 'CANCELLED')) continue
    if (event.type === 'ASSIGNED' && order.status === 'CANCELLED') continue
    notifyWorkOrderEvent(store, order, event.type, event.actor?.id ?? null, Date.parse(event.createdAt ?? iso(nowMs)), { note: event.note, assigneeId: order.assigneeId })
  }
  for (const row of refundable) notifyRefundCandidate(store, row.paymentId, row.orderCode, row.machineId, row.at)
  // Older ones already read, so the bell starts with a few unread.
  for (const notification of store.notifications) if (Date.parse(notification.createdAt) < nowMs - 24 * 3_600_000) notification.readAt = notification.createdAt
}

// ---- routes (any signed-in account, own notifications only)

function mine(ctx: HandlerContext) {
  return listOf(ctx.store).filter(row => row.userId === ctx.user!.id).sort((a, b) => b.createdAt.localeCompare(a.createdAt) || b.id.localeCompare(a.id))
}
function intParam(query: URLSearchParams, name: string, fallback: number, min: number, max: number) {
  const raw = query.get(name)
  if (raw === null || raw === '') return fallback
  const value = Number(raw)
  if (!Number.isInteger(value) || value < min || value > max) throw new MockHttpError(400, 'Dữ liệu gửi lên chưa hợp lệ.', { [name]: `Phải từ ${min} đến ${max}.` })
  return value
}

export const notificationRoutes: Route[] = [
  route('GET', '/notifications/me', 'any', ctx => {
    const page = intParam(ctx.query, 'page', 0, 0, 1_000_000), size = intParam(ctx.query, 'size', 20, 1, 100)
    const unreadOnly = ctx.query.get('unreadOnly') === 'true'
    // Draft (BE spec 9f): type and machineId narrow the list of the "Thông báo" page.
    const type = ctx.query.get('type') || undefined, machineId = ctx.query.get('machineId') || undefined
    if (type && !NOTIFICATION_TYPES.includes(type as NotificationType)) throw new MockHttpError(400, 'Dữ liệu gửi lên chưa hợp lệ.', { type: 'Loại thông báo không hợp lệ.' })
    if (machineId && !UUID.test(machineId)) throw new MockHttpError(400, 'Dữ liệu gửi lên chưa hợp lệ.', { machineId: 'Phải là UUID.' })
    const sort = ctx.query.get('sort') || 'createdAt,desc'
    if (!/^(createdAt|severity),(asc|desc)$/.test(sort)) throw new MockHttpError(400, 'Dữ liệu gửi lên chưa hợp lệ.', { sort: 'Chỉ sắp xếp theo createdAt hoặc severity.' })
    const [field, direction] = sort.split(',')
    const sign = direction === 'asc' ? 1 : -1
    const rows = mine(ctx).filter(row => (!unreadOnly || !row.readAt) && (!type || row.type === type) && (!machineId || row.machineId === machineId))
    // mine() is newest first; a stable sort keeps that order within one severity.
    if (field === 'severity') rows.sort((a, b) => sign * (SEVERITY_RANK[a.severity] - SEVERITY_RANK[b.severity]))
    else if (direction === 'asc') rows.reverse()
    return ok({ content: rows.slice(page * size, page * size + size).map(row => view(ctx.store, row)), page, size, totalElements: rows.length, totalPages: Math.ceil(rows.length / size) })
  }),
  route('GET', '/notifications/me/unread-count', 'any', ctx => ok({ unread: mine(ctx).filter(row => !row.readAt).length })),
  route('POST', '/notifications/me/read-all', 'any', ctx => {
    const unread = mine(ctx).filter(row => !row.readAt)
    for (const row of unread) row.readAt = iso(ctx.now)
    return ok({ marked: unread.length })
  }),
  route('POST', '/notifications/:id/read', 'any', ctx => {
    const id = decode(ctx.params.id)
    if (!UUID.test(id)) throw new MockHttpError(400, 'Invalid notification id')
    const row = listOf(ctx.store).find(candidate => candidate.id === id && candidate.userId === ctx.user!.id)
    if (!row) throw new MockHttpError(404, 'Notification not found')
    if (row.readAt) return ok({ marked: 0 })
    row.readAt = iso(ctx.now)
    return ok({ marked: 1 })
  }),
]
