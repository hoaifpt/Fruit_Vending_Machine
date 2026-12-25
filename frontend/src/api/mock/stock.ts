// Đợt 2 (ĐX-4) of the mock, as drafts/notifications-stock.d.ts: the system-wide low-stock threshold
// (GET / PUT /inventory-settings), the per-slot threshold and refill target (stored on the slot, PUT
// /machines/{id}/slots/{slotId}), the effective values (slot → default), the refill suggestion with its FEFO batch, the
// stock map of a machine in one call (GET /machines/{id}/stock-map) and the `details` of a LOW_STOCK alert.
import { conflict, Form, MockHttpError, ok } from './http.ts'
import type { HandlerContext, Route } from './handlers.ts'
import { headOf, presentItems } from './handlers.ts'
import type { MockAlert, MockItem, MockStore } from './seed.ts'
import { vietnamDate } from '../../admin/maintenance-schedules.ts'
import type { InventorySettings, LowStockDetails, StockMap, StockMapSlot } from '../drafts/notifications-stock'

/** Default of the settings until an admin changes it (the backend's env value before V33). */
export const DEFAULT_LOW_STOCK_THRESHOLD = 2
export const THRESHOLD_MAX = 100

type MockSlot = MockStore['slots'][number] & { lowStockThreshold?: number | null; refillTarget?: number | null }
export interface MockInventorySettings { defaultLowStockThreshold: number; version: number; updatedAt: string; updatedById: string | null }

const iso = (ms: number) => new Date(ms).toISOString()
const decode = (value: string) => decodeURIComponent(value)
function route(method: string, template: string, policy: Route['policy'], handle: Route['handle']): Route {
  const source = template.replace(/:(\w+)/g, '(?<$1>[^/]+)')
  return { method, pattern: new RegExp(`^${source}/?$`), policy, handle }
}

/** InventorySettingsResponse: the threshold, when and by whom it was last changed. */
export function settingsView(store: MockStore): InventorySettings {
  const { defaultLowStockThreshold, version, updatedAt, updatedById } = settingsOf(store)
  const user = store.users.find(candidate => candidate.id === updatedById)
  return { defaultLowStockThreshold, version, updatedAt, updatedBy: user ? { id: user.id, fullName: user.fullName } : null }
}

export function settingsOf(store: MockStore): MockInventorySettings {
  const settings = (store.inventorySettings ??= { defaultLowStockThreshold: DEFAULT_LOW_STOCK_THRESHOLD, version: 0, updatedAt: new Date(0).toISOString(), updatedById: null })
  settings.version ??= 0 // a store saved before the version existed
  return settings
}
/** Threshold of a slot: its own, else the default of the settings. */
export function thresholdOf(store: MockStore, slot: MockSlot | undefined): number {
  return slot?.lowStockThreshold ?? settingsOf(store).defaultLowStockThreshold
}
/** Refill target of a slot: its own (≤ capacity), else the capacity. */
export function refillTargetOf(slot: MockSlot): number {
  const capacity = slot.capacity ?? 0
  return Math.min(capacity, slot.refillTarget ?? capacity)
}

const isExpired = (item: MockItem, now: number) => Date.parse(item.expiresAt) <= now

/** Counts, head and sellable bowls of a slot (sellable 0 while the head is blocked or the slot / machine is not ACTIVE). */
export function slotStock(store: MockStore, slot: MockSlot, now: number) {
  const present = presentItems(store, slot.id!)
  const head = headOf(store, slot.id!)
  const headExpired = !!head && (head.status === 'EXPIRED' || isExpired(head, now))
  const headBlocked = headExpired || head?.status === 'DISPENSE_FAILED'
  const machine = store.machines.find(candidate => candidate.id === slot.machineId)
  const activeProducts = new Set(store.products.filter(product => product.status === 'ACTIVE').map(product => product.id))
  const available = present.filter(item => item.status === 'AVAILABLE' && !isExpired(item, now))
  const sellable = headBlocked || slot.headReady === false || slot.status !== 'ACTIVE' || machine?.status !== 'ACTIVE' ? 0 : available.filter(item => activeProducts.has(item.productId)).length
  const counts = {
    available: available.length, reserved: present.filter(item => item.status === 'RESERVED').length,
    expired: present.filter(item => item.status === 'EXPIRED' || (item.status === 'AVAILABLE' && isExpired(item, now))).length,
    dispenseFailed: present.filter(item => item.status === 'DISPENSE_FAILED').length,
  }
  const newest = [...present].sort((a, b) => b.loadedAt.localeCompare(a.loadedAt))[0]
  const product = newest ? store.products.find(candidate => candidate.id === newest.productId) : undefined
  return { present, head, headExpired, headBlocked, sellable, counts, product }
}

/** Bowls left in a batch: its quantity minus the bowls already loaded from it. */
const batchLeft = (store: MockStore, batchId: string) => {
  const batch = store.batches.find(candidate => candidate.id === batchId)
  return batch ? Math.max(0, batch.quantity - store.items.filter(item => item.batchId === batchId).length) : 0
}
/** FEFO: the batch of the product that expires first and still has `quantity` bowls (else the first one with any). */
export function fefoBatch(store: MockStore, productId: string | undefined, quantity: number, now: number) {
  if (!productId) return null
  const batches = store.batches.filter(batch => batch.productId === productId && Date.parse(batch.expiresAt) > now && batchLeft(store, batch.id) > 0)
    .sort((a, b) => a.expiresAt.localeCompare(b.expiresAt) || a.batchCode.localeCompare(b.batchCode))
  const batch = batches.find(candidate => batchLeft(store, candidate.id) >= quantity) ?? batches[0]
  return batch ? { id: batch.id, batchCode: batch.batchCode, expiresAt: batch.expiresAt, quantity: batchLeft(store, batch.id) } : null
}

/**
 * Refill suggestion of a slot, the one rule of the restock suggestions, the stock map and the LOW_STOCK details:
 * EMPTY_THEN_LOAD (refillTarget bowls) when expired, expiring-today or jammed bowls must come out first; LOAD
 * (refillTarget − present) when sellable bowls are at or under the threshold; else NONE.
 */
export function refillSuggestion(store: MockStore, slot: MockSlot, now: number): { action: 'NONE' | 'LOAD' | 'EMPTY_THEN_LOAD'; quantity: number } {
  if (slot.status === 'INACTIVE') return { action: 'NONE', quantity: 0 }
  const stock = slotStock(store, slot, now)
  const target = refillTargetOf(slot)
  const today = vietnamDate(now)
  const expiringToday = stock.present.some(item => !isExpired(item, now) && vietnamDate(Date.parse(item.expiresAt)) === today)
  if (stock.headBlocked || stock.counts.expired || stock.counts.dispenseFailed || expiringToday) return { action: 'EMPTY_THEN_LOAD', quantity: target }
  if (stock.sellable > thresholdOf(store, slot) || stock.present.length >= target) return { action: 'NONE', quantity: 0 }
  return { action: 'LOAD', quantity: target - stock.present.length }
}
export const suggestedQty = (store: MockStore, slot: MockSlot, now: number) => refillSuggestion(store, slot, now).quantity

/** One row of GET /machines/{id}/stock-map in the shape of api.yaml (StockMapSlot, issues #110 and #118). */
export function stockMapSlot(store: MockStore, slot: MockSlot, now: number): StockMapSlot {
  const stock = slotStock(store, slot, now)
  const threshold = thresholdOf(store, slot)
  const head = stock.head
  const byProduct = new Map<string, number>()
  for (const item of stock.present) byProduct.set(item.productId, (byProduct.get(item.productId) ?? 0) + 1)
  // The backend's belowThreshold ignores the machine status: sellable bowls counted as if the machine were ACTIVE.
  const activeProducts = new Set(store.products.filter(product => product.status === 'ACTIVE').map(product => product.id))
  const sellableIfActive = stock.headBlocked ? 0 : stock.present.filter(item => item.status === 'AVAILABLE' && !isExpired(item, now) && activeProducts.has(item.productId)).length
  return {
    slotId: slot.id!, slotCode: slot.slotCode ?? '', status: slot.status, capacity: slot.capacity ?? 0,
    lowStockThreshold: slot.lowStockThreshold ?? null, effectiveLowStockThreshold: threshold,
    refillTarget: slot.refillTarget ?? null, effectiveRefillTarget: refillTargetOf(slot),
    belowThreshold: slot.status === 'ACTIVE' && sellableIfActive <= threshold,
    lowerOpen: slot.lowerOpen ?? !!slot.columnOpen, upperOpen: slot.upperOpen ?? (!!slot.refillGateOpen || !!slot.columnOpen),
    headReady: slot.headReady ?? true,
    counts: { ...stock.counts, sellable: stock.sellable },
    head: head ? {
      itemId: head.id, status: head.status,
      productId: head.productId, productName: store.products.find(product => product.id === head.productId)?.name ?? '',
      batchCode: store.batches.find(batch => batch.id === head.batchId)?.batchCode ?? '', expiresAt: head.expiresAt,
    } : undefined,
    products: [...byProduct].map(([productId, count]) => ({ productId, name: store.products.find(product => product.id === productId)?.name ?? '', count })),
  }
}

export function stockMap(store: MockStore, machineId: string, now: number): StockMap {
  const machine = store.machines.find(candidate => candidate.id === machineId)
  if (!machine) throw new MockHttpError(404, 'Machine not found')
  const slots = store.slots.filter(slot => slot.machineId === machineId).sort((a, b) => (a.slotCode ?? '').localeCompare(b.slotCode ?? ''))
  return { machineId: machine.id!, machineCode: machine.code ?? '', generatedAt: iso(now), slots: slots.map(slot => stockMapSlot(store, slot, now)) }
}

/** `details` of a LOW_STOCK alert, computed now (the backend writes them when it raises the alert). */
export function lowStockDetails(store: MockStore, alert: MockAlert, now: number): LowStockDetails | null {
  if (alert.type !== 'LOW_STOCK' || !alert.slotId) return null
  const slot = store.slots.find(candidate => candidate.id === alert.slotId)
  if (!slot) return null
  const stock = slotStock(store, slot, now)
  const quantity = suggestedQty(store, slot, now)
  const batch = quantity ? fefoBatch(store, stock.product?.id, quantity, now) : null
  return { sellable: stock.sellable, threshold: thresholdOf(store, slot), suggestedQty: quantity, productId: stock.product?.id ?? null, batchId: batch?.id ?? null, batchCode: batch?.batchCode ?? null }
}

/** The two optional slot fields of PUT /machines/{id}/slots/{slotId}; `capacity` is the new capacity. */
export function readSlotStockFields(form: Form, body: unknown, capacity: number): { lowStockThreshold?: number | null; refillTarget?: number | null } {
  const data = (body && typeof body === 'object' ? body : {}) as Record<string, unknown>
  const out: { lowStockThreshold?: number | null; refillTarget?: number | null } = {}
  if ('lowStockThreshold' in data) out.lowStockThreshold = data.lowStockThreshold === null ? null : form.integer('lowStockThreshold', 0, Math.max(0, capacity))
  if ('refillTarget' in data) out.refillTarget = data.refillTarget === null ? null : form.integer('refillTarget', 1, Math.max(1, capacity))
  return out
}

export const stockRoutes: Route[] = [
  route('GET', '/inventory-settings', 'admin', ctx => ok(settingsView(ctx.store))),
  route('PUT', '/inventory-settings', 'admin', (ctx: HandlerContext) => {
    const form = new Form(ctx.body, ['defaultLowStockThreshold', 'version'])
    const threshold = form.integer('defaultLowStockThreshold', 0, THRESHOLD_MAX)
    const version = form.integer('version', 0, Number.MAX_SAFE_INTEGER)
    form.done()
    const settings = settingsOf(ctx.store)
    if (version !== settings.version) throw conflict('CONCURRENT_UPDATE: the inventory settings were changed by someone else; reload them and try again')
    if (threshold !== settings.defaultLowStockThreshold) Object.assign(settings, { defaultLowStockThreshold: threshold, version: version + 1, updatedAt: iso(ctx.now), updatedById: ctx.user!.id })
    return ok(settingsView(ctx.store))
  }),
  route('GET', '/machines/:machineId/stock-map', { permission: 'INVENTORY_READ' }, ctx => ok(stockMap(ctx.store, decode(ctx.params.machineId), ctx.now))),
]
