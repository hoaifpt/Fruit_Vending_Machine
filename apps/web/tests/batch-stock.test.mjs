import test from 'node:test'
import assert from 'node:assert/strict'
import { configureClient } from '../src/api/client.ts'
import { authApi, batchesApi, inventoryApi } from '../src/api/resources.ts'
import { createMockFetcher, parseSelection } from '../src/api/mock/fetcher.ts'
import { MOCK_ACCOUNTS, MOCK_PASSWORDS } from '../src/api/mock/seed.ts'
import { BATCH_STOCK_SORT, batchStockQuery, readBatchStockFilters, stockView } from '../src/admin/batch-stock.ts'
import { canOpen, matchRoute } from '../src/admin/routes.ts'

const NOW = Date.parse('2026-12-13T03:00:00Z')
const DAY = 86_400_000
const row = (patch = {}) => ({
  batchId: 'b', batchCode: 'LO-1', productId: 'p', productSku: 'SP', productName: 'Xoài', manufacturedAt: new Date(NOW - DAY).toISOString(),
  expiresAt: new Date(NOW + 10 * DAY).toISOString(), expired: false, declared: 20, loaded: 8, inMachine: 5, sold: 2, removed: 1, remaining: 12, ...patch,
})

test('stock of a batch: what is left in the warehouse out of the declared quantity, and what to do', () => {
  const ok = stockView(row(), NOW)
  assert.deepEqual([ok.text, ok.percent, ok.tone], ['12 / 20 hộp', 60, 'ok'])
  assert.match(ok.note, /Còn 12 hộp chưa nạp/)
  assert.equal(ok.loadedText, 'Đã nạp 8 hộp: 5 trên máy · 2 đã bán · 1 đã rút')
  assert.equal(stockView(row({ expiresAt: new Date(NOW + DAY).toISOString() }), NOW).tone, 'soon')
  const expired = stockView(row({ expired: true, expiresAt: new Date(NOW - DAY).toISOString() }), NOW)
  assert.equal(expired.tone, 'expired')
  assert.match(expired.note, /cần hủy/)
  const empty = stockView(row({ loaded: 20, remaining: 0 }), NOW)
  assert.deepEqual([empty.tone, empty.percent], ['empty', 0])
  assert.equal(stockView(row({ loaded: 0, inMachine: 0, sold: 0, removed: 0, remaining: 20 }), NOW).loadedText, 'Chưa nạp hộp nào vào máy.')
})

test('filters: product id, stock state and sort from the URL; first expiring first by default', () => {
  const filters = readBatchStockFilters(new URLSearchParams('stock=EXPIRED_IN_STOCK&productId=bad&page=2'))
  assert.deepEqual(batchStockQuery(filters, 20), { page: 2, size: 20, productId: undefined, stock: 'EXPIRED_IN_STOCK', sort: 'expiresAt,asc' })
  assert.equal(readBatchStockFilters(new URLSearchParams('stock=NOPE')).stock, '')
  assert.equal(BATCH_STOCK_SORT.fallback, 'expiresAt,asc')
})

test('route: admin opens Kho lô hàng; staff (field work) does not', () => {
  const route = matchRoute('/admin/inventory/batches')
  assert.equal(route?.page, 'inventory-batches')
  assert.ok(canOpen(['ADMIN'], route))
  assert.ok(!canOpen(['STAFF'], route))
})

test('mock: warehouse stock follows creating a batch and loading boxes from it', async () => {
  let token = null
  const fetcher = createMockFetcher(parseSelection('all'), { getSearch: () => '', now: () => Date.now(), realFetch: async () => { throw new Error('no network') } })
  configureClient({ baseUrl: '', fetcher, getToken: () => token, onUnauthorized: () => {} })
  token = (await authApi.login({ email: MOCK_ACCOUNTS.admin, password: MOCK_PASSWORDS.admin })).accessToken
  const before = await inventoryApi.batchStockSummary({})
  const batch = await batchesApi.create({ productId: '40000000-0000-0000-0000-000000000001', manufacturedAt: new Date(Date.now() - DAY).toISOString(), expiresAt: new Date(Date.now() + 5 * DAY).toISOString(), quantity: 10 })
  const find = async () => (await inventoryApi.batchStock({ size: 100 })).content.find(item => item.batchId === batch.id)
  assert.deepEqual((({ declared, loaded, remaining }) => ({ declared, loaded, remaining }))(await find()), { declared: 10, loaded: 0, remaining: 10 })
  assert.equal((await inventoryApi.batchStockSummary({})).boxesInStock, before.boxesInStock + 10)
  await inventoryApi.load({ batchId: batch.id, slotId: '30000000-0000-0000-0000-000000000002', quantity: 3 })
  const after = await find()
  assert.deepEqual([after.loaded, after.inMachine, after.remaining], [3, 3, 7])
  assert.equal((await inventoryApi.batchStockSummary({})).boxesInStock, before.boxesInStock + 7)
  const inStock = await inventoryApi.batchStock({ stock: 'IN_STOCK', size: 100 })
  assert.ok(inStock.content.every(item => item.remaining > 0 && !item.expired))
  const rows = (await inventoryApi.batchStock({ size: 100 })).content
  assert.deepEqual(rows.map(item => item.expiresAt), [...rows.map(item => item.expiresAt)].sort(), 'first expiring first')
})
