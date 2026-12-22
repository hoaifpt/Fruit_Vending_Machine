/**
 * Public customer report form opened by a machine's QR (FE 8.2, backend #74): `/report/{reportToken}`, the path
 * PUBLIC_REPORT_BASE_URL of the backend points to. `/report` alone and the former `/bao-su-co` open the same page,
 * which then explains that the machine's QR must be scanned (no token, no form). `/report/o/{orderToken}` (Đợt 3, ĐX-6)
 * is the report form of one order.
 */
export const INCIDENT_PAGE_PATH = '/report'
const LEGACY_INCIDENT_PATH = '/bao-su-co'

/** BE #143: PASSWORD_RESET_URL of the backend points here (`/reset-password?token=…`); `/forgot-password` asks for the link. */
export const RESET_PASSWORD_PATH = '/reset-password'
export const FORGOT_PASSWORD_PATH = '/forgot-password'

export function resolvePage(pathname: string): 'home' | 'login' | 'admin' | 'purchase' | 'incident' | 'password' | 'not-found' {
  const path = pathname.replace(/\/+$/, '') || '/'
  if (path === RESET_PASSWORD_PATH || path === FORGOT_PASSWORD_PATH) return 'password'
  if (path === INCIDENT_PAGE_PATH || path === LEGACY_INCIDENT_PATH || /^\/report\/(o\/)?[^/]+$/.test(path)) return 'incident'
  return path === '/buy' ? 'purchase' : path === '/' ? 'home' : path === '/login' ? 'login' : path === '/admin' || path.startsWith('/admin/') || path === '/staff' || path.startsWith('/staff/') ? 'admin' : 'not-found'
}
