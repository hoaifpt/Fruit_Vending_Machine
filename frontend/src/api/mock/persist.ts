// Mock data kept in the browser (IndexedDB) so what a tester enters survives a reload or closing the tab: the whole mock
// store is saved shortly after each request and read back before the first render. Photos (Uint8Array) are stored as
// base64. "Đặt lại dữ liệu thử" (window.__fvMock.resetData() or the corner button) drops it and starts from the seed.
// Only loaded with VITE_API_MOCK (never in a production build).
import { SEED_STAFF_PERMISSIONS } from './seed.ts'
import type { MockStore } from './seed.ts'

/** Bump when the shape of the seed changes: older saved data is then ignored. */
export const PERSIST_VERSION = 'freshvend-mock-v33-4'
const DB_NAME = 'freshvend-mock'
const TABLE = 'store'
const KEY = 'current'
const SAVE_DELAY_MS = 400

const U8 = '__u8'
function toBase64(bytes: Uint8Array): string {
  let text = ''
  for (let index = 0; index < bytes.length; index += 0x8000) text += String.fromCharCode(...bytes.subarray(index, index + 0x8000))
  return btoa(text)
}
function fromBase64(text: string): Uint8Array {
  return Uint8Array.from(atob(text), char => char.charCodeAt(0))
}

/** The store as text (Uint8Array → { __u8: base64 }). */
export function encodeStore(store: MockStore): string {
  return JSON.stringify({ version: PERSIST_VERSION, savedAt: new Date().toISOString(), store },
    (_key, value: unknown) => (value instanceof Uint8Array ? { [U8]: toBase64(value) } : value))
}
/** The store back from text, or null when it is from another version or unreadable. */
export function decodeStore(text: string | null | undefined): MockStore | null {
  if (!text) return null
  try {
    const parsed = JSON.parse(text, (_key, value: unknown) =>
      value && typeof value === 'object' && U8 in value && typeof (value as Record<string, unknown>)[U8] === 'string' ? fromBase64((value as Record<string, string>)[U8]) : value)
    return parsed?.version === PERSIST_VERSION && parsed.store && typeof parsed.store === 'object' ? parsed.store as MockStore : null
  } catch { return null }
}

function openDb(): Promise<IDBDatabase> {
  return new Promise((resolve, reject) => {
    const request = indexedDB.open(DB_NAME, 1)
    request.onupgradeneeded = () => { if (!request.result.objectStoreNames.contains(TABLE)) request.result.createObjectStore(TABLE) }
    request.onsuccess = () => resolve(request.result)
    request.onerror = () => reject(request.error)
  })
}
async function run<T>(mode: IDBTransactionMode, work: (table: IDBObjectStore) => IDBRequest<T>): Promise<T> {
  const db = await openDb()
  try {
    return await new Promise<T>((resolve, reject) => {
      const request = work(db.transaction(TABLE, mode).objectStore(TABLE))
      request.onsuccess = () => resolve(request.result)
      request.onerror = () => reject(request.error)
    })
  } finally { db.close() }
}

/** Brings data saved by an older build in line with the seed's rules without losing what was entered. */
export function migrateStore(store: MockStore): MockStore {
  // Đợt 4: STAFF keeps only SEED_STAFF_PERMISSIONS (no alerts, customer reports, overview, removal by hand).
  const staff = store.roles?.find(role => role.name === 'STAFF')
  if (staff?.permissions) staff.permissions = staff.permissions.filter(code => (SEED_STAFF_PERMISSIONS as readonly string[]).includes(code))
  return store
}

export async function loadSavedStore(): Promise<MockStore | null> {
  if (typeof indexedDB === 'undefined') return null
  try {
    const store = decodeStore(await run<string | undefined>('readonly', table => table.get(KEY) as IDBRequest<string | undefined>))
    return store && migrateStore(store)
  } catch { return null }
}
export async function clearSavedStore(): Promise<void> {
  if (typeof indexedDB === 'undefined') return
  try { await run('readwrite', table => table.delete(KEY)) } catch { /* nothing saved */ }
}

/** Saves the store a moment after the last change (one write for a burst of requests). */
export function createSaver(store: MockStore): { schedule: () => void; flush: () => Promise<void>; stop: () => void } {
  let timer: ReturnType<typeof setTimeout> | null = null
  let stopped = false
  const write = async () => {
    timer = null
    if (stopped || typeof indexedDB === 'undefined') return
    try { await run('readwrite', table => table.put(encodeStore(store), KEY)) } catch (error) { console.warn('[mock] Không lưu được dữ liệu thử vào trình duyệt.', error) }
  }
  return {
    schedule: () => { if (!stopped && !timer) timer = setTimeout(() => void write(), SAVE_DELAY_MS) },
    flush: async () => { if (timer) clearTimeout(timer); await write() },
    stop: () => { stopped = true; if (timer) clearTimeout(timer); timer = null },
  }
}
