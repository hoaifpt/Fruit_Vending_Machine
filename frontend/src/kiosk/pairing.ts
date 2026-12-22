// Kiosk pairing on the device (backend #78, docs/kiosk-setup.md). One public build serves every kiosk: the machine's key
// is obtained once with a one-time pairing code (POST /public/kiosk-pairings), kept in this tablet's localStorage and sent
// as X-Kiosk-Key. The key is never rendered, logged or put in a URL. VITE_KIOSK_API_KEY survives only as a dev fallback.
import { ApiError } from '../api/client.ts'
import { errorCode } from '../admin/form-error.ts'
import { stateOfReason, type MachineState } from './flow.ts'

/** localStorage key of the paired kiosk key. */
export const KIOSK_KEY_STORAGE = 'fv-kiosk-key'
/**
 * Set when this device was unpaired (or the dev key is known to be refused): the dev fallback key of the build is no
 * longer used, so an unpaired tablet stays on the setup screen instead of silently signing back in with the build key.
 */
export const DEV_KEY_OFF_STORAGE = 'fv-kiosk-dev-key-off'
/** Longest device label the backend keeps (KioskPairingRequest.deviceLabel maxLength). */
export const DEVICE_LABEL_MAX = 64
/** Characters of a pairing code (Crockford base32, 8 characters shown as XXXX-XXXX). */
export const PAIRING_CODE_LENGTH = 8

export interface KeyStorage { getItem(key: string): string | null; setItem(key: string, value: string): void; removeItem(key: string): void }

/** window.localStorage, or null when storage is blocked (private mode, kiosk policy). */
export function deviceStorage(): KeyStorage | null {
  try { return typeof window === 'undefined' ? null : window.localStorage } catch { return null }
}

function attempt<T>(action: () => T, fallback: T): T {
  try { return action() } catch { return fallback }
}

/** The key this device uses: the stored (paired) one first; the build's dev key only while the device was never unpaired. */
export function resolveKioskKey(storage: KeyStorage | null, devKey: string): { key: string; source: 'stored' | 'dev' | 'none' } {
  const stored = (attempt(() => storage?.getItem(KIOSK_KEY_STORAGE), null) ?? '').trim()
  if (stored) return { key: stored, source: 'stored' }
  const off = attempt(() => storage?.getItem(DEV_KEY_OFF_STORAGE), null) === '1'
  const dev = devKey.trim()
  return dev && !off ? { key: dev, source: 'dev' } : { key: '', source: 'none' }
}

/** Keeps the key of a successful pairing. Returns false when storage is unavailable (the key then lasts for this page only). */
export function storeKioskKey(storage: KeyStorage | null, key: string): boolean {
  if (!storage) return false
  return attempt(() => { storage.setItem(KIOSK_KEY_STORAGE, key); storage.removeItem(DEV_KEY_OFF_STORAGE); return true }, false)
}

/** Forgets the key after an unpair; the dev fallback key is switched off too. */
export function forgetKioskKey(storage: KeyStorage | null) {
  attempt(() => { storage?.removeItem(KIOSK_KEY_STORAGE); storage?.setItem(DEV_KEY_OFF_STORAGE, '1') }, undefined)
}

/** What the technician types, shown as `XXXX-XXXX`: upper case, only letters and digits, a dash after the 4th character. */
export function formatPairingInput(raw: string): string {
  const chars = raw.toUpperCase().replace(/[^A-Z0-9]/g, '').slice(0, PAIRING_CODE_LENGTH)
  return chars.length > 4 ? `${chars.slice(0, 4)}-${chars.slice(4)}` : chars
}

/** The code as sent: Crockford reading (O → 0, I / L → 1), `XXXX-XXXX`. The backend normalises the same way. */
export function pairingCodeForRequest(raw: string): string {
  return formatPairingInput(raw.toUpperCase().replace(/O/g, '0').replace(/[IL]/g, '1'))
}

export const isCompletePairingCode = (raw: string) => formatPairingInput(raw).replace('-', '').length === PAIRING_CODE_LENGTH

/** Body of POST /public/kiosk-pairings: exactly { code, deviceLabel? } (deviceLabel only when typed). */
export function pairingBody(code: string, deviceLabel: string): { code: string; deviceLabel?: string } {
  const label = deviceLabel.trim().slice(0, DEVICE_LABEL_MAX)
  return label ? { code: pairingCodeForRequest(code), deviceLabel: label } : { code: pairingCodeForRequest(code) }
}

export const PAIRING_INVALID_TEXT = 'Mã không đúng hoặc đã hết hạn. Tạo mã mới trên trang quản trị.'

/** Message of a failed pairing; 429 is handled by the caller with a countdown. */
export function pairingProblem(error: unknown): string {
  if (error instanceof ApiError && error.status === 400) return PAIRING_INVALID_TEXT
  if (error instanceof ApiError && error.status === 0) return 'Không kết nối được hệ thống. Kiểm tra mạng của máy rồi thử lại.'
  return 'Hệ thống chưa ghép được máy lúc này. Vui lòng thử lại sau ít phút.'
}

/** "issuedVia" in words for the setup screen. */
export function issuedViaText(value: string | undefined): string {
  return value === 'PAIRING' ? 'Ghép bằng mã một lần' : value === 'ADMIN' ? 'Quản trị viên cấp khóa' : 'Không rõ'
}

// ---- 429 (backend #78 per-key limits: orders 10/min, payments 10, cancel 20, other 120; pairing 5/min/address)

/** Fallback wait when a 429 has no readable Retry-After. */
export const DEFAULT_RETRY_AFTER_SECONDS = 10

export const isRateLimited = (error: unknown): error is ApiError => error instanceof ApiError && error.status === 429

/** Milliseconds to wait after a 429 (Retry-After, at least 1 s, at most 10 minutes). */
export function retryAfterMs(error: unknown): number {
  const seconds = error instanceof ApiError ? error.retryAfterSeconds : undefined
  return Math.min(600, Math.max(1, seconds ?? DEFAULT_RETRY_AFTER_SECONDS)) * 1000
}

/** Whole seconds left of a wait ending at `until` (client clock). */
export const waitSecondsLeft = (until: number, now: number) => Math.max(0, Math.ceil((until - now) / 1000))

/** 409 KIOSK_ORDER_IN_PROGRESS: the machine already holds an order waiting for payment. Its id, when the server sent it. */
export function orderInProgress(error: unknown): { orderId?: string } | null {
  if (!(error instanceof ApiError) || error.status !== 409 || errorCode(error) !== 'KIOSK_ORDER_IN_PROGRESS') return null
  const orderId = error.fieldErrors.orderId?.trim()
  return orderId ? { orderId } : {}
}

/**
 * BE #151: order creation refused because the machine cannot sell (409 MACHINE_OFFLINE, or MACHINE_NOT_ACCEPTING_ORDERS
 * with params.reason): the kiosk state to show instead of the catalog; null for any other error.
 */
export function refusedMachineState(error: unknown): MachineState | null {
  if (!(error instanceof ApiError) || error.status !== 409) return null
  const code = errorCode(error)
  if (code === 'MACHINE_OFFLINE') return 'offline'
  if (code !== 'MACHINE_NOT_ACCEPTING_ORDERS') return null
  const reason = error.params?.reason
  return stateOfReason(typeof reason === 'string' ? reason : null) ?? 'paused'
}

// ---- hidden gesture that opens the setup screen (technicians only)

/** Holding the logo this long opens the setup screen. */
export const HOLD_TO_OPEN_MS = 5_000
/** Or this many taps on the logo within TAP_WINDOW_MS. */
export const TAPS_TO_OPEN = 5
export const TAP_WINDOW_MS = 3_000

/** Counts taps; returns true on the tap that completes TAPS_TO_OPEN taps within TAP_WINDOW_MS (then starts over). */
export function createTapCounter(taps = TAPS_TO_OPEN, windowMs = TAP_WINDOW_MS) {
  let times: number[] = []
  return (now: number): boolean => {
    times = [...times.filter(time => now - time < windowMs), now]
    if (times.length < taps) return false
    times = []
    return true
  }
}
