// Mock of the kiosk-side rules of backend #78 (docs/kiosk-setup.md): who the key is (/kiosk/me with credentialId,
// deviceLabel, issuedVia), unpair (the key is revoked, later calls are 401), the per-key limits (429 + Retry-After) and
// a kiosk session that survives a page reload, so "resume the open order after a reload" can be tried on the mock.
// The pairing exchange itself is in kiosk-pairing.ts.
import { MockHttpError } from './http.ts'
import type { ScenarioStorage } from './scenario.ts'
import type { MockCredential, MockItem, MockOrder, MockPayment, MockStore } from './seed.ts'

/** sessionStorage key of the kiosk session (live orders, their payments and boxes, kiosk keys). Only written by kiosk calls. */
export const KIOSK_SESSION_STORAGE_KEY = 'fv-mock-kiosk-session'
/** Credential id reported for a key the mock does not know (the dev fallback key of `--mode mock`). */
export const DEV_KEY_CREDENTIAL_ID = '80000000-0000-0000-0000-0000000000de'

const iso = (ms: number) => new Date(ms).toISOString()

// ---- identity and unpair

export const credentialOfKey = (store: MockStore, key: string | null | undefined): MockCredential | undefined =>
  key ? store.credentials.find(candidate => candidate.apiKey === key) : undefined

/** credentialId, deviceLabel and issuedVia of the calling key; a key the mock does not know reads as an ADMIN key. */
export function identityExtras(store: MockStore, key: string | null | undefined) {
  const credential = credentialOfKey(store, key)
  if (!credential) return { credentialId: DEV_KEY_CREDENTIAL_ID, issuedVia: 'ADMIN' as const }
  return { credentialId: credential.credentialId, issuedVia: credential.issuedVia ?? 'ADMIN', ...(credential.deviceLabel ? { deviceLabel: credential.deviceLabel } : {}) }
}

/** POST /kiosk/unpair: the calling key becomes REVOKED (revokedBy null: the kiosk did it). An unknown key is recorded as revoked. */
export function revokeOwnKey(store: MockStore, key: string, machineId: string, now: number): MockCredential {
  let credential = credentialOfKey(store, key)
  if (!credential) {
    credential = {
      credentialId: DEV_KEY_CREDENTIAL_ID, machineId, apiKey: key, keyPrefix: 'devfallback', status: 'ACTIVE', createdAt: iso(now),
      createdBy: store.users[0]?.id, issuedVia: 'ADMIN', deviceLabel: null, lastUsedAt: iso(now),
    }
    store.credentials.push(credential)
  }
  if (credential.status === 'ACTIVE') Object.assign(credential, { status: 'REVOKED', revokedAt: iso(now), revokedBy: null })
  return credential
}

// ---- one open order per machine

// Only orders the kiosk made (`live`) count: the seed rows are history for the admin screens (some sit in PAID /
// DISPENSING forever) and would otherwise open on every kiosk start.

/** The machine's unexpired PENDING_PAYMENT order (ORDER_MAX_OPEN_PER_MACHINE = 1), if any. */
export function openPendingOrder(store: MockStore, machineId: string, now: number): MockOrder | undefined {
  return store.orders.filter(order => order.live && order.machineId === machineId && order.status === 'PENDING_PAYMENT' && Date.parse(order.expiresAt ?? '') > now)
    .sort((a, b) => b.createdAt.localeCompare(a.createdAt))[0]
}

export function orderInProgressError(order: MockOrder): MockHttpError {
  return new MockHttpError(409, 'KIOSK_ORDER_IN_PROGRESS: the machine already has an order waiting for payment; resume or cancel it', { orderId: order.id, status: order.status })
}

/** GET /kiosk/orders/current: the newest order of the machine still open (PENDING_PAYMENT, PAID, DISPENSING). */
export function currentOrderOf(store: MockStore, machineId: string): MockOrder | undefined {
  return store.orders.filter(order => order.live && order.machineId === machineId && ['PENDING_PAYMENT', 'PAID', 'DISPENSING'].includes(order.status))
    .sort((a, b) => b.createdAt.localeCompare(a.createdAt))[0]
}

// ---- per-key limits (KioskRateLimitInterceptor): orders 10 / min, payments 10, cancel 20, everything else 120

export type KioskBucket = 'create' | 'pay' | 'cancel' | 'read'
export const KIOSK_LIMITS: Record<KioskBucket, number> = { create: 10, pay: 10, cancel: 20, read: 120 }
export const KIOSK_WINDOW_MS = 60_000
/** Scenario `rate-limit`: one order, payment or cancel per 20 s per key, so the 429 path can be tested by hand. */
export const TIGHT_LIMITS: Record<KioskBucket, number> = { create: 1, pay: 1, cancel: 1, read: 120 }
export const TIGHT_WINDOW_MS = 20_000

export function kioskBucket(method: string, path: string): KioskBucket {
  if (method === 'POST' && /^\/kiosk\/orders\/?$/.test(path)) return 'create'
  if (method === 'POST' && /^\/kiosk\/orders\/[^/]+\/payments\/?$/.test(path)) return 'pay'
  if (method === 'POST' && /^\/kiosk\/orders\/[^/]+\/cancel\/?$/.test(path)) return 'cancel'
  return 'read'
}

const windows = new WeakMap<MockStore, Map<string, number[]>>()

/** Counts the request against its key's bucket; throws 429 with Retry-After (whole seconds) when the bucket is full. */
export function checkKioskRateLimit(store: MockStore, key: string, method: string, path: string, now: number, tight = false): void {
  const bucket = kioskBucket(method, path)
  const limit = (tight ? TIGHT_LIMITS : KIOSK_LIMITS)[bucket]
  const windowMs = tight ? TIGHT_WINDOW_MS : KIOSK_WINDOW_MS
  let byKey = windows.get(store)
  if (!byKey) { byKey = new Map(); windows.set(store, byKey) }
  const id = `${key}\u0000${bucket}`
  const log = (byKey.get(id) ?? []).filter(time => time > now - windowMs)
  if (log.length >= limit) {
    byKey.set(id, log)
    throw new MockHttpError(429, 'Too many requests, try again later', undefined, { 'Retry-After': String(Math.max(1, Math.ceil((log[0] + windowMs - now) / 1000))) })
  }
  log.push(now)
  byKey.set(id, log)
}

// ---- kiosk session across a page reload (the mock store is rebuilt on every page load)

interface SavedSession { credentials: MockCredential[]; orders: MockOrder[]; payments: MockPayment[]; items: { id: string; status: MockItem['status'] }[] }

/** Saves what a reloaded kiosk needs: the keys (pairing / revocation), the live orders with their payments and boxes. */
export function saveKioskSession(store: MockStore, storage: ScenarioStorage | null): void {
  if (!storage) return
  const orders = store.orders.filter(order => order.live)
  const ids = new Set(orders.map(order => order.id))
  const itemIds = new Set(orders.flatMap(order => order.items.flatMap(line => line.allocations.map(allocation => allocation.inventoryItemId))))
  const session: SavedSession = {
    credentials: store.credentials, orders, payments: store.payments.filter(payment => ids.has(payment.orderId)),
    items: store.items.filter(item => itemIds.has(item.id)).map(item => ({ id: item.id, status: item.status })),
  }
  try { storage.setItem(KIOSK_SESSION_STORAGE_KEY, JSON.stringify(session)) } catch { /* storage full or blocked: the session lasts for this page */ }
}

/** Puts a saved kiosk session back into a fresh store. Does nothing when no kiosk call was made in this tab. */
export function restoreKioskSession(store: MockStore, storage: ScenarioStorage | null): void {
  let session: SavedSession | null = null
  try { session = JSON.parse(storage?.getItem(KIOSK_SESSION_STORAGE_KEY) ?? 'null') } catch { session = null }
  if (!session || !Array.isArray(session.credentials) || !Array.isArray(session.orders)) return
  store.credentials.splice(0, store.credentials.length, ...session.credentials)
  const known = new Set(store.orders.map(order => order.id))
  for (const order of session.orders) if (!known.has(order.id)) store.orders.push(order)
  const paymentIds = new Set(store.payments.map(payment => payment.id))
  for (const payment of session.payments ?? []) if (!paymentIds.has(payment.id)) store.payments.push(payment)
  for (const saved of session.items ?? []) {
    const item = store.items.find(candidate => candidate.id === saved.id)
    if (item) item.status = saved.status
  }
}
