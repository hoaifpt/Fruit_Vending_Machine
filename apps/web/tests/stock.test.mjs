// Đợt 2 ĐX-4: stock thresholds. The default threshold (ADMIN settings), each slot's own threshold and refill target,
// the stock map in one call (counts, below threshold, suggestion with its FEFO batch), the LOW_STOCK alert details, the
// restock suggestions following the refill target, and the FE rules (forms, map marks, deep links of the target pages).
import test from 'node:test'
import assert from 'node:assert/strict'
import { ApiError, configureClient } from '../src/api/client.ts'
import { alertsApi, authApi, inventorySettingsApi, restockApi, slotsApi, workOrdersApi } from '../src/api/resources.ts'
import { createMockFetcher, parseSelection } from '../src/api/mock/fetcher.ts'
import { MOCK_ACCOUNTS, MOCK_PASSWORDS } from '../src/api/mock/seed.ts'
import { DEFAULT_LOW_STOCK_THRESHOLD } from '../src/api/mock/stock.ts'
import { ValidationError } from '../src/admin/form-error.ts'
import { parseStockField, stockFieldText, updateSlotBody, validateSlot } from '../src/admin/machine-detail.ts'
import { isLowStock, loadMachineMap, lowStockText, mapColumns, summaryOfStock } from '../src/admin/inventory-map.ts'
import { parseThreshold, thresholdText } from '../src/admin/stock-settings.ts'
import { NEW_TICKET, newRestockPath, readNewTicket } from '../src/admin/tickets.ts'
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
  const values = { slotCode: 'A', capacity: '10', lowStockThreshold: '3', refillTarget: '8' }
  assert.deepEqual(validateSlot(values, 'edit'), {})
  assert.deepEqual(updateSlotBody(values), { capacity: 10, lowStockThreshold: 3, refillTarget: 8 })
  assert.deepEqual(updateSlotBody({ ...values, lowStockThreshold: ' ', refillTarget: '' }), { capacity: 10, lowStockThreshold: null, refillTarget: null })
  assert.deepEqual(updateSlotBody({ slotCode: 'A', capacity: '8' }), { capacity: 8 }, 'fields not on the form are not sent')
  assert.ok(validateSlot({ ...values, lowStockThreshold: '11' }, 'edit').lowStockThreshold, 'not above capacity')
  assert.ok(validateSlot({ ...values, refillTarget: '0' }, 'edit').refillTarget)
  assert.ok(validateSlot({ ...values, refillTarget: '2.5' }, 'edit').refillTarget)
  assert.throws(() => updateSlotBody({ ...values, refillTarget: '20' }), ValidationError)
  assert.deepEqual(parseStockField('0', 0, 10, 'x'), { value: 0 })
  assert.equal(stockFieldText(null), '')
  assert.equal(stockFieldText(4), '4')
})

test('default threshold: text and input', () => {
  assert.match(thresholdText({ defaultLowStockThreshold: 2 }), /còn 2 hộp/)
  assert.match(thresholdText({ defaultLowStockThreshold: 0 }), /hết hẳn/)
  assert.deepEqual(parseThreshold(' 5 '), { ok: true, value: 5 })
  assert.equal(parseThreshold('').ok, false)
  assert.equal(parseThreshold('-1').ok, false)
  assert.equal(parseThreshold('1001').ok, false)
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

test('map marks: below threshold only for an ACTIVE slot; summary shape from a stock-map row', () => {
  const row = { slotId: 's', columnCode: 'A', capacity: 10, status: 'ACTIVE', product: null, counts: { available: 1, reserved: 1, expired: 1, dispenseFailed: 0 }, sellable: 1,
    head: { status: 'AVAILABLE', expired: false }, lowerOpen: false, upperOpen: false, lowStockThreshold: 2, refillTarget: 8, suggestedQty: 8,
    suggestedBatch: { id: 'b', batchCode: 'L-1', expiresAt: '2026-12-10T00:00:00Z', quantity: 20 } }
  assert.equal(isLowStock(row), true)
  assert.equal(isLowStock({ ...row, sellable: 3 }), false)
  assert.equal(isLowStock({ ...row, status: 'INACTIVE' }), false)
  assert.equal(lowStockText({ lowStock: true, stock: row }), 'Sắp hết: còn 1 hộp bán được, ngưỡng 2. Gợi ý nạp 8 hộp lô L-1.')
  assert.equal(lowStockText({ lowStock: false, stock: row }), null)
  const summary = summaryOfStock(row, 'm', 'now')
  assert.equal(summary.occupiedCount, 3)
  assert.equal(summary.remainingCapacity, 7)
  assert.equal(summary.sellableCount, 1)
  assert.equal(summary.headStatus, 'AVAILABLE')
})

// ---- mock

test('default threshold: ADMIN reads and changes it, STAFF cannot, out of range is 400', async () => {
  const state = setup()
  await signIn(state, 'admin')
  const setting = await inventorySettingsApi.get()
  assert.equal(setting.defaultLowStockThreshold, DEFAULT_LOW_STOCK_THRESHOLD)
  const saved = await inventorySettingsApi.update({ defaultLowStockThreshold: 7 })
  assert.equal(saved.defaultLowStockThreshold, 7)
  assert.ok(saved.updatedAt)
  assert.ok(saved.updatedBy?.fullName, 'who changed it')
  await assert.rejects(inventorySettingsApi.update({ defaultLowStockThreshold: -1 }), status(400))
  await assert.rejects(inventorySettingsApi.update({ defaultLowStockThreshold: 1.5 }), status(400))
  const map = await slotsApi.stockMap(MACHINE_1)
  assert.ok(map.slots.filter(slot => slot.status === 'ACTIVE').every(slot => slot.lowStockThreshold === 7), 'slots without their own threshold use the default')
  await signIn(state, 'staff')
  await assert.rejects(inventorySettingsApi.get(), status(403))
  await assert.rejects(inventorySettingsApi.update({ defaultLowStockThreshold: 3 }), status(403))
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
  assert.equal(map.machine.id, MACHINE_1)
  const a2 = map.slots.find(row => row.slotId === A2)
  assert.equal(a2.lowStockThreshold, 6)
  assert.equal(a2.refillTarget, 8)
  assert.equal(a2.sellable, 6)
  assert.equal(a2.suggestedQty, 8, 'bowls expiring today come out first, then load to the target 8')
  assert.ok(a2.suggestedBatch?.batchCode, 'FEFO batch of the product')
  assert.equal(isLowStock(a2), true, '6 sellable at threshold 6')
  const a1 = map.slots.find(row => row.slotId === A1)
  assert.equal(a1.lowStockThreshold, DEFAULT_LOW_STOCK_THRESHOLD)
  assert.equal(isLowStock(a1), false)

  const alert = await alertsApi.get(ALERT_LOW_A2)
  assert.deepEqual({ sellable: alert.details.sellable, threshold: alert.details.threshold, suggestedQty: alert.details.suggestedQty }, { sellable: 6, threshold: 6, suggestedQty: 8 })
  assert.equal(alert.details.batchCode, a2.suggestedBatch.batchCode)

  // A1: 8 fresh bowls; threshold 8 and target 10 → LOAD 2 in the stock map and the restock suggestions alike.
  await slotsApi.update(MACHINE_1, A1, { capacity: 10, lowStockThreshold: 8, refillTarget: 10 })
  const a1Low = (await slotsApi.stockMap(MACHINE_1)).slots.find(row => row.slotId === A1)
  assert.equal(a1Low.suggestedQty, 2)
  const suggestions = await restockApi.suggestions(MACHINE_1)
  const bySlot = slotId => suggestions.slots.find(row => row.slotId === slotId)
  assert.deepEqual([bySlot(A1).suggestedAction, bySlot(A1).suggestedLoadQuantity], ['LOAD', 2])
  assert.deepEqual([bySlot(A2).suggestedAction, bySlot(A2).suggestedLoadQuantity], ['EMPTY_THEN_LOAD', 8], 'one rule for both screens')

  const back = await slotsApi.update(MACHINE_1, A2, { capacity: 10, lowStockThreshold: null, refillTarget: null })
  assert.equal(back.lowStockThreshold ?? null, null)
  assert.equal((await slotsApi.stockMap(MACHINE_1)).slots.find(row => row.slotId === A2).lowStockThreshold, DEFAULT_LOW_STOCK_THRESHOLD)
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
