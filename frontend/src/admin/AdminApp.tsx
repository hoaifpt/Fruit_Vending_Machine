import { lazy, Suspense, useEffect, useSyncExternalStore } from 'react'
import type { ReactNode } from 'react'
import { expireSession, isPasswordChangeRequired, loadMe, loginPathFor, logout as endLoginSession, sessionEndsAt, setLoginRedirect, subscribeSession } from '../api/session.ts'
import { ForcedPasswordChange } from './ForcedPasswordChange.tsx'
import { ROUTE_MESSAGE } from '../lib/route-message.ts'
import { areaOf, confirmLeave, navigate, publicPath, setArea, useLocation } from '../lib/router.ts'
import { Forbidden, Link, PageSkeleton } from './kit.tsx'
import { canOpen, homeFor, matchRoute, navFor } from './routes.ts'
import { can, worksOnSite } from './permissions.ts'
import { AdminShell } from './shell/AdminShell.tsx'
import { NotificationBell } from './shell/NotificationBell.tsx'
import { useRealtime } from './useRealtime.ts'
import { useSession } from './useSession.ts'

const OverviewPage = lazy(() => import('./pages/OverviewPage.tsx'))
const MyWorkPage = lazy(() => import('./pages/MyWorkPage.tsx'))
const UsersPage = lazy(() => import('./pages/UsersPage.tsx'))
const AuditLogsPage = lazy(() => import('./pages/AuditLogsPage.tsx'))
const ProductsPage = lazy(() => import('./pages/ProductsPage.tsx'))
const MachinesPage = lazy(() => import('./pages/MachinesPage.tsx'))
const MachineDetailPage = lazy(() => import('./pages/MachineDetailPage.tsx'))
const BatchesPage = lazy(() => import('./pages/BatchesPage.tsx'))
const InventoryPage = lazy(() => import('./pages/InventoryPage.tsx'))
const InventoryBatchesPage = lazy(() => import('./pages/InventoryBatchesPage.tsx'))
const NotificationsPage = lazy(() => import('./pages/NotificationsPage.tsx'))
const InventoryHistoryPage = lazy(() => import('./pages/InventoryHistoryPage.tsx'))
const OrdersPage = lazy(() => import('./pages/OrdersPage.tsx'))
const OrderDetailPage = lazy(() => import('./pages/OrderDetailPage.tsx'))
const PaymentsPage = lazy(() => import('./pages/PaymentsPage.tsx'))
const PaymentDetailPage = lazy(() => import('./pages/PaymentDetailPage.tsx'))
const WebhookLogsPage = lazy(() => import('./pages/WebhookLogsPage.tsx'))
const WebhookLogDetailPage = lazy(() => import('./pages/WebhookLogDetailPage.tsx'))
const AlertsPage = lazy(() => import('./pages/AlertsPage.tsx'))
const AlertDetailPage = lazy(() => import('./pages/AlertDetailPage.tsx'))
const RefundsPage = lazy(() => import('./pages/RefundsPage.tsx'))
const CustomerReportsPage = lazy(() => import('./pages/CustomerReportsPage.tsx'))
const CustomerReportDetailPage = lazy(() => import('./pages/CustomerReportDetailPage.tsx'))
const TicketsPage = lazy(() => import('./pages/TicketsPage.tsx'))
const TicketDetailPage = lazy(() => import('./pages/TicketDetailPage.tsx'))
const TicketRestockPage = lazy(() => import('./pages/TicketRestockPage.tsx'))
const TicketWorkPage = lazy(() => import('./pages/TicketWorkPage.tsx'))
const MaintenanceSchedulesPage = lazy(() => import('./pages/MaintenanceSchedulesPage.tsx'))
const RevenueReportPage = lazy(() => import('./pages/RevenueReportPage.tsx'))
// Component reference at /admin/_kit: the literal condition drops this chunk from production builds.
const KitPage = import.meta.env.DEV || import.meta.env.MODE === 'mock' ? lazy(() => import('./pages/KitPage.tsx')) : null

/** setTimeout cannot wait longer than ~24.8 days. */
const MAX_TIMER_MS = 2 ** 31 - 1

function AdminApp() {
  const { pathname, search } = useLocation()
  const { session, roles, subject } = useSession()
  const mustChangePassword = useSyncExternalStore(subscribeSession, isPasswordChangeRequired, () => false)
  const route = matchRoute(pathname)
  // Staff (field work) see their screens as /staff/...; everyone else as /admin/... (lib/area.ts).
  const area = session && worksOnSite(subject) ? '/staff' : '/admin'
  setArea(area)

  // Session expiry (401 or token exp) goes through the SPA router: one redirect to /login?next=<this page>.
  useEffect(() => {
    // Forced: the session is gone, so a screen's unsaved-changes guard cannot keep the user here.
    setLoginRedirect(to => navigate(to, { replace: true, force: true }))
    return () => setLoginRedirect(null)
  }, [])
  // Permissions of the account (GET /auth/me), once per session; the role table is used until they arrive.
  useRealtime()
  const token = session?.token
  useEffect(() => { if (token) void loadMe() }, [token])
  // The access token is refreshed in between, also in a hidden tab where nothing polls: only the end of the session signs out.
  const expiresAt = session ? sessionEndsAt(session) : undefined
  useEffect(() => {
    if (!expiresAt) return
    const timer = setTimeout(() => expireSession(), Math.min(Math.max(expiresAt - Date.now(), 0), MAX_TIMER_MS))
    return () => clearTimeout(timer)
  }, [expiresAt])

  useEffect(() => {
    if (!session) navigate(loginPathFor(pathname, search), { replace: true, force: true })
    else if (pathname.replace(/\/+$/, '') === '/admin') navigate(homeFor(subject), { replace: true })
    // The other area's URL (a staff account on /admin/..., an admin on /staff/...): same screen, this account's area.
    else if (areaOf(window.location.pathname) !== area) navigate(publicPath(pathname) + search, { replace: true, force: true })
  }, [session, pathname, search, subject, area])
  // Move focus to the new screen after client-side navigation, like a full page load would.
  useEffect(() => { document.getElementById('admin-main')?.focus({ preventScroll: true }); window.scrollTo({ top: 0 }) }, [pathname])

  if (!session) return <main className={ROUTE_MESSAGE} role="status"><p>Đang chuyển đến trang đăng nhập…</p></main>

  let content: ReactNode
  // BE #160: a temporary password is changed before anything else (every other call is refused until then).
  if (mustChangePassword) content = <ForcedPasswordChange email={session.user.email} onLogout={logout} />
  else if (KitPage && pathname.replace(/\/+$/, '') === '/admin/_kit') content = <KitPage />
  else if (!route) content = pathname.replace(/\/+$/, '') === '/admin' ? <PageSkeleton /> : <NotFound />
  else if (!canOpen(subject, route)) content = <Forbidden page permission={can(subject, route.permission) ? undefined : route.permission} />
  else {
    const id = route.id ?? ''
    content = {
      overview: <OverviewPage />,
      users: <UsersPage />,
      'audit-logs': <AuditLogsPage />,
      products: <ProductsPage />,
      machines: <MachinesPage />,
      'machine-detail': <MachineDetailPage machineId={id} />,
      batches: <BatchesPage />,
      inventory: <InventoryPage />,
      'inventory-batches': <InventoryBatchesPage />,
      notifications: <NotificationsPage />,
      'inventory-history': <InventoryHistoryPage />,
      orders: <OrdersPage />,
      'order-detail': <OrderDetailPage orderId={id} />,
      payments: <PaymentsPage />,
      // key: a new id is a new screen (state reset, no answer of the previous id shown under the new one).
      'payment-detail': <PaymentDetailPage key={id} paymentId={id} />,
      'webhook-logs': <WebhookLogsPage />,
      'webhook-log-detail': <WebhookLogDetailPage key={id} logId={id} />,
      alerts: <AlertsPage />,
      'alert-detail': <AlertDetailPage key={id} alertId={id} />,
      refunds: <RefundsPage />,
      'customer-reports': <CustomerReportsPage />,
      'customer-report-detail': <CustomerReportDetailPage key={id} reportId={id} />,
      tickets: <TicketsPage />,
      'ticket-detail': <TicketDetailPage key={id} ticketId={id} />,
      'ticket-restock': <TicketRestockPage key={id} ticketId={id} />,
      'ticket-work': <TicketWorkPage key={id} ticketId={id} />,
      'maintenance-schedules': <MaintenanceSchedulesPage />,
      'revenue-report': <RevenueReportPage />,
      'my-work': <MyWorkPage />,
    }[route.page]
  }

  function logout() {
    // Asked before the session ends: a screen with unsaved changes (A3) may keep the user here.
    if (!confirmLeave()) return
    endLoginSession()
    navigate('/login', { replace: true, force: true })
  }

  return <AdminShell nav={navFor(subject)} route={route} email={session.user.email} roles={roles} onLogout={logout}
    bell={mustChangePassword ? undefined : <NotificationBell key={session.user.email} />}>
    <Suspense fallback={<PageSkeleton />}>{content}</Suspense>
  </AdminShell>
}

function NotFound() {
  return <section className="px-4 py-10 text-center text-muted-foreground"><h1 className="mb-2! text-foreground">Không tìm thấy màn hình</h1><p><Link to="/admin">Về trang quản trị</Link></p></section>
}

export default AdminApp
