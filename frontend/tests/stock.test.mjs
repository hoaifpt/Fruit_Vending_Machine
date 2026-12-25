// Đợt 2 ĐX-4: stock thresholds. The default threshold (ADMIN settings), each slot's own threshold and refill target,
// the stock map in one call (counts, below threshold, suggestion with its FEFO batch), the LOW_STOCK alert details, the
// restock suggestions following the refill target, and the FE rules (forms, map marks, deep links of the target pages).
import test from 'node:test'
import assert from 'node:assert/strict'
import { ApiError, configureClient } from '../src/api/client.ts'
import { alertsApi, authApi, inventorySettingsApi, optionsApi, restockApi, slotsApi, workOrdersApi } from '../src/api/resources.ts'
import { createMockFetcher, parseSelection } from '../src/api/mock/fetcher.ts'
import { MOCK_ACCOUNTS, MOCK_PASSWORDS } from '../src/api/mock/seed.ts'
import { DEFAULT_LOW_STOCK_THRESHOLD } from '../src/api/mock/stock.ts'
import { ValidationError } from '../src/admin/form-error.ts'
import { parseStockField, stockFieldText, updateSlotBody, validateSlot } from '../src/admin/machine-detail.ts'
import { buildColumns, columnSaleText, isLowStock, loadMachineMap, lowStockText, mapColumns, summaryOfStock } from '../src/admin/inventory-map.ts'
import { STOCK_THRESHOLD_LIMITS, THRESHOLD_STALE, parseThreshold, thresholdBody, thresholdError, thresholdText } from '../src/admin/stock-settings.ts'
import { NEW_TICKET, machineBlock, newRestockPath, readNewTicket } from '../src/admin/tickets.ts'
import { focusCandidate, readRefundFilters } from '../src/admin/refunds.ts'

const id = (prefix, n) => `${prefix}-0000-0000-0000-${String(n).padStart(12, '0')}`
const MACHINE_1 = id('20000000', 1)
const A1 = id('30000000', 1), A2 = id('30000000', 2)
const ALERT_LOW_A2 = id('60000000', 5)
const NOW = Date.parse('2026-12-04T03:00:00Z')

function setup() {
  const state = { token: null, clock: NOW }
  const fetcher = createMockFetcher(parseSelection('all'), { now: () => state.clock, getSearch: () => '' })
  configureClient({ baseUrl: '', fetcher, getToken: () => state.token, onUnauthorized: () => {} })
  return state
}
async function signIn(state, account) {
  state.token = (await authApi.login({ email: MOCK_ACCOUNTS[account], password: MOCK_PASSWORDS[account] })).accessToken
}
const status = code => error => error instanceof ApiError && error.status === code

// ---- pure rules

test('slot form: threshold 0..capacity, target 1..capacity, empty means the default', () => {
  const values = { capacity: '10', lowStockThreshold: '3', refillTarget: '8' }
  assert.deepEqual(validateSlot(values), {})
  assert.deepEqual(updateSlotBody(values), { capacity: 10, lowStockThreshold: 3, refillTarget: 8 })
  assert.deepEqual(updateSlotBody({ ...values, lowStockThreshold: ' ', refillTarget: '' }), { capacity: 10, lowStockThreshold: null, refillTarget: null })
  assert.deepEqual(updateSlotBody({ capacity: '8' }), { capacity: 8 }, 'fields not on the form are not sent')
  assert.ok(validateSlot({ ...values, lowStockThreshold: '11' }).lowStockThreshold, 'not above capacity')
  assert.ok(validateSlot({ ...values, refillTarget: '0' }).refillTarget)
  assert.ok(validateSlot({ ...values, refillTarget: '2.5' }).refillTarget)
  assert.throws(() => updateSlotBody({ ...values, refillTarget: '20' }), ValidationError)
  assert.deepEqual(parseStockField('0', 0, 10, 'x'), { value: 0 })
  assert.equal(stockFieldText(null), '')
  assert.equal(stockFieldText(4), '4')
})

test('default threshold: text and input', () => {
  assert.match(thresholdText({ defaultLowStockThreshold: 2 }), /2 hộp/)
  assert.match(thresholdText({ defaultLowStockThreshold: 0 }), /0 hộp/)
  assert.deepEqual(parseThreshold(' 5 '), { ok: true, value: 5 })
  assert.equal(parseThreshold('').ok, false)
  assert.equal(parseThreshold('-1').ok, false)
  // The backend takes 0..100 and the version last read (UpdateInventorySettingsRequest).
  assert.deepEqual(STOCK_THRESHOLD_LIMITS, { min: 0, max: 100 })
  assert.deepEqual(parseThreshold('100'), { ok: true, value: 100 })
  assert.deepEqual(parseThreshold('101'), { ok: false, message: 'Ngưỡng tối đa 100 hộp.' })
  assert.deepEqual(thresholdBody({ defaultLowStockThreshold: 2, version: 3 }, 5), { defaultLowStockThreshold: 5, version: 3 })
  assert.equal(thresholdBody({ defaultLowStockThreshold: 2, version: 3 }, 2), undefined, 'nothing changed')
  assert.equal(thresholdError(new ApiError(409, 'CONCURRENT_UPDATE')).message, THRESHOLD_STALE)
  const other = new ApiError(400, 'x')
  assert.equal(thresholdError(other), other)
})

test('a machine that is INACTIVE takes no work order; one that never connected takes no restock', async () => {
  const seen = '2026-12-04T02:00:00Z'
  assert.equal(machineBlock(undefined, 'RESTOCK'), '')
  for (const status of ['ACTIVE', 'MAINTENANCE']) {
    assert.equal(machineBlock({ status, lastSeenAt: seen }, 'RESTOCK'), '', 'silent for hours is still fine: the job can be planned')
    assert.match(machineBlock({ status, lastSeenAt: null }, 'RESTOCK'), /chưa từng kết nối.*kết nối trước\.$/)
    assert.equal(machineBlock({ status, lastSeenAt: null }, 'MAINTENANCE'), '')
  }
  assert.match(machineBlock({ status: 'INACTIVE', lastSeenAt: null }, 'RESTOCK'), /chưa từng kết nối.*Bảo trì hoặc Hoạt động/)
  for (const type of ['RESTOCK', 'MAINTENANCE', 'INCIDENT']) assert.match(machineBlock({ status: 'INACTIVE', lastSeenAt: seen }, type), /Ngừng hoạt động/)

  const state = setup()
  await signIn(state, 'admin')
  assert.deepEqual((await optionsApi.machines({})).map(row => row.code).sort(), ['DEV-MACHINE-01', 'DEV-MACHINE-02'], 'the picker leaves the INACTIVE machine out')
  await assert.rejects(workOrdersApi.create({ type: 'RESTOCK', machineId: id('20000000', 3), title: 'Nạp', priority: 'NORMAL' }), status(409))
})

test('deep links: the restock sheet filled in, the refund candidate brought forward', () => {
  assert.equal(newRestockPath('m-1', 'a-1'), '/admin/tickets?new=restock&machineId=m-1&alertId=a-1')
  assert.equal(newRestockPath('m-1'), '/admin/tickets?new=restock&machineId=m-1')
  const linked = readNewTicket(new URLSearchParams(`new=restock&machineId=${MACHINE_1}&alertId=${ALERT_LOW_A2}`))
  assert.deepEqual(linked, { initial: { ...NEW_TICKET, type: 'RESTOCK', machineId: MACHINE_1 }, alertId: ALERT_LOW_A2 })
  assert.equal(readNewTicket(new URLSearchParams('machineId=x')), null)
  assert.equal(readNewTicket(new URLSearchParams('new=restock&machineId=nope')).initial.machineId, '', 'a bad id is dropped')
  const payment = id('70000000', 9)
  assert.equal(readRefundFilters(new URLSearchParams(`paymentId=${payment}`)).paymentId, payment)
  assert.equal(readRefundFilters(new URLSearchParams('paymentId=bad')).paymentId, '')
  const rows = [{ paymentId: 'a' }, { paymentId: 'b' }, { paymentId: 'c' }]
  assert.deepEqual(focusCandidate(rows, 'c'), { rows: [rows[2], rows[0], rows[1]], found: rows[2] })
  assert.deepEqual(focusCandidate(rows, 'z'), { rows, found: undefined })
  assert.deepEqual(focusCandidate(rows, ''), { rows, found: undefined })
})

test('map marks: below threshold only for an ACTIVE slot; summary shape from a stock-map row (api.yaml StockMapSlot)', () => {
  // Shape of the real GET /machines/{id}/stock-map (issue #110): counts.sellable, effective threshold and target, slotCode.
  const row = { slotId: 's', slotCode: 'A', capacity: 10, status: 'ACTIVE', lowStockThreshold: null, effectiveLowStockThreshold: 2, refillTarget: 8, effectiveRefillTarget: 8,
    lowerOpen: false, upperOpen: false, headReady: true, counts: { available: 1, reserved: 1, expired: 1, dispenseFailed: 0, sellable: 1 },
    head: { itemId: 'i', status: 'AVAILABLE', productId: 'p', productName: 'Táo', batchCode: 'L-1', expiresAt: '2026-12-20T00:00:00Z' }, products: [{ productId: 'p', name: 'Táo', count: 3 }] }
  assert.equal(isLowStock(row), true, 'no belowThreshold: sellable 1 at threshold 2')
  assert.equal(isLowStock({ ...row, counts: { ...row.counts, sellable: 3 } }), false)
  assert.equal(isLowStock({ ...row, status: 'INACTIVE' }), false)
  assert.equal(isLowStock({ ...row, belowThreshold: false }), false, 'the backend flag wins')
  assert.equal(isLowStock({ ...row, counts: { ...row.counts, sellable: 9 }, belowThreshold: true }), true)
  assert.equal(lowStockText({ lowStock: true, stock: row }), 'Sắp hết: còn 1 hộp bán được, ngưỡng 2. Nạp thêm được 5 hộp tới mức mục tiêu.')
  assert.equal(lowStockText({ lowStock: true, stock: { ...row, effectiveRefillTarget: 3 } }), 'Sắp hết: còn 1 hộp bán được, ngưỡng 2.')
  assert.equal(lowStockText({ lowStock: false, stock: row }), null)
  const summary = summaryOfStock(row, 'm', '2026-12-15T00:00:00Z')
  assert.equal(summary.occupiedCount, 3)
  assert.equal(summary.remainingCapacity, 7)
  assert.equal(summary.sellableCount, 1, 'read from counts.sellable (L2 of the manual test: was 0)')
  assert.equal(summary.headStatus, 'AVAILABLE')
  assert.equal(summary.headExpired, false)
  assert.equal(summaryOfStock(row, 'm', '2026-12-21T00:00:00Z').headExpired, true, 'head past its date at generatedAt')
})

test('L2 of the manual test: a full column the server counts sellable is "Đang bán"; headReady false and open gates say why not', () => {
  const slot = { id: 's', slotCode: 'A', capacity: 6, status: 'ACTIVE' }
  const items = Array.from({ length: 4 }, (_, index) => ({ id: `i${index}`, slotId: 's', status: 'AVAILABLE', expired: false, loadedAt: `2026-12-15T00:0${index}:00Z`, expiresAt: '2026-12-20T00:00:00Z' }))
  const row = { slotId: 's', slotCode: 'A', capacity: 6, status: 'ACTIVE', effectiveLowStockThreshold: 2, effectiveRefillTarget: 6, belowThreshold: false, lowerOpen: false, upperOpen: false, headReady: true,
    counts: { available: 4, reserved: 0, expired: 0, dispenseFailed: 0, sellable: 4 }, head: { itemId: 'i0', status: 'AVAILABLE', expiresAt: '2026-12-20T00:00:00Z' } }
  const build = stockRow => buildColumns([slot], items, { s: { ok: true, summary: summaryOfStock(stockRow, 'm', '2026-12-15T07:09:00Z') } }, { machineStatus: 'ACTIVE', stock: { s: stockRow } })[0]
  const selling = build(row)
  assert.equal(selling.selling, true)
  assert.equal(selling.summary.sellableCount, 4)
  assert.equal(columnSaleText(selling), 'Đang bán.')
  const notReady = build({ ...row, headReady: false, counts: { ...row.counts, sellable: 0 } })
  assert.equal(notReady.selling, false)
  assert.match(columnSaleText(notReady), /chưa có hộp ở vị trí bán.*đóng ngăn dưới trước.*“Đóng tất cả”/)
  assert.match(columnSaleText(build({ ...row, upperOpen: true, counts: { ...row.counts, sellable: 0 } })), /cổng của ngăn đang mở/)
  assert.doesNotMatch(columnSaleText(build({ ...row, counts: { ...row.counts, sellable: 0 } })), /có thể đang ngừng bán/, 'no guessing')
})

// ---- mock

test('default threshold: ADMIN reads and changes it, STAFF cannot, out of range is 400', async () => {
  const state = setup()
  await signIn(state, 'admin')
  const setting = await inventorySettingsApi.get()
  assert.equal(setting.defaultLowStockThreshold, DEFAULT_LOW_STOCK_THRESHOLD)
  const saved = await inventorySettingsApi.update({ defaultLowStockThreshold: 7, version: setting.version })
  assert.equal(saved.defaultLowStockThreshold, 7)
  assert.equal(saved.version, setting.version + 1)
  assert.ok(saved.updatedAt)
  await assert.rejects(inventorySettingsApi.update({ defaultLowStockThreshold: 8 }), status(400), 'version is required')
  await assert.rejects(inventorySettingsApi.update({ defaultLowStockThreshold: 8, version: setting.version }), status(409), 'stale version')
  assert.equal((await inventorySettingsApi.update({ defaultLowStockThreshold: 7, version: saved.version })).version, saved.version, 'same value: version unchanged')
  await assert.rejects(inventorySettingsApi.update({ defaultLowStockThreshold: 101, version: saved.version }), status(400))
  assert.ok(saved.updatedBy?.fullName, 'who changed it')
  await assert.rejects(inventorySettingsApi.update({ defaultLowStockThreshold: -1, version: saved.version }), status(400))
  await assert.rejects(inventorySettingsApi.update({ defaultLowStockThreshold: 1.5, version: saved.version }), status(400))
  const map = await slotsApi.stockMap(MACHINE_1)
  assert.ok(map.slots.filter(slot => slot.status === 'ACTIVE').every(slot => slot.effectiveLowStockThreshold === 7), 'slots without their own threshold use the default')
  await signIn(state, 'staff')
  await assert.rejects(inventorySettingsApi.get(), status(403))
  await assert.rejects(inventorySettingsApi.update({ defaultLowStockThreshold: 3, version: saved.version }), status(403))
})

test('slot threshold and refill target: saved, used by the stock map, the alert details and the suggestions', async () => {
  const state = setup()
  await signIn(state, 'admin')
  await assert.rejects(slotsApi.update(MACHINE_1, A2, { capacity: 10, lowStockThreshold: 11 }), status(400))
  await assert.rejects(slotsApi.update(MACHINE_1, A2, { capacity: 10, refillTarget: 0 }), status(400))
  const slot = await slotsApi.update(MACHINE_1, A2, { capacity: 10, lowStockThreshold: 6, refillTarget: 8 })
  assert.equal(slot.lowStockThreshold, 6)
  assert.equal(slot.refillTarget, 8)

  const map = await slotsApi.stockMap(MACHINE_1)
  assert.equal(map.machineId, MACHINE_1)
  assert.ok(map.generatedAt)
  const a2 = map.slots.find(row => row.slotId === A2)
  assert.deepEqual([a2.lowStockThreshold, a2.effectiveLowStockThreshold, a2.refillTarget, a2.effectiveRefillTarget], [6, 6, 8, 8])
  assert.equal(a2.counts.sellable, 6)
  assert.equal(a2.belowThreshold, true)
  assert.equal(isLowStock(a2), true, '6 sellable at threshold 6')
  const a1 = map.slots.find(row => row.slotId === A1)
  assert.deepEqual([a1.lowStockThreshold, a1.effectiveLowStockThreshold], [null, DEFAULT_LOW_STOCK_THRESHOLD])
  assert.equal(isLowStock(a1), false)

  const alert = await alertsApi.get(ALERT_LOW_A2)
  assert.deepEqual({ sellable: alert.details.sellable, threshold: alert.details.threshold, suggestedQty: alert.details.suggestedQty }, { sellable: 6, threshold: 6, suggestedQty: 8 },
    'bowls expiring today come out first, then load to the target 8')
  assert.ok(alert.details.batchCode, 'FEFO batch of the product')

  // A1: 8 fresh bowls; threshold 8 and target 10 → LOAD 2 in the restock suggestions.
  await slotsApi.update(MACHINE_1, A1, { capacity: 10, lowStockThreshold: 8, refillTarget: 10 })
  const a1Low = (await slotsApi.stockMap(MACHINE_1)).slots.find(row => row.slotId === A1)
  assert.equal(lowStockText({ lowStock: isLowStock(a1Low), stock: a1Low }), 'Sắp hết: còn 8 hộp bán được, ngưỡng 8. Nạp thêm được 2 hộp tới mức mục tiêu.')
  const suggestions = await restockApi.suggestions(MACHINE_1)
  const bySlot = slotId => suggestions.slots.find(row => row.slotId === slotId)
  assert.deepEqual([bySlot(A1).suggestedAction, bySlot(A1).suggestedLoadQuantity], ['LOAD', 2])
  assert.deepEqual([bySlot(A2).suggestedAction, bySlot(A2).suggestedLoadQuantity], ['EMPTY_THEN_LOAD', 8], 'one rule for both screens')

  const back = await slotsApi.update(MACHINE_1, A2, { capacity: 10, lowStockThreshold: null, refillTarget: null })
  assert.equal(back.lowStockThreshold ?? null, null)
  assert.equal((await slotsApi.stockMap(MACHINE_1)).slots.find(row => row.slotId === A2).effectiveLowStockThreshold, DEFAULT_LOW_STOCK_THRESHOLD)
})

test('the inventory map loads the stock in one call and marks the slots below threshold', async () => {
  const state = setup()
  await signIn(state, 'admin')
  await slotsApi.update(MACHINE_1, A2, { capacity: 10, lowStockThreshold: 6 })
  const map = await loadMachineMap(MACHINE_1)
  assert.ok(map.stock[A2], 'rows from stock-map')
  const columns = mapColumns(map)
  const a2 = columns.find(column => column.slot.id === A2)
  assert.equal(a2.lowStock, true)
  assert.equal(a2.summary.sellableCount, 6)
  assert.equal(a2.outOfSync, false, 'the stock map agrees with the box list')
  assert.equal(columns.find(column => column.slot.id === A1).lowStock, false)
  assert.ok(columns.every(column => !column.outOfSync))
})

test('creating the restock job from the low-stock link links the alert', async () => {
  const state = setup()
  await signIn(state, 'admin')
  const order = await workOrdersApi.create({ type: 'RESTOCK', machineId: MACHINE_1, title: 'Nạp A2', restockLines: [{ slotId: A2, productId: id('40000000', 2), plannedQuantity: 2 }] })
  const linked = await workOrdersApi.linkAlert(order.id, ALERT_LOW_A2)
  assert.ok(linked.linkedAlerts.some(alert => alert.id === ALERT_LOW_A2), 'the LOW_STOCK alert is on the new job')
})
