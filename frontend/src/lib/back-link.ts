// Where a page's back link goes and what it says. Within the app it returns one step to the screen the user came from
// (a report opened from an order goes back to that order); opened directly (new tab, shared link) it goes to the list.

/** What a screen is, by the first segment after /admin, for "← <screen>". */
const SCREENS: Readonly<Record<string, [list: string, item: string]>> = {
  overview: ['Tổng quan', 'Tổng quan'],
  notifications: ['Thông báo', 'Thông báo'],
  alerts: ['Danh sách cảnh báo', 'Cảnh báo'],
  'customer-reports': ['Danh sách phản ánh', 'Phản ánh'],
  'my-work': ['Việc của tôi', 'Việc của tôi'],
  tickets: ['Danh sách phiếu công việc', 'Phiếu công việc'],
  'maintenance-schedules': ['Lịch bảo trì', 'Lịch bảo trì'],
  products: ['Sản phẩm', 'Sản phẩm'],
  batches: ['Lô hàng', 'Lô hàng'],
  inventory: ['Tồn kho', 'Tồn kho'],
  machines: ['Danh sách máy', 'Máy'],
  orders: ['Danh sách đơn hàng', 'Đơn hàng'],
  payments: ['Danh sách thanh toán', 'Thanh toán'],
  refunds: ['Hoàn tiền', 'Hoàn tiền'],
  'webhook-logs': ['Danh sách webhook', 'Webhook'],
  reports: ['Báo cáo doanh thu', 'Báo cáo doanh thu'],
  users: ['Người dùng', 'Người dùng'],
  roles: ['Vai trò', 'Vai trò'],
  'audit-logs': ['Nhật ký thao tác', 'Nhật ký thao tác'],
}

const pathnameOf = (path: string) => path.split(/[?#]/)[0]

/**
 * The back link of a page: `previous` (the in-app page it was opened from, see router.previousPath) wins over the fixed
 * `fallback` list. `history` tells the caller to go back in the browser history, which keeps the previous screen's
 * filters, page and scroll.
 */
export function backLink(fallback: { to: string; label: string }, previous: string | undefined): { to: string; label: string; history: boolean } {
  if (!previous) return { ...fallback, history: false }
  if (pathnameOf(previous) === pathnameOf(fallback.to)) return { to: previous, label: fallback.label, history: true }
  const parts = pathnameOf(previous).split('/').filter(Boolean)
  const screen = SCREENS[parts[1] ?? '']
  const label = screen ? (parts.length > 2 ? screen[1] : screen[0]) : 'Trang trước'
  return { to: previous, label, history: true }
}

/**
 * A list screen (no fixed parent) opened from a detail page for one thing, such as Hoàn tiền for one order
 * (`?orderId=`), the inventory map of one machine or the webhooks of one payment: a back link to that detail page.
 * Opened from the menu (no query) or directly, a list screen has no back link.
 */
export function contextBackLink(current: string, previous: string | undefined): { to: string; label: string; history: true } | undefined {
  if (!previous || !current.includes('?')) return undefined
  const parts = pathnameOf(previous).split('/').filter(Boolean)
  if (parts.length < 3 || pathnameOf(previous) === pathnameOf(current)) return undefined
  const screen = SCREENS[parts[1] ?? '']
  return { to: previous, label: screen ? screen[1] : 'Trang trước', history: true }
}
