// Mock of GET /inventory/batch-stock and /inventory/batch-stock/summary (draft, BE spec 9c): what is left in the
// warehouse of each batch = declared quantity minus the boxes loaded into machines, with where the loaded boxes are now.
import type { BatchStockSummaryV, BatchStockV } from '../drafts/batch-stock'
import { MockHttpError, ok, paginate } from './http.ts'
import type { Route } from './handlers.ts'
import type { MockStore } from './seed.ts'

const DAY_MS = 86_400_000
const IN_MACHINE = new Set(['AVAILABLE', 'RESERVED', 'EXPIRED', 'DISPENSE_FAILED'])
const FILTERS = ['IN_STOCK', 'EMPTY', 'EXPIRED_IN_STOCK']

function route(method: string, template: string, policy: Route['policy'], handle: Route['handle']): Route {
  return { method, pattern: new RegExp(`^${template}/?$`), policy, handle }
}

/** Every batch with its counts, `productId` filter applied. */
export function batchStockRows(store: MockStore, now: number, productId?: string | null): BatchStockV[] {
  return store.batches.filter(batch => !productId || batch.productId === productId).map(batch => {
    const items = store.items.filter(item => item.batchId === batch.id)
    const count = (test: (status: string) => boolean) => items.filter(item => test(item.status)).length
    const product = store.products.find(candidate => candidate.id === batch.productId)
    return {
      batchId: batch.id, batchCode: batch.batchCode, productId: batch.productId,
      productSku: product?.sku ?? batch.productSku ?? '', productName: product?.name ?? batch.productName ?? '',
      manufacturedAt: batch.manufacturedAt ?? batch.createdAt, expiresAt: batch.expiresAt,
      expired: Date.parse(batch.expiresAt) <= now,
      declared: batch.quantity, loaded: items.length,
      inMachine: count(status => IN_MACHINE.has(status)), sold: count(status => status === 'SOLD'), removed: count(status => status === 'REMOVED'),
      remaining: Math.max(0, batch.quantity - items.length),
    }
  })
}

export function batchStockSummary(rows: readonly BatchStockV[], now: number): BatchStockSummaryV {
  const usable = rows.filter(row => !row.expired && row.remaining > 0)
  return {
    asOf: new Date(now).toISOString(),
    batchesInStock: usable.length,
    boxesInStock: usable.reduce((sum, row) => sum + row.remaining, 0),
    boxesExpiringSoon: usable.filter(row => Date.parse(row.expiresAt) - now <= 2 * DAY_MS).reduce((sum, row) => sum + row.remaining, 0),
    boxesExpired: rows.filter(row => row.expired).reduce((sum, row) => sum + row.remaining, 0),
  }
}

export const batchStockRoutes: Route[] = [
  route('GET', '/inventory/batch-stock', { permission: 'INVENTORY_READ' }, ctx => {
    const stock = ctx.query.get('stock')
    if (stock && !FILTERS.includes(stock)) throw new MockHttpError(400, 'Validation Failed', { stock: `must be one of ${FILTERS.join(', ')}` })
    const rows = batchStockRows(ctx.store, ctx.now, ctx.query.get('productId')).filter(row =>
      !stock || (stock === 'IN_STOCK' ? !row.expired && row.remaining > 0 : stock === 'EMPTY' ? row.remaining === 0 : row.expired && row.remaining > 0))
    return ok(paginate(rows, ctx.query, {
      sorts: { expiresAt: row => row.expiresAt, remaining: row => row.remaining, batchCode: row => row.batchCode, createdAt: row => row.manufacturedAt },
      defaultSort: 'expiresAt,asc',
    }))
  }),
  route('GET', '/inventory/batch-stock/summary', { permission: 'INVENTORY_READ' }, ctx =>
    ok(batchStockSummary(batchStockRows(ctx.store, ctx.now, ctx.query.get('productId')), ctx.now))),
]
