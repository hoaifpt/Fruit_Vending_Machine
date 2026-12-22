// Rules of the inventory map (I2) that do not need React: which boxes are physically in each slot and in what order,
// which one is the slot head (the bottom box, sold/dispensed next), and whether that head blocks the slot. Unit-tested.
// Contract: api-contract/api.yaml (getMachine, listMachineSlots, listInventory, getSlotInventorySummary: headStatus,
// headExpired); rules: docs/inventory-management.md, docs/mqtt-dispense.md, docs/order-management.md.
//
// - A slot is a column of boxes: the head is the physically present box with the earliest loadedAt (tie-break id), the
//   only one the machine can push out. Boxes behind it wait, even when they are fine.
// - Physically present = AVAILABLE, RESERVED, EXPIRED, DISPENSE_FAILED (they take capacity); SOLD/REMOVED do not.
// - Only an AVAILABLE, unexpired head sells, and only while the machine and the slot are ACTIVE (and the product, known
//   only through the summary's sellableCount). A RESERVED head is held for an order in progress. An expired head
//   (status EXPIRED or batch expired) or a DISPENSE_FAILED head blocks the slot until staff take it out.
// - The remove API accepts AVAILABLE/EXPIRED only (REMOVABLE_STATUSES, the single switch): a DISPENSE_FAILED box needs
//   the reconciliation flow the backend has not built yet (409 today), so its button is shown locked with the reason.
//   Adding the status to REMOVABLE_STATUSES once the backend allows it turns the button on.
import { ApiError } from '../api/client.ts'
import { inventoryApi, machinesApi, slotsApi } from '../api/resources.ts'
import type { InventoryItem, InventorySummary, Machine, Slot, StockMapSlot } from '../api/resources.ts'
import { formatDateTime } from '../lib/format.ts'
import { statusMeta } from '../lib/status.ts'
import { formatSort, oneOf, parseSort, uuidParam } from '../lib/table-query.ts'
import type { SortRule } from '../lib/table-query.ts'

export const PRESENT_STATUSES = ['AVAILABLE', 'RESERVED', 'EXPIRED', 'DISPENSE_FAILED'] as const
export type PresentStatus = (typeof PRESENT_STATUSES)[number]
/** Statuses POST /inventory/{id}/remove accepts: the single switch for "can this box be taken out on the web". */
export const REMOVABLE_STATUSES: readonly string[] = ['AVAILABLE', 'EXPIRED']
export function canRemove(item: InventoryItem): boolean {
  return REMOVABLE_STATUSES.includes(item.status ?? '')
}
/** Box cells drawn per column; a taller column shows how many more boxes / free places there are. */
export const MAX_VISIBLE_CELLS = 12
/** Slot summaries requested at the same time. */
export const SUMMARY_CONCURRENCY = 6
/** API maximum page size. */
const PAGE = 100
/** Pages read per status before giving up (10 000 boxes per status in one machine is far beyond any real column). */
const MAX_PAGES = 100

// ---- URL

export const INVENTORY_VIEWS = ['map', 'list'] as const
export type InventoryView = (typeof INVENTORY_VIEWS)[number]
export interface MapQuery { view: InventoryView; machineId: string; slotId: string }

/** `?view=` (map by default), `machineId` and `slotId` from the URL; non-UUID ids are dropped so they never become a 400. */
export function readMapQuery(params: URLSearchParams): MapQuery {
  return {
    view: (oneOf(params.get('view'), INVENTORY_VIEWS) || 'map') as InventoryView,
    machineId: uuidParam(params.get('machineId')),
    slotId: uuidParam(params.get('machineId')) ? uuidParam(params.get('slotId')) : '',
  }
}

/** Every status GET /inventory?status= accepts (listInventory enum). */
export const ITEM_STATUSES = ['AVAILABLE', 'RESERVED', 'SOLD', 'EXPIRED', 'REMOVED', 'DISPENSE_FAILED'] as const
export type ItemStatus = (typeof ITEM_STATUSES)[number]
/** listInventory: one approved sort among id/status/loadedAt/createdAt/updatedAt; the list view shows newest loads first. */
export const LIST_SORT: SortRule = { fields: ['id', 'status', 'loadedAt', 'createdAt', 'updatedAt'], fallback: 'loadedAt,desc' }
/** URL keys of the list view's filters (sort and page are not filters). */
export const LIST_FILTER_KEYS = ['machineId', 'slotId', 'batchId', 'status', 'expired'] as const
export type ListFilterKey = (typeof LIST_FILTER_KEYS)[number]
export const LIST_PARAM_LABELS: Record<ListFilterKey | 'sort', string> = {
  machineId: 'Máy', slotId: 'Ngăn', batchId: 'Lô hàng', status: 'Trạng thái', expired: 'Hạn dùng', sort: 'Sắp xếp',
}
export interface ListQuery { machineId: string; slotId: string; batchId: string; status: ItemStatus | ''; expired: 'true' | 'false' | ''; sort: string }
/** A URL value of the list view that cannot be sent (the API would answer 400), with why. */
export interface IgnoredListParam { key: ListFilterKey | 'sort'; value: string; reason: string }

/**
 * Filters of the list view from the URL. What GET /inventory would refuse with a 400 is left out and listed in
 * `ignored` (as on the history screen): non-UUID ids, an unknown status or expiry flag, a sort the contract does not
 * approve. A slot without its machine is dropped too (the slot picker belongs to a machine).
 */
export function readListQuery(params: URLSearchParams): { query: ListQuery; ignored: IgnoredListParam[] } {
  const ignored: IgnoredListParam[] = []
  const id = (key: 'machineId' | 'slotId' | 'batchId') => {
    const raw = (params.get(key) ?? '').trim()
    const value = uuidParam(raw).toLowerCase()
    if (raw && !value) ignored.push({ key, value: raw, reason: 'không phải mã đầy đủ dạng UUID' })
    return value
  }
  const machineId = id('machineId')
  let slotId = id('slotId')
  if (slotId && !machineId) {
    ignored.push({ key: 'slotId', value: slotId, reason: 'chỉ lọc theo ngăn khi đã chọn máy' })
    slotId = ''
  }
  const batchId = id('batchId')
  const rawStatus = params.get('status') ?? ''
  const status = oneOf(rawStatus, ITEM_STATUSES) as ItemStatus | ''
  if (rawStatus && !status) ignored.push({ key: 'status', value: rawStatus, reason: 'không phải trạng thái hộp đã biết' })
  const rawExpired = params.get('expired') ?? ''
  const expired = oneOf(rawExpired, ['true', 'false']) as ListQuery['expired']
  if (rawExpired && !expired) ignored.push({ key: 'expired', value: rawExpired, reason: 'chỉ nhận “đã quá hạn” hoặc “chưa quá hạn”' })
  const rawSort = params.get('sort') ?? ''
  const sort = formatSort(parseSort(rawSort, LIST_SORT))
  if (rawSort && sort !== rawSort) ignored.push({ key: 'sort', value: rawSort, reason: 'không phải cách sắp xếp máy chủ nhận' })
  return { query: { machineId, slotId, batchId, status, expired, sort }, ignored }
}

/** Filters in effect (sort is not a filter). */
export function listFilterCount(query: ListQuery): number {
  return LIST_FILTER_KEYS.filter(key => query[key]).length
}

/** Query of GET /inventory for the list view: only contract parameters, nothing empty. */
export function listApiQuery(query: ListQuery, page: number, size: number) {
  return {
    page, size, sort: query.sort,
    machineId: query.machineId || undefined,
    slotId: (query.machineId && query.slotId) || undefined,
    batchId: query.batchId || undefined,
    status: query.status || undefined,
    expired: query.expired ? query.expired === 'true' : undefined,
  }
}

/**
 * "Rút hộp" of one row of the list: `ok` when the API accepts the removal, `locked` (shown disabled, with why) when the
 * box is still in the slot but cannot be taken out from here, `hidden` when it has left the slot (sold, taken out).
 */
export type ListRemoveState = { kind: 'ok' } | { kind: 'hidden' } | { kind: 'locked'; reason: string }
export const RESERVED_LOCKED = 'Hộp đang giữ cho một đơn; chỉ rút được nếu đơn bị hủy và hộp trở lại ngăn.'
export function listRemoveState(item: InventoryItem): ListRemoveState {
  if (canRemove(item)) return { kind: 'ok' }
  if (item.status === 'DISPENSE_FAILED') return { kind: 'locked', reason: REMOVE_LOCKED }
  if (item.status === 'RESERVED') return { kind: 'locked', reason: RESERVED_LOCKED }
  return { kind: 'hidden' }
}

// ---- order and head

const INSTANT = /^(\d{4}-\d{2}-\d{2}T\d{2}:\d{2}(?::\d{2})?)(?:\.(\d+))?(Z|[+-]\d{2}:?\d{2})?$/i

/**
 * Sortable form of an ISO-8601 instant: whole seconds since epoch (any offset) and the fraction as 9 digits, so
 * `…:00.5Z`, `…:00.500000Z` and `…:00.000500001Z` compare as the instants they are (Date.parse keeps only milliseconds).
 * Unparsable or missing values sort last.
 */
export function instantKey(value: string | null | undefined): [number, string] {
  const match = value ? INSTANT.exec(value.trim()) : null
  const seconds = match ? Date.parse(`${match[1]}${match[3] ?? 'Z'}`) : Number.NaN
  if (!match || Number.isNaN(seconds)) return [Number.POSITIVE_INFINITY, '']
  return [seconds, (match[2] ?? '').padEnd(9, '0').slice(0, 9)]
}

/** Dispense order: earliest loadedAt first, then id (the backend's tie-break, plain code-unit order). */
export function compareDispenseOrder(a: InventoryItem, b: InventoryItem): number {
  const [secondsA, fractionA] = instantKey(a.loadedAt), [secondsB, fractionB] = instantKey(b.loadedAt)
  if (secondsA !== secondsB) return secondsA < secondsB ? -1 : 1
  if (fractionA !== fractionB) return fractionA < fractionB ? -1 : 1
  const idA = a.id ?? '', idB = b.id ?? ''
  return idA < idB ? -1 : idA > idB ? 1 : 0
}

export function isPresent(item: InventoryItem): boolean {
  return (PRESENT_STATUSES as readonly string[]).includes(item.status ?? '')
}

/** Expired for selling: stored EXPIRED, or the batch expiry has passed (`expired`, computed by the server at request time). */
export function isExpiredBox(item: InventoryItem): boolean {
  return item.status === 'EXPIRED' || item.expired === true
}

export type BlockReason = 'expired' | 'dispenseFailed'
export type HeadState =
  | { kind: 'empty' }
  | { kind: 'ready' }
  | { kind: 'reserved' }
  | { kind: 'blocked'; reason: BlockReason; removable: boolean }

/** What the head means for the slot. RESERVED wins over expired: a held box cannot be removed (409) until its order ends. */
export function headState(head: InventoryItem | undefined): HeadState {
  if (!head) return { kind: 'empty' }
  if (head.status === 'RESERVED') return { kind: 'reserved' }
  if (head.status === 'DISPENSE_FAILED') return { kind: 'blocked', reason: 'dispenseFailed', removable: canRemove(head) }
  if (isExpiredBox(head)) return { kind: 'blocked', reason: 'expired', removable: canRemove(head) }
  return { kind: 'ready' }
}

// ---- columns

export type SummaryResult = { ok: true; summary: InventorySummary } | { ok: false; error: unknown }
type MachineStatus = Machine['status']

export interface SlotColumn {
  slot: Slot
  /** Boxes in the slot, head first (index 0 = bottom). */
  boxes: InventoryItem[]
  head?: InventoryItem
  state: HeadState
  occupied: number
  /** Free places (never negative, also for legacy over-capacity slots). */
  free: number
  /** Boxes drawn, head first; `hiddenBoxes` more sit above them. */
  visibleBoxes: InventoryItem[]
  hiddenBoxes: number
  /** Free places drawn above the boxes; `hiddenFree` more are not drawn. */
  emptyCells: number
  hiddenFree: number
  summary?: InventorySummary
  summaryFailed: boolean
  /** The summary (one DB snapshot) disagrees with the box list (another request): something changed in between. */
  outOfSync: boolean
  /** Machine status the column was built with (undefined: not known, treated as ACTIVE). */
  machineStatus?: MachineStatus
  /** The kiosk can sell this slot's head now: head ready, machine and slot ACTIVE, and the server counts it sellable. */
  selling: boolean
  /** Row of GET /machines/{id}/stock-map (counts, effective threshold and refill target, headReady); absent on a backend without it. */
  stock?: StockMapSlot
  /** Issue #118: false when the column holds bowls but none lies in the selling position (sold again after FEED_ONE). */
  headReady: boolean
  /** ACTIVE slot with sellable boxes at or under its threshold: drawn with the "Sắp hết" mark. */
  lowStock: boolean
}

export interface ColumnOptions { maxCells?: number; machineStatus?: MachineStatus; stock?: Readonly<Record<string, StockMapSlot>> }

/** Boxes present in a stock-map row (unexpired, reserved, expired and failed ones). */
export function stockOccupied(row: StockMapSlot): number {
  const counts = row.counts ?? {}
  return (counts.available ?? 0) + (counts.reserved ?? 0) + (counts.expired ?? 0) + (counts.dispenseFailed ?? 0)
}

/**
 * Below threshold (LOW_STOCK condition of the backend, issue #110): `belowThreshold` of the row; for an older row
 * without it, an ACTIVE slot with `counts.sellable` at or under the effective threshold.
 */
export function isLowStock(row: StockMapSlot | undefined): boolean {
  if (!row) return false
  if (typeof row.belowThreshold === 'boolean') return row.belowThreshold
  return row.status === 'ACTIVE' && typeof row.effectiveLowStockThreshold === 'number' && (row.counts?.sellable ?? 0) <= row.effectiveLowStockThreshold
}

/** "Sắp hết" line of a column below its threshold: sellable boxes, the threshold and how many fit up to the refill target. */
export function lowStockText(column: Pick<SlotColumn, 'lowStock' | 'stock'>): string | null {
  const row = column.stock
  if (!column.lowStock || !row) return null
  const sellable = row.counts?.sellable ?? 0
  const threshold = row.effectiveLowStockThreshold
  const toLoad = Math.max(0, (row.effectiveRefillTarget ?? row.capacity ?? 0) - stockOccupied(row))
  const thresholdText = typeof threshold === 'number' ? `, ngưỡng ${threshold}` : ''
  return `Sắp hết: còn ${sellable} hộp bán được${thresholdText}.${toLoad > 0 ? ` Nạp thêm được ${toLoad} hộp tới mức mục tiêu.` : ''}`
}

/** InventorySummaryResponse of a stock-map row, so the columns read one shape whichever endpoint answered. */
export function summaryOfStock(row: StockMapSlot, machineId: string, asOf: string): InventorySummary {
  const counts = row.counts ?? {}
  // `available` counts unexpired AVAILABLE boxes; `expired` also counts AVAILABLE boxes past their date.
  const occupied = stockOccupied(row)
  const capacity = row.capacity ?? 0
  const head = row.head ?? null
  const headExpired = !!head && (head.status === 'EXPIRED' || (!!head.expiresAt && Date.parse(head.expiresAt) <= Date.parse(asOf)))
  return {
    machineId, slotId: row.slotId, capacity, occupiedCount: occupied, availableCount: counts.available ?? 0, expiredCount: counts.expired ?? 0,
    reservedCount: counts.reserved ?? 0, sellableCount: counts.sellable ?? 0, remainingCapacity: Math.max(0, capacity - occupied), asOf,
    headStatus: (head?.status ?? null) as InventorySummary['headStatus'], headExpired,
  }
}

/**
 * One column per slot, in the order given (slot code). Boxes are the present items of that slot, in dispense order.
 * At most `maxCells` cells are drawn per column: boxes first (one cell turns into "+N hộp" when they do not fit), then
 * free places.
 */
export function buildColumns(slots: readonly Slot[], items: readonly InventoryItem[], summaries: Readonly<Record<string, SummaryResult>> = {}, options: ColumnOptions = {}): SlotColumn[] {
  const { maxCells = MAX_VISIBLE_CELLS, machineStatus, stock = {} } = options
  const bySlot = new Map<string, InventoryItem[]>()
  for (const item of items) {
    if (!item.slotId || !isPresent(item)) continue
    const list = bySlot.get(item.slotId) ?? []
    list.push(item)
    bySlot.set(item.slotId, list)
  }
  return slots.map(slot => {
    const boxes = (bySlot.get(slot.id) ?? []).sort(compareDispenseOrder)
    const head = boxes[0]
    const occupied = boxes.length
    const free = Math.max(0, slot.capacity - occupied)
    const overflow = occupied > maxCells
    const visibleBoxes = boxes.slice(0, overflow ? maxCells - 1 : occupied)
    const room = Math.max(0, maxCells - visibleBoxes.length - (overflow ? 1 : 0))
    const emptyCells = Math.min(free, room)
    const result = summaries[slot.id]
    const summary = result?.ok ? result.summary : undefined
    const outOfSync = !!summary && (Number(summary.occupiedCount ?? occupied) !== occupied || (summary.headStatus ?? null) !== ((head?.status as string | undefined) ?? null))
    const state = headState(head)
    const row = stock[slot.id]
    // Issue #118: after a lower-gate close with bowls left, nothing lies in the selling position until FEED_ONE.
    const headReady = row?.headReady ?? slot.headReady ?? true
    const selling = state.kind === 'ready' && headReady && slot.status === 'ACTIVE' && (machineStatus ?? 'ACTIVE') === 'ACTIVE' && (!summary || Number(summary.sellableCount ?? 0) > 0)
    return {
      slot, boxes, head, state, occupied, free, visibleBoxes, hiddenBoxes: occupied - visibleBoxes.length,
      emptyCells, hiddenFree: free - emptyCells, summary, summaryFailed: !!result && !result.ok, outOfSync, machineStatus, selling,
      stock: row, lowStock: isLowStock(row), headReady,
    }
  })
}

export interface MapOverview { slots: number; selling: number; idle: number; reserved: number; blocked: number; empty: number; inactive: number }

/**
 * Counts for the line above the map. A slot that is not ACTIVE counts as inactive whatever its head; a ready head that
 * cannot sell (machine not ACTIVE, nothing sellable for the server) counts as idle, never as selling.
 */
export function mapOverview(columns: readonly SlotColumn[]): MapOverview {
  const overview: MapOverview = { slots: columns.length, selling: 0, idle: 0, reserved: 0, blocked: 0, empty: 0, inactive: 0 }
  for (const column of columns) {
    if (column.slot.status !== 'ACTIVE') overview.inactive += 1
    else if (column.state.kind === 'ready') overview[column.selling ? 'selling' : 'idle'] += 1
    else overview[column.state.kind] += 1
  }
  return overview
}

/** "3 ngăn · 2 đang bán · …"; "sẵn sàng nhưng chưa bán" and "ngừng/lỗi" only when not zero. */
export function overviewText(overview: MapOverview): string {
  const parts = [`${overview.slots} ngăn`, `${overview.selling} đang bán`]
  if (overview.idle) parts.push(`${overview.idle} sẵn sàng nhưng chưa bán`)
  parts.push(`${overview.blocked} đang chặn`, `${overview.reserved} đang giữ`, `${overview.empty} trống`)
  if (overview.inactive) parts.push(`${overview.inactive} ngừng/lỗi`)
  return parts.join(' · ')
}

// ---- wording

export const BLOCKED_LABEL = 'Đang chặn ngăn'

/** One line under the slot code: can this slot sell now, and if not why. Never "Đang bán" unless it really sells. */
export function columnSaleText(column: SlotColumn): string {
  if (column.slot.status === 'INACTIVE') return 'Không bán: ngăn đang ngừng hoạt động.'
  if (column.slot.status === 'ERROR') return 'Không bán: ngăn đang báo lỗi.'
  const { state } = column
  if (state.kind === 'empty') return 'Ngăn trống, cần nạp hộp.'
  if (state.kind === 'reserved') return 'Hộp đáy đang được giữ cho một đơn; ngăn bán tiếp khi đơn xong hoặc hết giờ giữ.'
  if (state.kind === 'blocked') return state.reason === 'expired'
    ? 'Không bán: hộp đáy đã hết hạn nên chặn cả ngăn.'
    : 'Không bán: hộp đáy nhả hàng thất bại nên chặn cả ngăn.'
  if (column.selling) return 'Đang bán: hộp đáy được bán tiếp theo.'
  if (column.machineStatus && column.machineStatus !== 'ACTIVE') return `Không bán: máy đang ${statusMeta('machine', column.machineStatus).label.toLowerCase()}; hộp đáy còn hạn, bán lại khi máy hoạt động.`
  if (column.stock?.lowerOpen || column.stock?.upperOpen || column.slot.lowerOpen || column.slot.upperOpen) return 'Không bán: cổng của ngăn đang mở; bán lại khi đóng hết cổng.'
  if (!column.headReady) return 'Không bán: ngăn còn hộp nhưng chưa có hộp ở vị trí bán. Trong phiếu đang làm ở máy, mở ngăn này rồi đóng ngăn dưới trước, nạp hàng nếu cần rồi bấm “Đóng tất cả”: hộp tự nằm ở vị trí bán.'
  return 'Không bán: máy chủ báo ngăn này chưa có hộp bán được. Bấm “Tải lại”; nếu vẫn vậy, kiểm tra sản phẩm của ngăn có đang bán không.'
}

/** Marker on the head box. */
export function headLabel(column: SlotColumn): string {
  if (column.state.kind === 'blocked') return BLOCKED_LABEL
  if (column.state.kind === 'reserved') return 'Hộp đáy · đang giữ'
  return column.selling ? 'Hộp đáy · bán tiếp theo' : 'Hộp đáy · chưa bán'
}

/** Why the head blocks the slot; what the boxes behind it wait for depends on whether it can be taken out here. */
export function blockedText(state: HeadState, behind: number): string {
  if (state.kind !== 'blocked') return ''
  const rest = behind <= 0 ? ''
    : state.removable ? ` ${behind} hộp phía trên chỉ bán được sau khi rút hộp này.` : ` ${behind} hộp phía trên phải chờ hộp này được xử lý xong.`
  if (state.reason === 'expired') return `Hộp đã hết hạn, máy không bán hộp nào của ngăn.${rest}`
  return `Máy không nhả được hộp này.${rest}`
}

/**
 * Why the plain "Rút hộp" (record a box taken out by hand) does not apply to a DISPENSE_FAILED box: the API refuses it
 * (409), the machine has to drop the box with the maintenance command REMOVE_ITEM ("Rút hộp" on the map's head).
 */
export const REMOVE_LOCKED = 'Hộp được lấy ra bằng các nút cổng ở tab Bảo trì của máy (Mở tất cả cho hộp hết hạn, Mở ngăn dưới cho hộp kẹt), theo phiếu công việc, khi máy ở Bảo trì và đang kết nối.'
/** Next step for an account without MAINTENANCE_COMMAND_EXECUTE; an administrator is not told to call an administrator. */
export function lockedNextStep(isAdmin: boolean): string {
  return isAdmin
    ? 'Tài khoản của bạn chưa có quyền gửi lệnh bảo trì; cấp quyền rồi đăng nhập lại. Xem đơn liên quan để xử lý hoàn tiền.'
    : 'Tài khoản của bạn chưa có quyền gửi lệnh bảo trì: báo Quản trị viên hoặc Nhân viên vận hành lấy hộp này ra.'
}

/** Short status word of a box, or '' for a plain sellable box (its look and the head marker already say enough). */
export function boxStatusText(item: InventoryItem): string {
  if (item.status === 'RESERVED') return 'Đang giữ'
  if (item.status === 'DISPENSE_FAILED') return 'Nhả lỗi'
  if (isExpiredBox(item)) return 'Hết hạn'
  return ''
}

/** Everything a screen reader needs about one box, in one sentence. */
export function boxDescription(item: InventoryItem, position: number, column: SlotColumn): string {
  const where = position === 1 ? (column.selling ? ' (đáy, bán tiếp theo)' : ' (đáy)') : ''
  const parts = [`Vị trí ${position}${where}`, item.productName ?? 'Không rõ sản phẩm', `lô ${item.batchCode ?? '—'}`, `hạn dùng ${formatDateTime(item.expiresAt)}`]
  const status = boxStatusText(item)
  if (status) parts.push(status.toLowerCase())
  if (position === 1 && column.state.kind === 'blocked') parts.push(BLOCKED_LABEL.toLowerCase())
  return parts.join(', ')
}

/** Accessible name of a column: code, fill and sale state. */
export function columnLabel(column: SlotColumn): string {
  return `Ngăn ${column.slot.slotCode}: ${column.occupied}/${column.slot.capacity} hộp. ${columnSaleText(column)}`
}

// ---- loading

export interface MachineMap {
  machine: Machine
  slots: Slot[]
  items: InventoryItem[]
  summaries: Record<string, SummaryResult>
  /** Stock-map rows by slot id (empty when the backend has no stock-map yet and the summaries were read one by one). */
  stock: Record<string, StockMapSlot>
  /** The slot list or a status had more than could be read; the map may miss some. */
  incomplete: boolean
  asOf: number
}

/** Like Promise.allSettled over `items`, with at most `limit` calls running at once; results keep the input order. */
export async function settleLimited<T, R>(items: readonly T[], limit: number, run: (item: T) => Promise<R>): Promise<PromiseSettledResult<R>[]> {
  const results: PromiseSettledResult<R>[] = new Array(items.length)
  let next = 0
  const worker = async () => {
    while (next < items.length) {
      const index = next++
      try { results[index] = { status: 'fulfilled', value: await run(items[index]) } } catch (reason) { results[index] = { status: 'rejected', reason } }
    }
  }
  await Promise.all(Array.from({ length: Math.min(Math.max(1, limit), items.length) }, worker))
  return results
}

/**
 * Every present box of the machine: GET /inventory?machineId&status&sort=loadedAt,asc for each present status (SOLD
 * and REMOVED rows stay in the history forever and are not needed), all pages, run together.
 */
export async function loadPresentItems(machineId: string, signal?: AbortSignal): Promise<{ items: InventoryItem[]; incomplete: boolean }> {
  const perStatus = await Promise.all(PRESENT_STATUSES.map(async status => {
    const rows: InventoryItem[] = []
    for (let page = 0; page < MAX_PAGES; page += 1) {
      const result = await inventoryApi.list({ machineId, status, page, size: PAGE, sort: 'loadedAt,asc' }, signal)
      rows.push(...result.content)
      if (page + 1 >= result.totalPages || !result.content.length) return { rows, incomplete: false }
    }
    return { rows, incomplete: true }
  }))
  return { items: perStatus.flatMap(result => result.rows), incomplete: perStatus.some(result => result.incomplete) }
}

/**
 * The machine, its slots (first 100 by code), every present box, and the stock of every slot in one call (GET
 * /machines/{id}/stock-map, ĐX-4: counts, threshold, refill suggestion). A backend without stock-map (404/405/501)
 * falls back to one summary per slot (at most SUMMARY_CONCURRENCY at once); a failing summary only marks its column.
 * A failing machine, slot list or box list fails the whole map (shown as the page error).
 */
export async function loadMachineMap(machineId: string, signal?: AbortSignal): Promise<MachineMap> {
  const [machine, slotPage, present, stockMap] = await Promise.all([
    machinesApi.get(machineId, signal),
    slotsApi.list(machineId, { page: 0, size: PAGE, sort: 'slotCode,asc' }, signal),
    loadPresentItems(machineId, signal),
    slotsApi.stockMap(machineId, signal).catch((error: unknown) => {
      if (error instanceof ApiError && [404, 405, 501].includes(error.status)) return null
      throw error
    }),
  ])
  let summaries: Record<string, SummaryResult>
  const stock: Record<string, StockMapSlot> = {}
  if (stockMap) {
    const asOf = stockMap.generatedAt ?? new Date().toISOString()
    for (const row of stockMap.slots ?? []) if (row.slotId) stock[row.slotId] = row
    summaries = Object.fromEntries(slotPage.content.filter(slot => stock[slot.id]).map(slot => [slot.id, { ok: true, summary: summaryOfStock(stock[slot.id], machineId, asOf) }] as const))
  } else {
    const results = await settleLimited(slotPage.content, SUMMARY_CONCURRENCY, slot => slotsApi.summary(machineId, slot.id, signal))
    summaries = Object.fromEntries(slotPage.content.map((slot, index) => {
      const result = results[index]
      return [slot.id, result.status === 'fulfilled' ? { ok: true, summary: result.value } : { ok: false, error: result.reason }] as const
    })) as Record<string, SummaryResult>
  }
  return {
    machine, slots: slotPage.content, items: present.items, summaries, stock,
    incomplete: present.incomplete || slotPage.totalElements > slotPage.content.length, asOf: Date.now(),
  }
}

/** Columns of a loaded map, built with its machine status. */
export function mapColumns(map: MachineMap, maxCells = MAX_VISIBLE_CELLS): SlotColumn[] {
  return buildColumns(map.slots, map.items, map.summaries, { maxCells, machineStatus: map.machine.status, stock: map.stock })
}

// ---- remove errors

export const REMOVE_STALE = 'Hộp vừa đổi trạng thái (đang giữ cho đơn hoặc đã được rút). Dữ liệu đã tải lại.'
export const REMOVE_GONE = 'Không tìm thấy hộp này nữa (có thể đã được rút). Dữ liệu đã tải lại.'

/**
 * 409/404 of POST /inventory/{id}/remove mean the map is out of date: Vietnamese text (shown as a form-level message,
 * hence status 409) and `stale` so the caller reloads. Anything else is returned unchanged.
 */
const REMOVE_CONFLICTS: Readonly<Record<string, string>> = {
  OPERATION_NOT_IN_TASKS: 'Phiếu không có việc nào cho phép rút hộp này ở ngăn này (ví dụ hộp chưa hết hạn mà việc chỉ là rút hộp hết hạn). Dữ liệu đã tải lại.',
  WORK_ORDER_NOT_IN_PROGRESS: 'Phiếu không còn ở trạng thái đang thực hiện. Dữ liệu đã tải lại.',
  WORK_ORDER_OTHER_MACHINE: 'Phiếu đã chọn thuộc máy khác. Dữ liệu đã tải lại.',
}
/** 400 of the removal (#89/#93) that are not about a field. */
export const REMOVE_INVALID: Readonly<Record<string, string>> = {
  WORK_ORDER_REQUIRED: 'Rút hộp phải gắn với phiếu bạn đang thực hiện cho máy này.',
  REASON_MISMATCH: 'Lý do không khớp với việc của phiếu. Dữ liệu đã tải lại; thử lại.',
  NOTE_REQUIRED: 'Việc rút hộp hỏng cần ghi chú hộp hỏng thế nào.',
}
export function describeRemoveError(error: unknown): { error: unknown; stale: boolean } {
  const code = error instanceof ApiError ? /^([A-Z][A-Z0-9_]{2,}):/.exec(error.message)?.[1] : undefined
  if (error instanceof ApiError && error.status === 409 && code && REMOVE_CONFLICTS[code]) return { error: new ApiError(409, REMOVE_CONFLICTS[code]), stale: true }
  if (error instanceof ApiError && error.status === 409) return { error: new ApiError(409, REMOVE_STALE), stale: true }
  if (error instanceof ApiError && error.status === 404) return { error: new ApiError(409, REMOVE_GONE), stale: true }
  return { error, stale: false }
}
