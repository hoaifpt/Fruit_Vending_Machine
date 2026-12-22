// Login session: memory + storage. "Ghi nhớ đăng nhập" on: localStorage (survives closing the tab, shared by all
// tabs, which follow a sign-in/out made in another tab). Off: sessionStorage (ends with the tab).
// Since BE #141 the access token lasts 15 minutes and login also returns a refresh token (session of 7 days from the
// login). Before a call whose access token is about to expire, and once after a 401, the client exchanges the refresh
// token (POST /auth/refresh rotates it; a reused one ends the whole session, so tabs share one refresh at a time). The
// session ends on sign-out (POST /auth/logout), a refused refresh, or refreshExpiresAt. Tokens are never logged or put
// in a URL.
// The login response carries no user object, so roles are read from the JWT claims for UI hints only;
// the backend remains the authority and every call must still handle 403.
import { api as client, configureClient, request } from './client.ts'
import type { components } from './schema'

type LoginResponse = components['schemas']['LoginResponse']
/** Public auth calls of the session (no Authorization header, no 401 handling). */
const api = {
  get: client.get,
  refresh: (refreshToken: string) => request<LoginResponse>('POST', '/auth/refresh', { body: { refreshToken }, auth: false }),
  logout: (refreshToken: string) => request<void>('POST', '/auth/logout', { body: { refreshToken }, auth: false }),
}

export type Role = 'ADMIN' | 'STAFF'
export interface SessionUser { id: string; email: string; roles: Role[] }
export interface Session {
  token: string
  /** Access token's exp (ms). */
  expiresAt: number
  user: SessionUser
  /** BE #141: opaque refresh token of the session; absent for a session stored before #141 (it ends with its access token). */
  refreshToken?: string
  /** End of the login session (ms): after it the user signs in again. */
  refreshExpiresAt?: number
}
/** The refresh part of a login, change-password or refresh answer. */
export interface RefreshPart {
  refreshToken?: string | null; refreshExpiresAt?: string | number | null
  /** BE #160: the password is a temporary one set by an administrator and must be changed before anything else. */
  mustChangePassword?: boolean | null
}

const STORAGE_KEY = 'fruit-vending-session-v1'

function decodeBase64Url(segment: string): string {
  const padded = segment.replace(/-/g, '+').replace(/_/g, '/').padEnd(Math.ceil(segment.length / 4) * 4, '=')
  const bytes = Uint8Array.from(atob(padded), char => char.charCodeAt(0))
  return new TextDecoder().decode(bytes)
}

export function parseToken(token: string, now = Date.now()): Session | null {
  try {
    const [, payload] = token.split('.')
    if (!payload) return null
    const claims = JSON.parse(decodeBase64Url(payload)) as { sub?: unknown; email?: unknown; roles?: unknown; exp?: unknown }
    if (typeof claims.sub !== 'string' || typeof claims.exp !== 'number') return null
    const rawRoles = Array.isArray(claims.roles) ? claims.roles : typeof claims.roles === 'string' ? claims.roles.split(',') : []
    const roles = [...new Set(rawRoles.map(role => String(role).trim().replace(/^ROLE_/, '')))].filter((role): role is Role => role === 'ADMIN' || role === 'STAFF')
    const expiresAt = claims.exp * 1000
    if (expiresAt <= now || !roles.length) return null
    return { token, expiresAt, user: { id: claims.sub, email: typeof claims.email === 'string' ? claims.email : '', roles } }
  } catch { return null }
}

let current: Session | null = null
let loaded = false
/** Set once the session-expiry redirect has started, so a burst of 401s redirects only once. */
let expiryHandled = false
/** BE #160: the session whose password must be changed first (login, refresh, /auth/me or a 403 said so). */
let mustChangeToken: string | null = null
const listeners = new Set<() => void>()

/** Whether the session's refresh token can still be exchanged at `now`. */
function canRefresh(session: Session | null, now = Date.now()): boolean {
  return !!session?.refreshToken && (session.refreshExpiresAt ?? 0) > now
}
/** Whether the session is still usable at `now`: its access token, or failing that its refresh token. */
function alive(session: Session | null, now = Date.now()): boolean {
  return !!session && (session.expiresAt > now || canRefresh(session, now))
}
/**
 * A stored value: the plain access token (before #141) or JSON `{ token, refreshToken, refreshExpiresAt }`. The access
 * token may have expired while the refresh token is still valid: the session is then kept and refreshed on first use.
 */
function parseStored(value: string | null, now = Date.now()): Session | null {
  if (!value) return null
  if (!value.startsWith('{')) return parseToken(value, now)
  try {
    const stored = JSON.parse(value) as { token?: unknown; refreshToken?: unknown; refreshExpiresAt?: unknown }
    if (typeof stored.token !== 'string') return null
    const session = parseToken(stored.token, 0)
    if (!session) return null
    if (typeof stored.refreshToken === 'string' && typeof stored.refreshExpiresAt === 'number') {
      session.refreshToken = stored.refreshToken; session.refreshExpiresAt = stored.refreshExpiresAt
    }
    return alive(session, now) ? session : null
  } catch { return null }
}
let remembered = true
function readStored() {
  try {
    const local = localStorage.getItem(STORAGE_KEY)
    remembered = local !== null || sessionStorage.getItem(STORAGE_KEY) === null
    return parseStored(local ?? sessionStorage.getItem(STORAGE_KEY))
  } catch { return null }
}
/** Saves the session in localStorage when remembered, else in sessionStorage; null clears both. */
function persist(session: Session | null, remember = true) {
  try {
    localStorage.removeItem(STORAGE_KEY); sessionStorage.removeItem(STORAGE_KEY)
    if (session) {
      const value = session.refreshToken ? JSON.stringify({ token: session.token, refreshToken: session.refreshToken, refreshExpiresAt: session.refreshExpiresAt }) : session.token
      ;(remember ? localStorage : sessionStorage).setItem(STORAGE_KEY, value)
    }
  } catch { /* storage unavailable: memory only */ }
}
// Another tab signed in or out: follow it (the event never fires in the tab that made the change).
try {
  window.addEventListener('storage', event => {
    if (event.key !== STORAGE_KEY && event.key !== null) return
    const next = readStored()
    if ((next?.token ?? null) === (current?.token ?? null)) return
    current = next; loaded = true; expiryHandled = false
    emit()
  })
} catch { /* no window (tests) */ }
function emit() { listeners.forEach(listener => listener()) }

/** The session, kept while its access token or its refresh token is valid (the client refreshes it before use). */
export function getSession(now = Date.now()): Session | null {
  if (!loaded) { current = readStored(); loaded = true }
  if (current && !alive(current, now)) { current = null; persist(null) }
  return current
}
function refreshTime(value: RefreshPart['refreshExpiresAt']): number | undefined {
  const time = typeof value === 'number' ? value : typeof value === 'string' ? Date.parse(value) : NaN
  return Number.isFinite(time) ? time : undefined
}
/**
 * `remember` ("Ghi nhớ đăng nhập", default on): keep the session after the tab is closed. `refresh`: the refresh token
 * and session end of the same answer (login, refresh, change-password).
 */
export function startSession(token: string, remember = true, refresh: RefreshPart = {}): Session {
  const session = parseToken(token)
  if (!session) throw new Error('Tài khoản chưa có thông tin hoặc quyền truy cập hợp lệ.')
  const refreshExpiresAt = refreshTime(refresh.refreshExpiresAt)
  if (refresh.refreshToken && refreshExpiresAt) { session.refreshToken = refresh.refreshToken; session.refreshExpiresAt = refreshExpiresAt }
  current = session; loaded = true
  expiryHandled = false
  mustChangeToken = refresh.mustChangePassword ? session.token : null
  remembered = remember
  persist(session, remember)
  emit()
  return session
}
/** A new token pair of the signed-in user (change-password): kept as the session is kept (remembered or not). */
export function renewSession(token: string, refresh: RefreshPart = {}): Session {
  return startSession(token, remembered, refresh)
}
export function endSession() {
  current = null; loaded = true
  persist(null)
  emit()
}

/** Refresh this long before the access token's exp, so a call never leaves with a token about to expire. */
const REFRESH_MARGIN_MS = 30_000
let refreshing: Promise<string | null> | null = null

/**
 * Exchanges the refresh token for a new pair (POST /auth/refresh, no Authorization header) and stores it. One refresh
 * at a time in this tab, and across tabs through a Web Lock: a tab that waited re-reads the storage and takes the pair
 * another tab already got, instead of reusing a refresh token (which would end the whole session). Resolves to the new
 * access token, or null when the session cannot be refreshed (then the caller ends it).
 */
export function refreshSession(): Promise<string | null> {
  refreshing ??= runLocked(async () => {
    const before = current
    const latest = readStored()
    // Another tab refreshed meanwhile: take its pair.
    if (latest && latest.token !== before?.token && latest.expiresAt - REFRESH_MARGIN_MS > Date.now()) {
      current = latest; loaded = true; emit()
      return latest.token
    }
    const session = latest ?? before
    if (!session?.refreshToken || !canRefresh(session)) return null
    try {
      const result = await api.refresh(session.refreshToken)
      if (!result?.accessToken) return null
      return startSession(result.accessToken, remembered, result).token
    } catch (error) {
      // A network failure keeps the session (the next call tries again); a refused refresh token ends it.
      if (error instanceof Error && 'status' in error && (error as { status: number }).status === 0) return session.token
      // Refused (used, revoked or expired): never sent again; the session lasts only as long as its access token.
      if (current?.refreshToken === session.refreshToken) { current = { ...current, refreshToken: undefined, refreshExpiresAt: undefined } }
      return null
    }
  }).finally(() => { refreshing = null })
  return refreshing
}
function runLocked<T>(work: () => Promise<T>): Promise<T> {
  try {
    const locks = (navigator as Navigator & { locks?: { request: (name: string, run: () => Promise<T>) => Promise<T> } }).locks
    if (locks?.request) return locks.request('fruit-vending-session-refresh', work)
  } catch { /* no navigator (tests) */ }
  return work()
}

/** Before an authenticated call: refreshes the session when its access token expires within the margin. */
async function ensureFresh(): Promise<void> {
  const session = getSession()
  if (session && session.expiresAt - REFRESH_MARGIN_MS <= Date.now() && canRefresh(session)) await refreshSession()
}

/** After a 401 for `rejectedToken`: whether a newer access token is now available (refreshed here or by another tab). */
async function retryAfterUnauthorized(rejectedToken: string | null): Promise<boolean> {
  const session = getSession()
  if (!session || !rejectedToken) return false
  if (session.token !== rejectedToken) return true
  if (!canRefresh(session)) return false
  const next = await refreshSession()
  return !!next && next !== rejectedToken
}

/**
 * Signs out: ends the login session on the server (POST /auth/logout with the refresh token, so it cannot be used
 * again; a failure is ignored) and here. The access token keeps working until its exp; it is dropped at once.
 */
export function logout(): void {
  const refreshToken = getSession()?.refreshToken
  endSession()
  if (refreshToken) void api.logout(refreshToken).catch(() => undefined)
}
/** GET /auth/me (V33): the account's display name and effective permissions, read from the database per request. */
export interface Me {
  id: string; email: string; fullName: string; roles: string[]; permissions: string[]
  /** BE #160: a temporary password must be changed first (every other call answers 403 PASSWORD_CHANGE_REQUIRED). */
  mustChangePassword?: boolean
}
let me: Me | null = null
/** Token the loaded (or loading) profile belongs to: a profile never outlives its session. */
let meToken: string | null = null
let meLoading: Promise<Me | null> | null = null

/** The profile of the current session, or null while it loads (screens then use the role table). */
export function getMe(): Me | null {
  return me && meToken === (current?.token ?? null) ? me : null
}
/**
 * Loads GET /auth/me for the current session once (call again after a sign-in). A failure other than 401 keeps the
 * role table: the backend still checks every call.
 */
export function loadMe(): Promise<Me | null> {
  const token = getSession()?.token ?? null
  if (!token) return Promise.resolve(null)
  if (meToken === token && (me || meLoading)) return meLoading ?? Promise.resolve(me)
  meToken = token; me = null
  const loading = api.get<Me>('/auth/me').then(profile => {
    if (meToken !== token) return null
    me = profile
    if (profile?.mustChangePassword) mustChangeToken = token
    emit()
    return profile
  }, () => null).finally(() => { if (meLoading === loading) meLoading = null })
  meLoading = loading
  return loading
}

export function subscribeSession(listener: () => void) {
  listeners.add(listener)
  return () => { listeners.delete(listener) }
}
export function hasRole(session: Session | null, role: Role) { return !!session?.user.roles.includes(role) }

export function loginPathFor(pathname: string, search = ''): string {
  const target = pathname + search
  return isReturnTarget(target) ? `/login?next=${encodeURIComponent(target)}` : '/login'
}

/** /admin and its screens, or /staff and the same screens as staff (field work) see them in the address bar. */
const ADMIN_PATH = /^\/(?:admin|staff)(?:[/?#]|$)/
/** Backslash, whitespace and control characters (browsers strip or reinterpret them in URLs). */
const UNSAFE_CHARS = new RegExp('[\\\\\\s\\u0000-\\u001f\\u007f]')
/** Internal management path only: /admin… or /staff, no scheme, no `//` or `\`, no control characters or spaces. */
function isReturnTarget(value: string): boolean {
  if (!ADMIN_PATH.test(value) || UNSAFE_CHARS.test(value) || value.includes('//')) return false
  try {
    const url = new URL(value, 'https://web.invalid')
    return url.origin === 'https://web.invalid' && ADMIN_PATH.test(url.pathname)
  } catch { return false }
}
/** Only same-site /admin paths are valid post-login targets (blocks open redirects); anything else gives /admin. */
export function safeNext(value: string | null): string {
  return value && isReturnTarget(value) ? value : '/admin'
}

type Redirect = (to: string) => void
let redirect: Redirect = to => window.location.assign(to)
/** The admin app plugs in its client-side router so expiry keeps the in-memory state (and the mock store). */
export function setLoginRedirect(next: Redirect | null) {
  redirect = next ?? (to => window.location.assign(to))
}

/**
 * Session expired or rejected (401, or the token's exp passed): clears the session and sends the user to login with
 * the current page as `next`. Runs once per session however many requests fail together. Returns the target, or
 * null when nothing was done (already handled, already on the login page, or a 401 for an older token).
 * `rejectedToken`: the token the failed request sent. When it is not the current session's token, the 401 belongs to a
 * session that has already ended (a slow request answered after signing in again) and is ignored.
 */
export function expireSession(location: { pathname: string; search: string } = window.location, rejectedToken?: string | null): string | null {
  // Compared with the stored token even if it has just expired (getSession would already have dropped it).
  if (!loaded) { current = readStored(); loaded = true }
  if (rejectedToken !== undefined && rejectedToken !== (current?.token ?? null)) return null
  if (expiryHandled) return null
  expiryHandled = true
  const target = loginPathFor(location.pathname, location.search)
  endSession()
  if (location.pathname.startsWith('/login')) return null
  redirect(target)
  return target
}

/** Whether the signed-in user must change a temporary password before using anything else. */
export function isPasswordChangeRequired(): boolean {
  return !!mustChangeToken && mustChangeToken === (current?.token ?? null)
}
function notePasswordChangeRequired(token: string | null) {
  if (!token || token !== (current?.token ?? null) || mustChangeToken === token) return
  mustChangeToken = token; emit()
}

configureClient({
  getToken: () => getSession()?.token ?? null,
  onPasswordChangeRequired: notePasswordChangeRequired,
  beforeRequest: ensureFresh,
  retryAfterUnauthorized,
  onUnauthorized: token => { expireSession(window.location, token) },
})
