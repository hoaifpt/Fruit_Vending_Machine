// A4 Nhật ký thao tác: the backend audit log (GET /api/v1/audit-logs, AUDIT_LOG_READ, ADMIN). Read only, newest first,
// filtered and paged on the server (action and entityType exact, entityId / userId UUID, from inclusive / to exclusive).
// The services write the rows (who changed what, before / after); the labels below cover the actions and record kinds
// the backend writes today, and an unknown one is shown by its code.
import type { AuditLog } from '../api/resources.ts'
import { dateRangeToInstants } from '../lib/format.ts'
import { uuidParam } from '../lib/table-query.ts'
import { customerReportPath } from './customer-reports.ts'
import { alertPath, machinePath, workOrderPath } from './alerts.ts'
import { SCHEDULES_PATH } from './maintenance-schedules.ts'
import { paymentPath } from './order-detail.ts'

export const AUDIT_LOGS_PATH = '/admin/audit-logs'
export const AUDIT_FILTER_KEYS = ['action', 'entityType', 'entityId', 'userId', 'from', 'to'] as const

/** Actions written by the backend (audit_logs.action), in Vietnamese. */
export const AUDIT_ACTION_LABELS: Readonly<Record<string, string>> = {
  ROLE_PERMISSIONS_CHANGED: 'Đổi quyền của vai trò',
  // BE #141, #143 (16/12/2026): a user changed their password, or set a new one from the reset link.
  PASSWORD_CHANGED: 'Đổi mật khẩu',
  PASSWORD_RESET: 'Đặt lại mật khẩu qua email',
  // BE #155, #160 (19/12/2026): sign-in events, sessions ended by the server, and a reset by an administrator.
  LOGIN: 'Đăng nhập',
  LOGIN_FAILED: 'Đăng nhập sai',
  LOGOUT: 'Đăng xuất',
  SESSION_REVOKED: 'Phiên đăng nhập bị hủy',
  USER_PASSWORD_RESET: 'Quản trị viên đặt lại mật khẩu',
  // BE #137 (15/12/2026): products, batches, work orders, column tasks, restock lines and alerts.
  PRODUCT_CREATED: 'Tạo sản phẩm',
  PRODUCT_UPDATED: 'Sửa sản phẩm',
  PRODUCT_STATUS_CHANGED: 'Đổi trạng thái bán của sản phẩm',
  BATCH_CREATED: 'Tạo lô hàng',
  BATCH_SALE_BLOCKED: 'Tạm ngừng bán lô hàng',
  BATCH_SALE_UNBLOCKED: 'Mở bán lại lô hàng',
  MACHINE_ACTIVATED_AUTO: 'Máy tự trở lại Hoạt động',
  INVENTORY_SETTINGS_UPDATED: 'Đổi ngưỡng sắp hết hàng',
  WORK_ORDER_CREATED: 'Tạo phiếu công việc',
  WORK_ORDER_UPDATED: 'Sửa phiếu công việc',
  WORK_ORDER_ASSIGNED: 'Giao phiếu công việc',
  WORK_ORDER_UNASSIGNED: 'Bỏ giao phiếu công việc',
  WORK_ORDER_ACCEPTED: 'Nhận phiếu công việc',
  WORK_ORDER_DECLINED: 'Từ chối phiếu công việc',
  WORK_ORDER_CHECKED_IN: 'Check-in tại máy',
  WORK_ORDER_CHECKED_OUT: 'Check-out khỏi máy',
  WORK_ORDER_CANCELLED: 'Hủy phiếu công việc',
  WORK_ORDER_ALERT_LINKED: 'Gắn cảnh báo vào phiếu',
  WORK_ORDER_ALERT_UNLINKED: 'Gỡ cảnh báo khỏi phiếu',
  WORK_ORDER_TASK_ADDED: 'Thêm việc theo ngăn',
  WORK_ORDER_TASK_UPDATED: 'Sửa việc theo ngăn',
  WORK_ORDER_TASK_DELETED: 'Bỏ việc theo ngăn khỏi phiếu',
  WORK_ORDER_TASK_DONE: 'Xong việc theo ngăn',
  WORK_ORDER_TASK_SKIPPED: 'Bỏ qua việc theo ngăn',
  WORK_ORDER_TASK_REOPENED: 'Mở lại việc theo ngăn',
  WORK_ORDER_TASK_INSPECTED: 'Kiểm tra hộp của việc theo ngăn',
  WORK_ORDER_TASK_RESULT: 'Nhập kết quả việc theo ngăn',
  RESTOCK_LINE_ADDED: 'Thêm dòng nạp hàng',
  RESTOCK_LINE_UPDATED: 'Sửa dòng nạp hàng',
  RESTOCK_LINE_DELETED: 'Bỏ dòng nạp hàng',
  ALERT_ACKNOWLEDGED: 'Tiếp nhận cảnh báo',
  ALERT_RESOLVED: 'Đóng cảnh báo',
  CUSTOMER_REPORT_FOLLOW_UP: 'Theo dõi tiếp phản ánh của khách',
  MACHINE_MAINTENANCE_AUTO: 'Máy tự chuyển sang Bảo trì',
  MACHINE_COLUMNS_DEACTIVATED_AUTO: 'Tự tắt ngăn máy chưa hỗ trợ',
  MACHINE_MQTT_ACCOUNT_CREATED: 'Tạo tài khoản MQTT của máy',
  MACHINE_MQTT_PASSWORD_RESET: 'Đặt lại mật khẩu MQTT của máy',
  MACHINE_MQTT_ACCOUNT_DELETED: 'Xóa tài khoản MQTT của máy',
  MACHINE_IMAGE_UPDATED: 'Cập nhật ảnh máy',
  MACHINE_IMAGE_REMOVED: 'Gỡ ảnh máy',
  MACHINE_REPORT_TOKEN_ROTATED: 'Đổi mã QR phản ánh của máy',
  PRODUCT_IMAGE_UPDATED: 'Cập nhật ảnh sản phẩm',
  PRODUCT_IMAGE_REMOVED: 'Gỡ ảnh sản phẩm',
  KIOSK_PAIRING_CODE_CREATED: 'Tạo mã ghép kiosk',
  KIOSK_PAIRING_CODE_CANCELLED: 'Hủy mã ghép kiosk',
  KIOSK_PAIRED: 'Ghép kiosk với máy',
  MAINTENANCE_COMMAND_RECONCILED: 'Đối soát lệnh bảo trì',
  MAINTENANCE_PLAN_CREATED: 'Tạo lịch bảo trì',
  MAINTENANCE_PLAN_UPDATED: 'Sửa lịch bảo trì',
  MAINTENANCE_PLAN_ACTIVATED: 'Bật lịch bảo trì',
  MAINTENANCE_PLAN_DEACTIVATED: 'Tắt lịch bảo trì',
  MAINTENANCE_PLAN_CHECKLIST_UPDATED: 'Sửa checklist mẫu của lịch',
  MAINTENANCE_PLAN_TASKS_UPDATED: 'Sửa việc theo cột mẫu của lịch',
  PAYMENT_REFUNDED: 'Ghi nhận hoàn tiền',
  PAYMENT_AMOUNT_MISMATCH: 'Thanh toán lệch số tiền',
  PAYMENT_DUPLICATE: 'Thanh toán trùng',
  PAYMENT_LATE: 'Thanh toán đến muộn',
  PAYMENT_TRANSACTION_CONFLICT: 'Mã giao dịch thanh toán bị trùng',
  DISPENSE_SUCCESS_AFTER_REFUND: 'Nhả hàng thành công sau khi đã hoàn tiền',
  DISPENSE_LATE_RESULT_CONFLICT: 'Kết quả nhả hàng đến muộn, mâu thuẫn',
  PRICING_NEAR_EXPIRY_UPDATED: 'Đổi giảm giá hộp hết hạn trong ngày',
  REPORT_EXPORTED: 'Xuất báo cáo doanh thu',
  CUSTOMER_REPORT_REVIEWED: 'Tiếp nhận phản ánh của khách',
  CUSTOMER_REPORT_RESOLVED: 'Giải quyết phản ánh của khách',
  CUSTOMER_REPORT_REJECTED: 'Từ chối phản ánh của khách',
}

/** Kinds of record (audit_logs.entity_type) as the backend spells them, in Vietnamese. */
export const AUDIT_ENTITY_LABELS: Readonly<Record<string, string>> = {
  Role: 'Vai trò', Machine: 'Máy', Product: 'Sản phẩm', Payment: 'Thanh toán', DispenseCommand: 'Lệnh nhả hàng',
  MaintenanceCommand: 'Lệnh bảo trì', MAINTENANCE_PLAN: 'Lịch bảo trì', PRICING_SETTINGS: 'Cài đặt giảm giá',
  SalesReport: 'Báo cáo doanh thu', CustomerReport: 'Phản ánh của khách',
  ProductBatch: 'Lô hàng', WorkOrder: 'Phiếu công việc', WorkOrderTask: 'Việc theo ngăn', RestockLine: 'Dòng nạp hàng',
  Alert: 'Cảnh báo', INVENTORY_SETTINGS: 'Cài đặt tồn kho', User: 'Tài khoản',
}

export const auditActionLabel = (action: string | undefined) => (action && AUDIT_ACTION_LABELS[action]) || action || '—'
export const auditEntityLabel = (type: string | undefined) => (type && AUDIT_ENTITY_LABELS[type]) || type || '—'
/** "Hệ thống" for a change no user made (userId null, actor "system"), else the email. */
export const auditActorText = (log: Pick<AuditLog, 'userId' | 'userEmail' | 'actor'>) => (log.userId ? log.userEmail || log.actor : 'Hệ thống')

/** Options of a select: the known values, plus the current one when the URL holds a value outside them. */
export function auditOptions(labels: Readonly<Record<string, string>>, current: string): { value: string; label: string }[] {
  const options = Object.entries(labels).map(([value, label]) => ({ value, label })).sort((a, b) => a.label.localeCompare(b.label, 'vi'))
  return current && !labels[current] ? [{ value: current, label: current }, ...options] : options
}

export interface AuditFilters { action: string; entityType: string; entityId: string; userId: string; from: string; to: string; page: number }

const DATE = /^\d{4}-\d{2}-\d{2}$/
const CODE = /^[A-Za-z_]{1,100}$/

/** Filters from the URL, cleaned: junk is dropped instead of being sent (the server would answer 400). */
export function readAuditFilters(params: URLSearchParams): AuditFilters {
  const code = (key: string) => { const value = (params.get(key) ?? '').trim(); return CODE.test(value) ? value : '' }
  const date = (key: string) => { const value = params.get(key) ?? ''; return DATE.test(value) ? value : '' }
  const page = Number(params.get('page') ?? '')
  return {
    action: code('action'), entityType: code('entityType'),
    entityId: uuidParam((params.get('entityId') ?? '').trim()), userId: uuidParam((params.get('userId') ?? '').trim()),
    from: date('from'), to: date('to'),
    page: Number.isSafeInteger(page) && page > 0 ? page : 0,
  }
}

/** Query of GET /audit-logs: only the contract's parameters; days are Vietnam days, `to` exclusive (end of the day). */
export function auditListQuery(filters: AuditFilters, size: number) {
  const range = dateRangeToInstants(filters.from, filters.to)
  return {
    page: filters.page, size,
    action: filters.action || undefined, entityType: filters.entityType || undefined,
    entityId: filters.entityId || undefined, userId: filters.userId || undefined,
    from: range.from, to: range.to,
  }
}

/** Day range check before asking the server (to must be after from). */
export function auditRangeProblem(filters: Pick<AuditFilters, 'from' | 'to'>): string {
  return filters.from && filters.to && filters.to < filters.from ? '“Đến ngày” phải bằng hoặc sau “Từ ngày”.' : ''
}

/** The screen of the changed record, when the FE has one. */
export function auditEntityPath(log: Pick<AuditLog, 'entityType' | 'entityId'>): string | undefined {
  if (!log.entityId) return undefined
  switch (log.entityType) {
    case 'Machine': return machinePath(log.entityId)
    case 'Payment': return paymentPath(log.entityId)
    case 'CustomerReport': return customerReportPath(log.entityId)
    case 'MAINTENANCE_PLAN': return SCHEDULES_PATH
    case 'Role': return '/admin/roles'
    case 'Product': return '/admin/products'
    case 'ProductBatch': return '/admin/batches'
    case 'WorkOrder': return workOrderPath(log.entityId) || undefined
    case 'Alert': return alertPath(log.entityId)
    default: return undefined
  }
}

/** A recorded state as indented JSON text (escaped by React), or null when nothing was recorded. */
export function auditValueText(value: unknown): string | null {
  if (value === null || value === undefined) return null
  if (typeof value === 'string') return value
  try { return JSON.stringify(value, null, 2) } catch { return null }
}

/** Top-level keys whose value differs between before and after (what the row changed), in a stable order. */
export function auditChangedKeys(oldValue: unknown, newValue: unknown): string[] {
  const object = (value: unknown) => (value && typeof value === 'object' && !Array.isArray(value) ? value as Record<string, unknown> : {})
  const before = object(oldValue)
  const after = object(newValue)
  return [...new Set([...Object.keys(before), ...Object.keys(after)])]
    .filter(key => JSON.stringify(before[key]) !== JSON.stringify(after[key]))
}
