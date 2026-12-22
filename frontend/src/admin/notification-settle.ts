// ko, 20/12/2026: a notification that asks for work goes away by itself once that work is finished. The backend never
// marks one read, so the bell does it: the unread ones whose work order is over are marked read (they stay under "Tất cả").
import type { Alert, Notification, NotificationQuery, NotificationType } from '../api/resources.ts'

/** Notices about doing a work order: pointless once it is Hoàn tất or Đã hủy. */
const WORK_TYPES: readonly NotificationType[] = [
  'WORK_ORDER_ASSIGNED', 'WORK_ORDER_UNASSIGNED', 'WORK_ORDER_UPDATED', 'WORK_ORDER_DUE_SOON', 'WORK_ORDER_OVERDUE', 'WORK_ORDER_SYSTEM_CREATED',
  'WORK_ORDER_TASK_ADDED', 'WORK_ORDER_ACCEPTED', 'WORK_ORDER_DECLINED', 'WORK_ORDER_SUBMITTED', 'WORK_ORDER_REVIEW_REMINDER', 'WORK_ORDER_REJECTED',
  'COLUMN_OPEN_TOO_LONG',
]
type Row = Pick<Notification, 'type' | 'workOrderStatus'>
/**
 * True when the work is over. Results ("Phiếu hoàn tất", "Phiếu bị hủy") and what is handled elsewhere (refunds,
 * customer reports, machine commands) stay until read.
 */
export function workIsOver(row: Row): boolean {
  return !!row.type && WORK_TYPES.includes(row.type) && (row.workOrderStatus === 'DONE' || row.workOrderStatus === 'CANCELLED')
}
/** A machine alert whose work order is done: over only if the alert is resolved too (check-out may leave it open). */
export function alertMayBeOver(row: Row & Pick<Notification, 'alertId'>): boolean {
  return row.type === 'ALERT' && !!row.alertId && row.workOrderStatus === 'DONE'
}

export interface SettleApi {
  mine: (query: NotificationQuery, signal?: AbortSignal) => Promise<{ content: Notification[] }>
  read: (id: string) => Promise<{ marked: number }>
  alert: (id: string, signal?: AbortSignal) => Promise<Pick<Alert, 'status'>>
}
/** Newest unread ones looked at in one round; older ones come up in the next rounds. */
export const SETTLE_PAGE_SIZE = 100
/** Marks read the unread notifications whose work is over; how many were marked. Never throws: the bell works without it. */
export async function settleNotifications(api: SettleApi, signal?: AbortSignal): Promise<number> {
  try {
    const { content } = await api.mine({ unreadOnly: true, page: 0, size: SETTLE_PAGE_SIZE }, signal)
    const alertIds = [...new Set(content.filter(alertMayBeOver).map(row => row.alertId!))]
    const alerts = await Promise.allSettled(alertIds.map(id => api.alert(id, signal)))
    const resolved = new Set(alertIds.filter((_, index) => { const result = alerts[index]; return result.status === 'fulfilled' && result.value.status === 'RESOLVED' }))
    if (signal?.aborted) return 0
    const over = content.filter(row => row.id && (workIsOver(row) || (alertMayBeOver(row) && resolved.has(row.alertId!))))
    const marks = await Promise.allSettled(over.map(row => api.read(row.id!)))
    return marks.reduce((sum, mark) => sum + (mark.status === 'fulfilled' ? mark.value.marked : 0), 0)
  } catch {
    return 0
  }
}
