// Đợt 2 (ĐX-8): rules of the notification bell, without React, unit-tested in tests/notifications.test.mjs. Each
// notification carries its target page (actionPath, computed by the backend for the recipient's role); the FE only
// checks that it is a page of this web and otherwise falls back to the page of its target.
import type { Notification, NotificationQuery, NotificationType } from '../api/resources.ts'
import { formatDateTime } from '../lib/format.ts'
import { parseSort, sortParam } from '../lib/table-query.ts'
import type { SortRule, SortState } from '../lib/table-query.ts'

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
export function notificationTypeLabel(notification: Pick<Notification, 'type' | 'alertId' | 'workOrderId'>): string {
  if (notification.type && NOTIFICATION_TYPE_LABELS[notification.type]) return NOTIFICATION_TYPE_LABELS[notification.type]
  return notification.workOrderId ? 'Phiếu công việc' : notification.alertId ? 'Cảnh báo máy' : 'Thông báo'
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
/** Where a click goes: the backend's actionPath when it is ours, else the page of its target, else nothing. */
export function notificationTarget(notification: Pick<Notification, 'actionPath' | 'targetType' | 'targetId' | 'alertId' | 'workOrderId'>): string | undefined {
  if (isAdminPath(notification.actionPath)) return notification.actionPath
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
export const NOTIFICATION_FILTER_KEYS = ['unread', 'type'] as const
/** Newest first by default; by severity (Nghiêm trọng first, newest first within one) only when its column is clicked. */
export const NOTIFICATION_SORT_RULE: SortRule = { fields: ['createdAt', 'severity'], fallback: 'createdAt,desc' }
export interface NotificationFilters { unread: boolean; type: NotificationType | ''; sort: SortState; page: number }

/** Filters of the page from the URL; an unknown type is dropped (the API would answer 400). */
export function readNotificationFilters(params: URLSearchParams): NotificationFilters {
  const type = params.get('type') ?? ''
  const page = Number(params.get('page') ?? '')
  return {
    unread: params.get('unread') === 'true',
    type: NOTIFICATION_TYPES.includes(type as NotificationType) ? type as NotificationType : '',
    sort: parseSort(params.get('sort'), NOTIFICATION_SORT_RULE),
    page: Number.isSafeInteger(page) && page > 0 ? page : 0,
  }
}
/** Query of GET /notifications/me for the page: only what is in effect (type and sort: draft, BE spec 9f). */
export function notificationListQuery(filters: NotificationFilters, size: number): NotificationQuery {
  const sort = sortParam(filters.sort, NOTIFICATION_SORT_RULE)
  return {
    page: filters.page, size,
    ...(sort ? { sort } : {}),
    ...(filters.unread ? { unreadOnly: true } : {}),
    ...(filters.type ? { type: filters.type } : {}),
  }
}
