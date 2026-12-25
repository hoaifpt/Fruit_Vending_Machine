// Đợt 2 (ĐX-8): rules of the notification bell, without React, unit-tested in tests/notifications.test.mjs. Each
// notification carries its target page (actionPath, computed by the backend for the recipient's role); the FE only
// checks that it is a page of this web and otherwise falls back to the page of its target.
import type { Notification, NotificationQuery, NotificationType } from '../api/resources.ts'
import { formatDateTime } from '../lib/format.ts'
import { statusMeta } from '../lib/status.ts'
import { TICKET_TYPE_LABELS } from './tickets.ts'

export const NOTIFICATION_POLL_MS = 30_000
export const NOTIFICATION_PAGE_SIZE = 10
export const notificationQuery = (unreadOnly: boolean, page = 0): NotificationQuery => ({ ...(unreadOnly ? { unreadOnly: true } : {}), page, size: NOTIFICATION_PAGE_SIZE })

export const NOTIFICATION_TYPE_LABELS: Readonly<Record<NotificationType, string>> = {
  ALERT: 'Cảnh báo máy', CUSTOMER_REPORT: 'Khách báo sự cố', BATCH_SPOILAGE_SUSPECTED: 'Nghi lô bị hư', REFUND_CANDIDATE: 'Cần hoàn tiền',
  LATE_SUCCESS_AFTER_REFUND: 'Tiền về sau khi đã hoàn',
  WORK_ORDER_ASSIGNED: 'Được giao việc', WORK_ORDER_UNASSIGNED: 'Bị bỏ phân công', WORK_ORDER_UPDATED: 'Phiếu thay đổi',
  WORK_ORDER_CANCELLED: 'Phiếu bị hủy', WORK_ORDER_DUE_SOON: 'Phiếu sắp đến hạn', WORK_ORDER_OVERDUE: 'Phiếu quá hạn',
  WORK_ORDER_SYSTEM_CREATED: 'Hệ thống tạo phiếu', WORK_ORDER_TASK_ADDED: 'Phiếu thêm việc', WORK_ORDER_ACCEPTED: 'Nhân viên nhận việc',
  WORK_ORDER_DECLINED: 'Nhân viên từ chối việc', WORK_ORDER_DONE: 'Phiếu hoàn tất', WORK_ORDER_SUBMITTED: 'Phiếu chờ duyệt',
  WORK_ORDER_REVIEW_REMINDER: 'Nhắc duyệt phiếu', WORK_ORDER_APPROVED: 'Phiếu được duyệt', WORK_ORDER_REJECTED: 'Phiếu bị trả lại',
  COLUMN_OPEN_TOO_LONG: 'Cổng mở quá lâu', COMMAND_ATTENTION: 'Lệnh máy cần xử lý', PLAN_SKIPPED: 'Lịch bảo trì bị bỏ qua', SYSTEM: 'Hệ thống',
}
type WorkOrderPart = Partial<Pick<Notification, 'workOrderCode' | 'workOrderType' | 'workOrderStatus' | 'assigneeName'>>
/**
 * The kind of notification; a work order notice names the kind of work (BE #162): "Phiếu bảo trì hoàn tất",
 * "Được giao việc sự cố" instead of "Phiếu hoàn tất".
 */
export function notificationTypeLabel(notification: Pick<Notification, 'type' | 'alertId' | 'workOrderId'> & WorkOrderPart): string {
  const base = notification.type && NOTIFICATION_TYPE_LABELS[notification.type]
  if (!base) return notification.workOrderId ? 'Phiếu công việc' : notification.alertId ? 'Cảnh báo máy' : 'Thông báo'
  const kind = notification.type?.startsWith('WORK_ORDER_') && notification.workOrderType ? TICKET_TYPE_LABELS[notification.workOrderType]?.toLowerCase() : undefined
  if (!kind) return base
  if (base.startsWith('Phiếu ')) return `Phiếu ${kind} ${base.slice('Phiếu '.length)}`
  return base.endsWith('việc') || base.endsWith('phiếu') ? `${base} ${kind}` : base
}
/** BE #162: the linked work order as it is now: "WO-… · Bảo trì · Đang thực hiện · Lê Văn A" (or "Chưa phân công"). */
export function notificationWorkOrderLine(notification: WorkOrderPart): string | undefined {
  if (!notification.workOrderCode) return undefined
  const parts = [notification.workOrderCode]
  if (notification.workOrderType) parts.push(TICKET_TYPE_LABELS[notification.workOrderType])
  if (notification.workOrderStatus) parts.push(statusMeta('ticket', notification.workOrderStatus).label)
  if (notification.assigneeName && notification.workOrderStatus !== 'OPEN') parts.push(notification.assigneeName)
  return parts.join(' · ')
}
/**
 * A machine alert whose work order nobody has yet: assigning happens on the work order ("Phân công"), not on the alert
 * page, so the click goes straight there (ko, 19/12/2026).
 */
function alertWorkOrderToAssign(notification: Partial<Pick<Notification, 'type' | 'workOrderId'>> & WorkOrderPart): boolean {
  return notification.type === 'ALERT' && !!notification.workOrderId && notification.workOrderStatus === 'OPEN'
}
/** What clicking does; "để giao việc" is dropped once the work order already has someone (BE #162). */
export function notificationHint(notification: Pick<Notification, 'type'> & Partial<Pick<Notification, 'workOrderId'>> & WorkOrderPart): string | undefined {
  if (alertWorkOrderToAssign(notification)) return `Mở phiếu ${notification.workOrderCode ?? ''} để giao việc`.replace('  ', ' ')
  if (notification.type === 'CUSTOMER_REPORT' && notification.workOrderId && notification.workOrderStatus === 'OPEN') return 'Mở phản ánh của khách; giao việc ở phiếu sự cố trong phản ánh'
  const base = notification.type ? NOTIFICATION_ACTION_TEXT[notification.type] : undefined
  if (!base || !notification.assigneeName || notification.workOrderStatus === 'OPEN') return base
  return base.replace(/ để giao (việc|lại)$/, '')
}
/** What clicking does, said on the item for screen readers and as a hint. */
export const NOTIFICATION_ACTION_TEXT: Readonly<Record<NotificationType, string>> = {
  ALERT: 'Mở cảnh báo để giao việc', CUSTOMER_REPORT: 'Mở phản ánh của khách', BATCH_SPOILAGE_SUSPECTED: 'Mở phản ánh của khách',
  REFUND_CANDIDATE: 'Mở trang hoàn tiền, đã chọn sẵn khoản này', LATE_SUCCESS_AFTER_REFUND: 'Mở trang hoàn tiền',
  WORK_ORDER_ASSIGNED: 'Mở phiếu để nhận việc', WORK_ORDER_UNASSIGNED: 'Mở phiếu', WORK_ORDER_UPDATED: 'Mở phiếu',
  WORK_ORDER_CANCELLED: 'Mở phiếu', WORK_ORDER_DUE_SOON: 'Mở phiếu', WORK_ORDER_OVERDUE: 'Mở phiếu', WORK_ORDER_SYSTEM_CREATED: 'Mở phiếu để giao việc',
  WORK_ORDER_TASK_ADDED: 'Mở phiếu', WORK_ORDER_ACCEPTED: 'Mở phiếu', WORK_ORDER_DECLINED: 'Mở phiếu để giao lại', WORK_ORDER_DONE: 'Mở phiếu',
  WORK_ORDER_SUBMITTED: 'Mở phiếu', WORK_ORDER_REVIEW_REMINDER: 'Mở phiếu', WORK_ORDER_APPROVED: 'Mở phiếu', WORK_ORDER_REJECTED: 'Mở phiếu',
  COLUMN_OPEN_TOO_LONG: 'Mở phiếu đang làm', COMMAND_ATTENTION: 'Mở máy để xem lệnh', PLAN_SKIPPED: 'Mở lịch bảo trì', SYSTEM: 'Mở thông báo',
}

/** A page of this web: `/admin/…`, no scheme, no `//`, no backslash (never navigate somewhere a message says). */
export function isAdminPath(path: string | null | undefined): path is string {
  return !!path && /^\/admin(\/|\?|$)/.test(path) && !path.includes('//') && !path.includes('\\') && !/[\s<>"]/.test(path)
}
/**
 * The backend's actionPath (#106) as a page of this web: `/admin/tickets/new?machineId=&alertId=` is the restock sheet
 * of the tickets page, `/admin/maintenance-schedules/{id}` the schedules list; other paths are kept.
 */
export function webPath(path: string): string {
  const [pathname, search = ''] = path.split('?')
  if (pathname === '/admin/tickets/new') {
    const params = new URLSearchParams(search)
    const next = new URLSearchParams({ new: 'restock' })
    for (const key of ['machineId', 'alertId']) { const value = params.get(key); if (value) next.set(key, value) }
    return `/admin/tickets?${next.toString()}`
  }
  if (/^\/admin\/maintenance-schedules\/[^/]+$/.test(pathname)) return '/admin/maintenance-schedules'
  return path
}
/** Where a click goes: the backend's actionPath when it is ours, else the page of its target, else nothing. */
export function notificationTarget(notification: Pick<Notification, 'actionPath' | 'targetType' | 'targetId' | 'alertId' | 'workOrderId'> & Partial<Pick<Notification, 'type'>> & WorkOrderPart): string | undefined {
  if (alertWorkOrderToAssign(notification)) return `/admin/tickets/${encodeURIComponent(notification.workOrderId!)}`
  if (isAdminPath(notification.actionPath)) return webPath(notification.actionPath)
  const id = notification.targetId ? encodeURIComponent(notification.targetId) : undefined
  switch (notification.targetType) {
    case 'ALERT': return id && `/admin/alerts/${id}`
    case 'WORK_ORDER': return id && `/admin/tickets/${id}`
    case 'CUSTOMER_REPORT': return id && `/admin/customer-reports/${id}`
    case 'PAYMENT': return id && `/admin/refunds?paymentId=${id}`
    case 'MACHINE': return id && `/admin/machines/${id}`
    case 'ORDER': return id && `/admin/orders/${id}`
    case 'MAINTENANCE_PLAN': return '/admin/maintenance-schedules'
  }
  if (notification.workOrderId) return `/admin/tickets/${encodeURIComponent(notification.workOrderId)}`
  if (notification.alertId) return `/admin/alerts/${encodeURIComponent(notification.alertId)}`
  return undefined
}

/** Who is reading: `manager` hands out work (WORK_ORDER_MANAGE); `canOpen` tells whether this account may open a page. */
export interface NotificationReader { manager: boolean; canOpen: (path: string) => boolean }
/**
 * What a click does for this reader: the page and the words for it. Someone who only does the work (STAFF) is never sent
 * to a page they may not open: the work order of the notification takes its place, or there is nothing to open.
 */
export function notificationAction(notification: Parameters<typeof notificationTarget>[0] & Parameters<typeof notificationHint>[0], reader: NotificationReader): { target?: string; hint?: string } {
  if (reader.manager) return { target: notificationTarget(notification), hint: notificationHint(notification) }
  // The backend's page for their role; without the type, "an alert nobody took yet" does not turn into assigning it.
  const own = notificationTarget({ ...notification, type: undefined })
  const target = [own, notification.workOrderId ? `/admin/my-work/${encodeURIComponent(notification.workOrderId)}` : undefined].find(path => path && reader.canOpen(path))
  if (!target) return {}
  if (target === '/admin/my-work') return { target, hint: 'Xem việc của tôi' }
  const { type, workOrderStatus } = notification
  if (!/^\/admin\/(my-work|tickets)\//.test(target)) return { target, hint: type && NOTIFICATION_ACTION_TEXT[type] }
  if (type === 'COLUMN_OPEN_TOO_LONG') return { target, hint: NOTIFICATION_ACTION_TEXT[type] }
  return { target, hint: type === 'WORK_ORDER_ASSIGNED' && (!workOrderStatus || workOrderStatus === 'ASSIGNED') ? NOTIFICATION_ACTION_TEXT[type] : 'Mở phiếu' }
}

export function notificationBadge(count: number): string {
  return count > 99 ? '99+' : String(count)
}
/** Accessible name of the bell: starts with the visible word and carries the visible count. */
export function notificationBellLabel(unread: number | undefined): string {
  if (unread === undefined) return 'Thông báo'
  if (unread <= 0) return 'Thông báo: không có thông báo chưa đọc'
  return `Thông báo: ${unread} chưa đọc`
}
/** "vừa xong", "5 phút trước", "3 giờ trước", then the date and time. */
export function notificationTime(createdAt: string | null | undefined, now: number): string {
  const at = createdAt ? Date.parse(createdAt) : NaN
  if (!Number.isFinite(at)) return ''
  const minutes = Math.floor((now - at) / 60_000)
  if (minutes < 1) return 'vừa xong'
  if (minutes < 60) return `${minutes} phút trước`
  if (minutes < 24 * 60) return `${Math.floor(minutes / 60)} giờ trước`
  return formatDateTime(createdAt)
}
/** Polite announcement when the unread count went up between two polls. */
export function unreadAnnouncement(previous: number | undefined, next: number): string {
  if (previous === undefined || next <= previous) return ''
  const added = next - previous
  return added === 1 ? 'Có 1 thông báo mới.' : `Có ${added} thông báo mới.`
}

// ---- "Thông báo" page (every notification of the caller, paged, with filters in the URL)

export const NOTIFICATIONS_PATH = '/admin/notifications'
export const NOTIFICATION_TYPES = Object.keys(NOTIFICATION_TYPE_LABELS) as NotificationType[]
/** What the backend sends to someone who does the work (WorkOrderNotifier, critical alerts of their machines, their commands). */
export const STAFF_NOTIFICATION_TYPES: readonly NotificationType[] = [
  'WORK_ORDER_ASSIGNED', 'WORK_ORDER_UPDATED', 'WORK_ORDER_TASK_ADDED', 'WORK_ORDER_DUE_SOON', 'WORK_ORDER_OVERDUE', 'WORK_ORDER_UNASSIGNED',
  'WORK_ORDER_CANCELLED', 'COLUMN_OPEN_TOO_LONG', 'COMMAND_ATTENTION', 'ALERT',
]
export const NOTIFICATION_FILTER_KEYS = ['unread', 'type'] as const
/** No sort: the list is always by time, newest first (the order of the API). */
export interface NotificationFilters { unread: boolean; type: NotificationType | ''; page: number }

/** Filters of the page from the URL; an unknown type is dropped (the API would answer 400). */
export function readNotificationFilters(params: URLSearchParams): NotificationFilters {
  const type = params.get('type') ?? ''
  const page = Number(params.get('page') ?? '')
  return {
    unread: params.get('unread') === 'true',
    type: NOTIFICATION_TYPES.includes(type as NotificationType) ? type as NotificationType : '',
    page: Number.isSafeInteger(page) && page > 0 ? page : 0,
  }
}
/** Query of GET /notifications/me for the page: only what is in effect (type: draft, BE spec 9f). */
export function notificationListQuery(filters: NotificationFilters, size: number): NotificationQuery {
  return {
    page: filters.page, size,
    ...(filters.unread ? { unreadOnly: true } : {}),
    ...(filters.type ? { type: filters.type } : {}),
  }
}
