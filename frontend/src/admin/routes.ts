// Management web routes. Each route and nav item names the permission it needs; who holds which permission is
// decided only in permissions.ts. Pure data so it can be unit-tested; the backend still enforces every call.
import type { Role } from '../api/session.ts'
import { appPath } from '../lib/area.ts'
import { can, rolesWith, worksOnSite } from './permissions.ts'
import type { Permission, Subject } from './permissions.ts'

export type PageKey =
  | 'overview' | 'users' | 'products' | 'machines' | 'machine-detail' | 'batches' | 'inventory' | 'inventory-batches' | 'inventory-history'
  | 'orders' | 'order-detail' | 'payments' | 'payment-detail' | 'webhook-logs' | 'webhook-log-detail'
  | 'alerts' | 'alert-detail' | 'tickets' | 'ticket-detail' | 'ticket-restock' | 'ticket-work' | 'maintenance-schedules' | 'refunds'
  | 'revenue-report' | 'customer-reports' | 'customer-report-detail' | 'my-work' | 'audit-logs' | 'notifications'

/** `roles` lists the roles that hold `permission` today (derived, for display and older callers). */
export interface RouteMatch { page: PageKey; id?: string; permission: Permission; roles: readonly Role[] }

/**
 * Đợt 4: Admin coordination screens that field work (STAFF) does not open at all, even by link: orders. STAFF still
 * holds ORDER_READ because the work order screens read the stuck orders. X4 (decided 2026-12-15): Tồn kho is open to
 * STAFF again, read-only and only on the machines of their open work orders (InventoryPage, useOnSiteMachines).
 * Alerts and customer reports are closed to STAFF by permission (they no longer hold ALERT_READ / CUSTOMER_REPORT_READ).
 */
const NOT_ON_SITE: ReadonlySet<PageKey> = new Set(['orders', 'order-detail'])

const ROUTES: { pattern: RegExp; page: PageKey; permission: Permission }[] = [
  // Việc của tôi: work orders assigned to the caller, jammed and expired boxes on their machines. STAFF home; an ADMIN
  // has it too for the jobs they take themselves ("Tự làm", ĐX-1).
  { pattern: /^\/admin\/my-work$/, page: 'my-work', permission: 'WORK_ORDER_READ_ASSIGNED' },
  // Backend #106: a Staff notification opens /admin/my-work/{workOrderId}, the work order's detail page.
  { pattern: /^\/admin\/my-work\/([^/]+)$/, page: 'ticket-detail', permission: 'WORK_ORDER_READ_ASSIGNED' },
  // O1 (FE 6.5 + 9.2): GET /dashboard/overview of backend #76, DASHBOARD_READ (ADMIN only since Đợt 4).
  { pattern: /^\/admin\/overview$/, page: 'overview', permission: 'DASHBOARD_READ' },
  { pattern: /^\/admin\/users$/, page: 'users', permission: 'USER_READ' },
  // A4 audit log (GET /audit-logs), AUDIT_LOG_READ (ADMIN).
  { pattern: /^\/admin\/audit-logs$/, page: 'audit-logs', permission: 'AUDIT_LOG_READ' },
  { pattern: /^\/admin\/products$/, page: 'products', permission: 'PRODUCT_READ' },
  { pattern: /^\/admin\/machines$/, page: 'machines', permission: 'MACHINE_READ' },
  { pattern: /^\/admin\/machines\/([^/]+)$/, page: 'machine-detail', permission: 'MACHINE_READ' },
  { pattern: /^\/admin\/batches$/, page: 'batches', permission: 'BATCH_READ' },
  { pattern: /^\/admin\/inventory$/, page: 'inventory', permission: 'INVENTORY_READ' },
  { pattern: /^\/admin\/inventory\/batches$/, page: 'inventory-batches', permission: 'INVENTORY_READ' },
  { pattern: /^\/admin\/inventory\/history$/, page: 'inventory-history', permission: 'INVENTORY_READ' },
  { pattern: /^\/admin\/alerts$/, page: 'alerts', permission: 'ALERT_READ' },
  // Every notification of the caller (the bell shows the newest). STAFF has it too (ko 24/12/2026): the API answers any
  // account with its own; this permission is the one ADMIN and STAFF share.
  { pattern: /^\/admin\/notifications$/, page: 'notifications', permission: 'WORK_ORDER_READ_ASSIGNED' },
  { pattern: /^\/admin\/alerts\/([^/]+)$/, page: 'alert-detail', permission: 'ALERT_READ' },
  // O3 (FE 7.1): /work-orders of api.yaml (backend #66); without WORK_ORDER_READ_ALL only the caller's own work orders.
  { pattern: /^\/admin\/tickets$/, page: 'tickets', permission: 'WORK_ORDER_READ_ASSIGNED' },
  { pattern: /^\/admin\/tickets\/([^/]+)$/, page: 'ticket-detail', permission: 'WORK_ORDER_READ_ASSIGNED' },
  // O4 (FE 7.2): carrying out a RESTOCK ticket on a phone; the server only discloses the ticket to its assignee/admins.
  { pattern: /^\/admin\/tickets\/([^/]+)\/restock$/, page: 'ticket-restock', permission: 'WORK_ORDER_READ_ASSIGNED' },
  // ko 19/12/2026: a MAINTENANCE / INCIDENT ticket carried out in the same four steps as a restock.
  { pattern: /^\/admin\/tickets\/([^/]+)\/work$/, page: 'ticket-work', permission: 'WORK_ORDER_READ_ASSIGNED' },
  // Customer reports (backend #74): STAFF only sees the reports of their own work orders (server-side, 404 otherwise).
  { pattern: /^\/admin\/customer-reports$/, page: 'customer-reports', permission: 'CUSTOMER_REPORT_READ' },
  { pattern: /^\/admin\/customer-reports\/([^/]+)$/, page: 'customer-report-detail', permission: 'CUSTOMER_REPORT_READ' },
  // O5 (FE 7.3): /maintenance-plans of api.yaml (backend #70); changes need MAINTENANCE_PLAN_MANAGE.
  { pattern: /^\/admin\/maintenance-schedules$/, page: 'maintenance-schedules', permission: 'MAINTENANCE_PLAN_READ' },
  { pattern: /^\/admin\/orders$/, page: 'orders', permission: 'ORDER_READ' },
  { pattern: /^\/admin\/orders\/([^/]+)$/, page: 'order-detail', permission: 'ORDER_READ' },
  { pattern: /^\/admin\/payments$/, page: 'payments', permission: 'PAYMENT_READ' },
  { pattern: /^\/admin\/payments\/([^/]+)$/, page: 'payment-detail', permission: 'PAYMENT_READ' },
  // T3 / W-12 (FE 8.1): refunds of backend #72, REFUND_READ (ADMIN only); recording needs PAYMENT_REFUND.
  { pattern: /^\/admin\/refunds$/, page: 'refunds', permission: 'REFUND_READ' },
  { pattern: /^\/admin\/webhook-logs$/, page: 'webhook-logs', permission: 'PAYMENT_WEBHOOK_LOG_READ' },
  { pattern: /^\/admin\/webhook-logs\/([^/]+)$/, page: 'webhook-log-detail', permission: 'PAYMENT_WEBHOOK_LOG_READ' },
  // R1 (FE 9.1): sales reports of backend #76, REPORT_SALES_READ (ADMIN); exporting needs REPORT_EXPORT.
  { pattern: /^\/admin\/reports\/revenue$/, page: 'revenue-report', permission: 'REPORT_SALES_READ' },
]

export function matchRoute(pathname: string): RouteMatch | undefined {
  // `/staff/...` is how staff see the same screens in the address bar.
  const path = appPath(pathname.replace(/\/+$/, '') || '/')
  for (const route of ROUTES) {
    const match = route.pattern.exec(path)
    if (match) return { page: route.page, id: match[1] ? decodeURIComponent(match[1]) : undefined, permission: route.permission, roles: rolesWith(route.permission) }
  }
  return undefined
}

/**
 * Menu groups, by what the admin is doing (UX: group by task, most used first, at most 5 items a group):
 * keep an eye on things, run the work, look after machines and goods, follow the money, run the system.
 */
export type NavGroup = 'Theo dõi' | 'Công việc' | 'Máy & hàng hóa' | 'Bán hàng' | 'Hệ thống'
export interface NavItem {
  to: string; label: string; group: NavGroup; permission: Permission; match: PageKey[]
  /** Đợt 4: in the menu of someone doing field work (STAFF); the other items are the Admin's coordination screens. */
  onSite?: boolean
}

export const NAV: NavItem[] = [
  // Theo dõi: what needs attention now. First item: the landing screen of everyone holding DASHBOARD_READ (homeFor).
  { to: '/admin/overview', label: 'Tổng quan', group: 'Theo dõi', permission: 'DASHBOARD_READ', match: ['overview'] },
  { to: '/admin/notifications', label: 'Thông báo', group: 'Theo dõi', permission: 'WORK_ORDER_READ_ASSIGNED', match: ['notifications'], onSite: true },
  // ALERT_READ of api.yaml (backend #58, V17).
  { to: '/admin/alerts', label: 'Cảnh báo', group: 'Theo dõi', permission: 'ALERT_READ', match: ['alerts', 'alert-detail'] },
  // Customer reports of backend #74 (ADMIN all, STAFF those of their work orders).
  { to: '/admin/customer-reports', label: 'Phản ánh của khách', group: 'Theo dõi', permission: 'CUSTOMER_REPORT_READ', match: ['customer-reports', 'customer-report-detail'] },
  // Công việc: the work orders. STAFF home (homeFor): the work orders assigned to the caller and what to do at their machines.
  { to: '/admin/my-work', label: 'Việc của tôi', group: 'Công việc', permission: 'WORK_ORDER_READ_ASSIGNED', match: ['my-work'], onSite: true },
  // Work orders of backend #66.
  { to: '/admin/tickets', label: 'Phiếu công việc', group: 'Công việc', permission: 'WORK_ORDER_READ_ASSIGNED', match: ['tickets', 'ticket-detail', 'ticket-restock', 'ticket-work'], onSite: true },
  // Maintenance plans of backend #70.
  { to: '/admin/maintenance-schedules', label: 'Lịch bảo trì', group: 'Công việc', permission: 'MAINTENANCE_PLAN_READ', match: ['maintenance-schedules'], onSite: true },
  // Máy & hàng hóa, in the order of the flow: create the product, then its batch, see the stock, load the machines.
  { to: '/admin/products', label: 'Sản phẩm', group: 'Máy & hàng hóa', permission: 'PRODUCT_READ', match: ['products'], onSite: true },
  { to: '/admin/batches', label: 'Lô hàng', group: 'Máy & hàng hóa', permission: 'BATCH_READ', match: ['batches'], onSite: true },
  { to: '/admin/inventory', label: 'Tồn kho', group: 'Máy & hàng hóa', permission: 'INVENTORY_READ', match: ['inventory', 'inventory-batches', 'inventory-history'], onSite: true },
  { to: '/admin/machines', label: 'Máy bán hàng', group: 'Máy & hàng hóa', permission: 'MACHINE_READ', match: ['machines', 'machine-detail'], onSite: true },
  // Bán hàng: orders and money.
  { to: '/admin/orders', label: 'Đơn hàng', group: 'Bán hàng', permission: 'ORDER_READ', match: ['orders', 'order-detail'] },
  { to: '/admin/payments', label: 'Thanh toán', group: 'Bán hàng', permission: 'PAYMENT_READ', match: ['payments', 'payment-detail'] },
  // Refunds of backend #72, ADMIN only.
  { to: '/admin/refunds', label: 'Hoàn tiền', group: 'Bán hàng', permission: 'REFUND_READ', match: ['refunds'] },
  // Sales reports of backend #76, ADMIN only.
  { to: '/admin/reports/revenue', label: 'Báo cáo doanh thu', group: 'Bán hàng', permission: 'REPORT_SALES_READ', match: ['revenue-report'] },
  // Hệ thống: accounts and technical logs (the payment gateway's raw calls included).
  { to: '/admin/users', label: 'Tài khoản', group: 'Hệ thống', permission: 'USER_READ', match: ['users'] },
  { to: '/admin/audit-logs', label: 'Nhật ký thao tác', group: 'Hệ thống', permission: 'AUDIT_LOG_READ', match: ['audit-logs'] },
  { to: '/admin/webhook-logs', label: 'Webhook thanh toán', group: 'Hệ thống', permission: 'PAYMENT_WEBHOOK_LOG_READ', match: ['webhook-logs', 'webhook-log-detail'] },
]

/** Breadcrumb trail for a route: group, section (linked) and, on detail screens, the record level. */
export function breadcrumbFor(route: RouteMatch | undefined): { label: string; to?: string }[] {
  if (!route) return []
  const item = NAV.find(entry => entry.match.includes(route.page))
  if (!item) return []
  const detail = route.page === 'inventory-history' ? 'Lịch sử' : route.page === 'inventory-batches' ? 'Kho lô hàng' : route.page === 'ticket-restock' ? 'Thực hiện nạp hàng' : route.page === 'ticket-work' ? 'Thực hiện phiếu' : route.id ? 'Chi tiết' : undefined
  return [{ label: item.group }, { label: item.label, to: detail ? item.to : undefined }, ...(detail ? [{ label: detail }] : [])]
}

/** Whether the user's roles include one of `required` (kept for older callers; prefer `canOpen`). */
export function canAccess(userRoles: readonly Role[], required: readonly Role[]): boolean {
  return required.some(role => userRoles.includes(role))
}
/** Route guard: decided before the screen mounts, so a forbidden screen never calls the API. */
export function canOpen(subject: Subject | readonly Role[], route: Pick<RouteMatch, 'permission'> & { page?: PageKey }): boolean {
  if (route.page && NOT_ON_SITE.has(route.page) && worksOnSite(subject)) return false
  return can(subject, route.permission)
}
/** Whether a link to `path` should be shown: it has a route and this account may open it. */
export function canOpenPath(subject: Subject | readonly Role[], path: string): boolean {
  const route = matchRoute(new URL(path, 'https://web.invalid').pathname)
  return !!route && canOpen(subject, route)
}
export function navFor(subject: Subject | readonly Role[]): NavItem[] {
  const allowed = NAV.filter(item => can(subject, item.permission))
  // Đợt 4: field work (STAFF) only has its own screens in the menu.
  return worksOnSite(subject) ? allowed.filter(item => item.onSite) : allowed
}
/**
 * Where to go after signing in: back to `next` (already checked by safeNext) when this account may open it, otherwise
 * the account's own first screen. Someone else's expired session must not drop a STAFF account on a 403 page.
 * Paths without a route (/admin, /staff, unknown screens) are kept: AdminApp redirects or explains them.
 */
export function landingFor(subject: Subject | readonly Role[], next: string | null): string {
  if (!next) return homeFor(subject)
  const route = matchRoute(new URL(next, 'https://web.invalid').pathname)
  return route && !canOpen(subject, route) ? homeFor(subject) : next
}
/** Landing route after login or when visiting /admin. */
export function homeFor(subject: Subject | readonly Role[]): string {
  // Someone doing field work (STAFF) starts on their tasks; everyone else on the first screen of their menu.
  if (worksOnSite(subject) && can(subject, 'WORK_ORDER_READ_ASSIGNED')) return '/admin/my-work'
  return navFor(subject)[0]?.to ?? '/login'
}
