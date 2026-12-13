// Rules of the "Kho lô hàng" tab of Tồn kho that do not need React: URL filters, the query of
// GET /inventory/batch-stock (draft, BE spec 9c) and how each batch's warehouse stock is shown. Unit-tested.
//
// Admin creates a batch with a declared quantity; staff loads its boxes into machines through restock work orders.
// What has not been loaded yet is still in the warehouse: remaining = declared - loaded (every loaded box counts,
// whatever happened to it later). Loaded boxes are then in a machine, sold or taken out.
import type { BatchStock, BatchStockFilter } from '../api/resources.ts'
import { expiryState } from '../lib/format.ts'
import { formatSort, oneOf, parseSort, uuidParam } from '../lib/table-query.ts'
import type { SortRule, SortState } from '../lib/table-query.ts'

export const BATCH_STOCK_FILTER_KEYS = ['productId', 'stock'] as const
/** `sort`: first expiring first by default (the batch to load first, FEFO). */
export const BATCH_STOCK_SORT: SortRule = { fields: ['expiresAt', 'remaining', 'batchCode', 'createdAt'], fallback: 'expiresAt,asc' }
export const STOCK_FILTERS: readonly { value: NonNullable<BatchStockFilter>; label: string }[] = [
  { value: 'IN_STOCK', label: 'Còn trong kho' },
  { value: 'EXPIRED_IN_STOCK', label: 'Hết hạn, còn trong kho (cần hủy)' },
  { value: 'EMPTY', label: 'Đã nạp hết' },
]

export interface BatchStockFilters { productId: string; stock: string; sort: SortState; page: number }

export function readBatchStockFilters(params: URLSearchParams): BatchStockFilters {
  const rawPage = Number(params.get('page') ?? 0)
  return {
    productId: uuidParam(params.get('productId')),
    stock: oneOf(params.get('stock'), STOCK_FILTERS.map(option => option.value)),
    sort: parseSort(params.get('sort'), BATCH_STOCK_SORT),
    page: Number.isInteger(rawPage) && rawPage > 0 ? rawPage : 0,
  }
}

export function batchStockQuery(filters: BatchStockFilters, size: number) {
  return {
    page: filters.page, size, productId: filters.productId || undefined,
    stock: (filters.stock || undefined) as BatchStockFilter, sort: formatSort(filters.sort),
  }
}

const count = new Intl.NumberFormat('vi-VN')
export const boxes = (value: number) => `${count.format(value)} hộp`

export type StockTone = 'expired' | 'soon' | 'empty' | 'ok'
export interface StockView {
  /** "12 / 20 hộp": still in the warehouse out of the declared quantity. */
  text: string
  /** Share of the declared quantity still in the warehouse, 0 to 100. */
  percent: number
  tone: StockTone
  /** What to do about it, in one sentence. */
  note: string
  /** Where the loaded boxes are now. */
  loadedText: string
}

/** How one batch's warehouse stock is shown. */
export function stockView(row: BatchStock, now = Date.now()): StockView {
  const remaining = Math.max(0, row.remaining)
  const percent = row.declared > 0 ? Math.min(100, Math.round((remaining / row.declared) * 100)) : 0
  const expiry = expiryState(row.expiresAt, now)
  const tone: StockTone = remaining === 0 ? 'empty' : row.expired || expiry === 'expired' ? 'expired' : expiry === 'soon' ? 'soon' : 'ok'
  const note = {
    empty: row.loaded > row.declared ? 'Đã nạp hết, vượt số khai báo.' : 'Đã nạp hết vào máy, kho không còn hộp của lô này.',
    expired: `Lô đã hết hạn: ${boxes(remaining)} còn trong kho không nạp được nữa, cần hủy.`,
    soon: `Sắp hết hạn: ưu tiên nạp ${boxes(remaining)} này trước.`,
    ok: `Còn ${boxes(remaining)} chưa nạp vào máy.`,
  }[tone]
  const loadedText = row.loaded
    ? `Đã nạp ${boxes(row.loaded)}: ${count.format(row.inMachine)} trên máy · ${count.format(row.sold)} đã bán · ${count.format(row.removed)} đã rút`
    : 'Chưa nạp hộp nào vào máy.'
  return { text: `${count.format(remaining)} / ${count.format(row.declared)} hộp`, percent, tone, note, loadedText }
}
