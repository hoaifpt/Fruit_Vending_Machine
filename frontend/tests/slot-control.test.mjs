// Đợt 4 (ĐX-5, ĐX-9): the six gate buttons of "Điều khiển ngăn" (src/admin/slot-control.ts) and the mock that plays
// the backend: fill (Mở/Đóng ngăn trên with the bowls loaded), out (Mở/Đóng tất cả with the bowls taken out), a stuck
// bowl (Mở/Đóng ngăn dưới, handed to the customer or thrown away), no check-out or activation while a gate is open,
// "Cổng mở quá 15 phút"; the short pickers (/…/options?q, at most 20 rows) and the paged work order history.
import test from 'node:test'
import assert from 'node:assert/strict'
import { ApiError, configureClient } from '../src/api/client.ts'
import { toOptionRow, authApi, batchesApi, inventoryApi, machinesApi, maintenanceCommandsApi, notificationsApi, optionsApi, ordersApi, slotsApi, workOrderTasksApi, workOrdersApi } from '../src/api/resources.ts'
import { createMockFetcher, parseSelection } from '../src/api/mock/fetcher.ts'
import { MOCK_ACCOUNTS, MOCK_PASSWORDS } from '../src/api/mock/seed.ts'
import { createAttempts } from '../src/admin/maintenance-commands.ts'
import { assigneeOptions } from '../src/admin/options.ts'
import { jamClearedText } from '../src/admin/work-order-tasks.ts'
import {
  GATE_OPEN_LIMIT_MS, buttonState, canFeed, openGatesText, pairsOfTask, closeKindOf, closeRecordText, gateCommandBody, gateOpenTooLong, gatesOf, sendGateCommand, validateJam, validateLoads,
  validateRemove,
} from '../src/admin/slot-control.ts'
import { DELIVERED_MANUALLY_LABEL, manualHandoverText } from '../src/admin/order-detail.ts'
import { checkInWork, checkOutWork } from './helpers.mjs'

const id = (prefix, n) => `${prefix}-0000-0000-0000-${String(n).padStart(12, '0')}`
const MACHINE_1 = id('20000000', 1)
const MACHINE_2 = id('20000000', 2)
const M1_A1 = id('30000000', 1)
const M1_B1 = id('30000000', 3)
const M2_A1 = id('30000000', 4)
const STAFF = id('11000000', 2)
const STUCK_ORDER = id('93000000', 1)
// Staff's seeded WO 3 on machine 01 (legacyColumnScope: no task needed).
const WO3 = id('61000000', 3)

function setup() {
  const state = { token: null, clock: Date.parse('2026-12-08T03:00:00Z') }
  const fetcher = createMockFetcher(parseSelection('all'), { now: () => state.clock })
  configureClient({ baseUrl: '', fetcher, getToken: () => state.token, onUnauthorized: () => {} })
  return { state, fetcher }
}
async function signIn(state, account) {
  state.token = (await authApi.login({ email: MOCK_ACCOUNTS[account], password: MOCK_PASSWORDS[account] })).accessToken
}
async function rejects(promise, status, check) {
  await assert.rejects(promise, error => error instanceof ApiError && error.status === status && (!check || check(error)))
}
let keyN = 0
const key = () => `gate-key-${String(++keyN).padStart(4, '0')}`
const slotOf = async (machineId, slotId) => (await slotsApi.list(machineId, { page: 0, size: 20 })).content.find(slot => slot.id === slotId)
/** Sends one button press and lets the machine finish it (PENDING → COMPLETED in 4 s). */
async function press(state, machineId, slotId, body) {
  const sent = await maintenanceCommandsApi.gate(machineId, slotId, body, key())
  state.clock += 4_000
  const done = await maintenanceCommandsApi.get(sent.id)
  assert.equal(done.status, 'COMPLETED', `${body.operation} completes`)
  return done
}

// ---- pure rules

test('gatesOf: reads lowerOpen / upperOpen only (columnOpen / refillGateOpen are gone)', () => {
  assert.deepEqual(gatesOf(undefined), { lower: false, upper: false })
  assert.deepEqual(gatesOf({ lowerOpen: true, upperOpen: false }), { lower: true, upper: false })
  assert.deepEqual(gatesOf({ lowerOpen: true, upperOpen: true }), { lower: true, upper: true })
  assert.deepEqual(gatesOf({ columnOpen: true, refillGateOpen: true }), { lower: false, upper: false })
  const now = Date.parse('2026-12-08T03:00:00Z')
  const opened = new Date(now - GATE_OPEN_LIMIT_MS).toISOString()
  assert.equal(gateOpenTooLong({ upperOpen: true, gateOpenedAt: opened }, now), true)
  assert.equal(gateOpenTooLong({ upperOpen: true, gateOpenedAt: opened }, now - 1), false)
  assert.equal(gateOpenTooLong({ gateOpenedAt: opened }, now), false, 'closed gates never alarm')
})

test('buttonState: an open is blocked with a reason, a close never is', () => {
  const closed = { lower: false, upper: false }
  const summary = { occupiedCount: 3, reservedCount: 0, remainingCapacity: 2 }
  assert.deepEqual(buttonState('OPEN_UPPER', closed, summary), {})
  assert.match(buttonState('OPEN_UPPER', { lower: false, upper: true }, summary).blocked, /trên đã mở/)
  assert.match(buttonState('OPEN_LOWER', closed, { ...summary, reservedCount: 1 }).blocked, /đang giữ/)
  // Đợt 4 (luồng staff): an empty or full column does not lock the buttons.
  assert.deepEqual(buttonState('OPEN_ALL', closed, { ...summary, occupiedCount: 0 }), {})
  assert.deepEqual(buttonState('OPEN_UPPER', closed, { ...summary, remainingCapacity: 0 }), {})
  assert.deepEqual(buttonState('CLOSE_UPPER', closed, summary), { next: false })
  assert.deepEqual(buttonState('CLOSE_UPPER', { lower: false, upper: true }, summary), { next: true })
  assert.deepEqual(buttonState('CLOSE_ALL', { lower: true, upper: false }, summary), { next: false })
  assert.deepEqual(['CLOSE_LOWER', 'CLOSE_UPPER', 'CLOSE_ALL', 'OPEN_ALL'].map(closeKindOf), ['jam', 'load', 'remove', null])
  // Đợt 4 (luồng staff): every task shows all six buttons: trên, dưới, tất cả.
  for (const type of ['REMOVE_EXPIRED', 'REMOVE_JAMMED', 'REMOVE_DAMAGED', 'GATE_SERVICE']) assert.deepEqual(pairsOfTask(type), ['UPPER', 'LOWER', 'ALL'])
})

test('validators of the close dialogs', () => {
  assert.deepEqual(validateRemove({ count: '0', reason: '', note: '' }, 3), {})
  assert.ok(validateRemove({ count: '4', reason: 'EXPIRED', note: '' }, 3).count)
  assert.ok(validateRemove({ count: '2', reason: '', note: '' }, 3).reason)
  assert.ok(validateRemove({ count: '2', reason: 'OTHER', note: ' ' }, 3).note)
  assert.ok(validateRemove({ count: 'x', reason: 'EXPIRED', note: '' }, 3).count)
  const rows = [{ label: 'Xoài', batchId: 'b1', quantity: '2' }, { label: 'Ổi', batchId: '', quantity: '1' }]
  assert.deepEqual(Object.keys(validateLoads(rows, 5)), ['batch.1'])
  assert.deepEqual(Object.keys(validateLoads([{ label: 'Xoài', batchId: 'b1', quantity: '6' }], 5)), ['total'])
  assert.deepEqual(Object.keys(validateLoads([{ label: 'Xoài', batchId: '', quantity: '' }], 5)), ['quantity.0'])
  assert.ok(validateJam({ outcome: '', orderId: '', note: '' }).outcome)
  assert.ok(validateJam({ outcome: 'HANDED', orderId: '', note: '' }).orderId)
  assert.deepEqual(validateJam({ outcome: 'REMOVED', orderId: '', note: '' }), {})
})

test('gateCommandBody: only the contract fields, one record per close', () => {
  const context = { workOrderId: 'wo', taskId: 't' }
  assert.deepEqual(gateCommandBody('OPEN_ALL', context), { operation: 'OPEN_ALL', workOrderId: 'wo', taskId: 't' })
  assert.deepEqual(gateCommandBody('CLOSE_ALL', { workOrderId: 'wo', reason: 'EXPIRED' }, { kind: 'remove', values: { count: '2', reason: 'OTHER', note: ' hỏng ' } }),
    { operation: 'CLOSE_ALL', workOrderId: 'wo', removedCount: 2, reason: 'EXPIRED', note: 'hỏng' }, 'the task reason wins; the note beside the count')
  assert.deepEqual(gateCommandBody('CLOSE_ALL', { workOrderId: 'wo' }, { kind: 'remove', values: { count: '0', reason: '', note: 'không có gì' } }),
    { operation: 'CLOSE_ALL', workOrderId: 'wo', note: 'không có gì' })
  assert.deepEqual(gateCommandBody('CLOSE_UPPER', { workOrderId: 'wo' }, { kind: 'load', rows: [{ lineId: 'l1', label: '', batchId: 'b', quantity: '3' }, { label: '', batchId: 'c', quantity: '0' }] }),
    { operation: 'CLOSE_UPPER', workOrderId: 'wo', loads: [{ lineId: 'l1', batchId: 'b', quantity: 3 }] })
  assert.deepEqual(gateCommandBody('CLOSE_LOWER', { workOrderId: 'wo' }, { kind: 'jam', values: { outcome: 'HANDED', orderId: 'o', note: '' } }),
    { operation: 'CLOSE_LOWER', workOrderId: 'wo', handedToCustomer: { orderId: 'o' } })
  assert.deepEqual(gateCommandBody('CLOSE_LOWER', { workOrderId: 'wo' }, { kind: 'jam', values: { outcome: 'REMOVED', orderId: '', note: 'dập' } }),
    { operation: 'CLOSE_LOWER', workOrderId: 'wo', removedCount: 1, reason: 'DISPENSE_FAILED', note: 'dập' }, 'no note inside a removed object (400 Unknown request field)')
  assert.deepEqual(gateCommandBody('CLOSE_LOWER', { workOrderId: 'wo' }, { kind: 'jam', values: { outcome: 'HANDED', orderId: 'o', note: 'khách nhận' } }),
    { operation: 'CLOSE_LOWER', workOrderId: 'wo', handedToCustomer: { orderId: 'o' }, note: 'khách nhận' })
  assert.deepEqual(gateCommandBody('CLOSE_LOWER', { workOrderId: 'wo' }, { kind: 'jam', values: { outcome: 'NONE', orderId: '', note: '' } }),
    { operation: 'CLOSE_LOWER', workOrderId: 'wo', removedCount: 0 }, 'BE #168: 0 puts the stuck bowl back for sale')
  assert.equal(closeRecordText({ handedToCustomer: { orderId: 'o', orderCode: 'OD-1' } }), 'giao tay cho khách đơn OD-1')
  assert.match(closeRecordText({ removed: { count: 2, reason: 'EXPIRED' } }), /^lấy ra 2 hộp/)
  assert.equal(closeRecordText({ operation: 'CLOSE_ALL', removedCount: 2 }), 'lấy ra 2 hộp', 'the backend answers removedCount, not removed')
  assert.equal(closeRecordText({ operation: 'CLOSE_LOWER', removedCount: 1, handedToOrderId: 'o' }), 'giao tay cho khách')
  assert.equal(closeRecordText({ operation: 'CLOSE_UPPER', removedCount: 0 }), '')
  assert.equal(closeRecordText({ loads: [{ batchId: 'b', batchCode: 'LOT-1', quantity: 3 }] }), 'nạp 3 hộp lô LOT-1')
})

test('"Đã giao tay" label of an order', () => {
  assert.equal(DELIVERED_MANUALLY_LABEL, 'Đã giao tay')
  assert.equal(manualHandoverText({}), '')
  assert.match(manualHandoverText({ deliveredManually: true, deliveredManuallyAt: '2026-12-08T03:00:00Z', deliveredManuallyBy: { fullName: 'Nhân viên vận hành' } }), /^Giao tay lúc .* bởi Nhân viên vận hành\.$/)
})

// ---- the mock, with the six buttons only

test('fill: Mở ngăn trên → nạp → Đóng ngăn trên records the bowls; the machine cannot go live while it is open', async () => {
  const { state } = setup()
  await signIn(state, 'admin')
  await machinesApi.setStatus(MACHINE_1, 'MAINTENANCE')
  const before = await slotsApi.summary(MACHINE_1, M1_A1)
  const productId = (await inventoryApi.list({ slotId: M1_A1, page: 0, size: 1 })).content[0]?.productId
  const batch = (await batchesApi.list({ page: 0, size: 100, sort: 'expiresAt,desc' })).content.find(row => row.productId === productId && Date.parse(row.expiresAt) > state.clock + 86_400_000)
  assert.ok(batch && before.remainingCapacity > 0, 'a loadable batch and free room')
  await signIn(state, 'staff')
  const attempts = createAttempts()
  await rejects(sendGateCommand(attempts, MACHINE_1, M1_A1, gateCommandBody('OPEN_UPPER', {})), 400)
  const opened = await sendGateCommand(attempts, MACHINE_1, M1_A1, gateCommandBody('OPEN_UPPER', { workOrderId: WO3 }))
  assert.equal(opened.operation, 'OPEN_UPPER')
  state.clock += 4_000
  assert.deepEqual(gatesOf(await slotOf(MACHINE_1, M1_A1)), { lower: false, upper: true })
  await rejects(maintenanceCommandsApi.gate(MACHINE_1, M1_A1, { operation: 'OPEN_UPPER', workOrderId: WO3 }, key()), 409, error => /GATE_ALREADY_OPEN/.test(error.message))
  await signIn(state, 'admin')
  await rejects(machinesApi.setStatus(MACHINE_1, 'ACTIVE'), 409, undefined)
  await signIn(state, 'staff')
  await rejects(maintenanceCommandsApi.gate(MACHINE_1, M1_A1, { operation: 'CLOSE_UPPER', workOrderId: WO3, loads: [{ batchId: batch.id, quantity: before.remainingCapacity + 1 }] }, key()), 409, error => /SLOT_CAPACITY_EXCEEDED/.test(error.message))
  const closed = await press(state, MACHINE_1, M1_A1, gateCommandBody('CLOSE_UPPER', { workOrderId: WO3 }, { kind: 'load', rows: [{ label: '', batchId: batch.id, quantity: '1' }] }))
  assert.equal(closed.parentCommandId, opened.id)
  assert.equal(closed.loads?.[0]?.quantity, 1)
  assert.match(closeRecordText(closed), /^nạp 1 hộp/)
  assert.deepEqual(gatesOf(await slotOf(MACHINE_1, M1_A1)), { lower: false, upper: false })
  assert.equal((await slotsApi.summary(MACHINE_1, M1_A1)).occupiedCount, before.occupiedCount + 1)
})

test('out: Mở tất cả → lấy hộp → Đóng tất cả takes the bowls out from the bottom', async () => {
  const { state } = setup()
  await signIn(state, 'admin')
  await machinesApi.setStatus(MACHINE_1, 'MAINTENANCE')
  const before = await slotsApi.summary(MACHINE_1, M1_B1)
  assert.ok(before.occupiedCount >= 2)
  await signIn(state, 'staff')
  await press(state, MACHINE_1, M1_B1, { operation: 'OPEN_ALL', workOrderId: WO3 })
  assert.deepEqual(gatesOf(await slotOf(MACHINE_1, M1_B1)), { lower: true, upper: true })
  await rejects(maintenanceCommandsApi.gate(MACHINE_1, M1_B1, { operation: 'CLOSE_ALL', workOrderId: WO3, removed: { count: 2, reason: 'EXPIRED' } }, key()), 400) // removed {} is CLOSE_LOWER only
  await rejects(maintenanceCommandsApi.gate(MACHINE_1, M1_B1, { operation: 'CLOSE_ALL', workOrderId: WO3, removedCount: 99, reason: 'EXPIRED' }, key()), 409, error => /REMOVED_EXCEEDS_STOCK/.test(error.message))
  const closed = await press(state, MACHINE_1, M1_B1, gateCommandBody('CLOSE_ALL', { workOrderId: WO3 }, { kind: 'remove', values: { count: '2', reason: 'EXPIRED', note: 'hộp dập' } }))
  assert.deepEqual([closed.removed?.count, closed.removed?.reason], [2, 'EXPIRED'])
  assert.equal((await inventoryApi.list({ slotId: M1_B1, status: 'REMOVED', page: 0, size: 20 })).totalElements, 2)
  assert.equal((await slotsApi.summary(MACHINE_1, M1_B1)).occupiedCount, before.occupiedCount - 2)
  assert.deepEqual(gatesOf(await slotOf(MACHINE_1, M1_B1)), { lower: false, upper: false })
})

/** A work order of staff on machine 2 with the jammed-bowl task of A1, checked in; the machine in maintenance, online, reset. */
async function jamWork(state, fetcher) {
  fetcher.control.resumeHeartbeat('DEV-MACHINE-02')
  await signIn(state, 'admin')
  await machinesApi.setStatus(MACHINE_2, 'MAINTENANCE')
  // The seeded controller of machine 2 is in FAULT: the admin resets it first.
  await maintenanceCommandsApi.reset(MACHINE_2, {}, key())
  state.clock += 4_000
  const wo = await workOrdersApi.create({ type: 'MAINTENANCE', machineId: MACHINE_2, title: 'Gỡ hộp kẹt A1', assigneeId: STAFF, tasks: [{ slotId: M2_A1, type: 'REMOVE_JAMMED' }] })
  await signIn(state, 'staff')
  await checkInWork(wo.id)
  return wo
}

test('jam handed over: Mở ngăn dưới → giao tay → Đóng ngăn dưới completes the order as "Đã giao tay"', async () => {
  const { state, fetcher } = setup()
  const wo = await jamWork(state, fetcher)
  await rejects(maintenanceCommandsApi.gate(MACHINE_2, M2_A1, { operation: 'OPEN_LOWER', workOrderId: id('61000000', 3) }, key()), 409, error => /WORK_ORDER_OTHER_MACHINE/.test(error.message))
  await press(state, MACHINE_2, M2_A1, { operation: 'OPEN_LOWER', workOrderId: wo.id })
  assert.deepEqual(gatesOf(await slotOf(MACHINE_2, M2_A1)), { lower: true, upper: false })
  await rejects(checkOutWork(wo.id), 409, error => /COLUMN_OPEN/.test(error.message))
  await rejects(maintenanceCommandsApi.gate(MACHINE_2, M2_A1, { operation: 'CLOSE_LOWER', workOrderId: wo.id, handedToCustomer: { orderId: id('93000000', 99) } }, key()), 409, error => /ORDER_NOT_STUCK_IN_SLOT/.test(error.message))
  const closed = await press(state, MACHINE_2, M2_A1, gateCommandBody('CLOSE_LOWER', { workOrderId: wo.id }, { kind: 'jam', values: { outcome: 'HANDED', orderId: STUCK_ORDER, note: '' } }))
  assert.equal(closed.handedToCustomer?.orderId, STUCK_ORDER)
  await signIn(state, 'admin')
  const order = await ordersApi.get(STUCK_ORDER)
  assert.deepEqual([order.status, order.deliveredManually, order.deliveredManuallyBy?.fullName], ['COMPLETED', true, 'Nhân viên vận hành'])
  assert.match(manualHandoverText(order), /bởi Nhân viên vận hành/)
  assert.equal((await inventoryApi.list({ slotId: M2_A1, status: 'DISPENSE_FAILED', page: 0, size: 20 })).totalElements, 0, 'the stuck bowl is gone')
})

test('issue #118 / X3: after the jam, bowls left wait for "Đưa hộp xuống vị trí bán"; the jam task then finishes by itself', async () => {
  const { state, fetcher } = setup()
  const wo = await jamWork(state, fetcher)
  await press(state, MACHINE_2, M2_A1, { operation: 'OPEN_LOWER', workOrderId: wo.id })
  await rejects(maintenanceCommandsApi.gate(MACHINE_2, M2_A1, { operation: 'FEED_ONE', workOrderId: wo.id }, key()), 409, error => /COLUMN_OPEN/.test(error.message))
  await press(state, MACHINE_2, M2_A1, gateCommandBody('CLOSE_LOWER', { workOrderId: wo.id }, { kind: 'jam', values: { outcome: 'HANDED', orderId: STUCK_ORDER, note: '' } }))
  const left = (await inventoryApi.list({ slotId: M2_A1, status: 'AVAILABLE', page: 0, size: 20 })).totalElements
  assert.ok(left > 0, 'the column still holds bowls')
  const slot = await slotOf(MACHINE_2, M2_A1)
  assert.equal(slot.headReady, false, 'none in the selling position after the lower gate closed last')
  assert.equal(canFeed(slot, { occupiedCount: left }), true)
  let [task] = await workOrderTasksApi.list(wo.id)
  assert.deepEqual([task.status, task.remaining, task.headReady], ['OPEN', 0, false])
  assert.match(jamClearedText(task), /không còn hộp kẹt\. Ngăn chưa có hộp ở vị trí bán: đóng ngăn dưới trước.*“Đóng tất cả”/)
  await press(state, MACHINE_2, M2_A1, { operation: 'FEED_ONE', workOrderId: wo.id })
  assert.equal((await slotOf(MACHINE_2, M2_A1)).headReady, true)
  ;[task] = await workOrderTasksApi.list(wo.id)
  assert.equal(task.status, 'DONE', 'BE TaskConditions: no jam and a bowl in place')
  assert.equal(jamClearedText(task), '')
})

test('headEmptySlots: the closed columns the check-out refuses with HEAD_NOT_READY', async () => {
  const { headEmptySlots } = await import('../src/admin/slot-control.ts')
  const slots = [{ slotCode: 'A', headReady: true }, { slotCode: 'B', headReady: false }, { slotCode: 'C', headReady: false, lowerOpen: true }, { slotCode: 'D' }]
  assert.deepEqual(headEmptySlots(slots).map(slot => slot.slotCode), ['B'])
  assert.deepEqual(headEmptySlots(undefined), [])
})

test('canFeed: only with bowls, none in place, every gate closed', () => {
  assert.equal(canFeed({ headReady: false, lowerOpen: false, upperOpen: false }, { occupiedCount: 3 }), true)
  assert.equal(canFeed({ headReady: true, lowerOpen: false, upperOpen: false }, { occupiedCount: 3 }), false)
  assert.equal(canFeed({ headReady: false, lowerOpen: true, upperOpen: false }, { occupiedCount: 3 }), false)
  assert.equal(canFeed({ headReady: false, lowerOpen: false, upperOpen: false }, { occupiedCount: 0 }), false)
  assert.equal(canFeed({ lowerOpen: false, upperOpen: false }, undefined), false, 'unknown headReady: no button')
})

test('jam thrown away: the bowl is REMOVED and the order keeps waiting for its refund', async () => {
  const { state, fetcher } = setup()
  const wo = await jamWork(state, fetcher)
  await press(state, MACHINE_2, M2_A1, { operation: 'OPEN_LOWER', workOrderId: wo.id })
  await rejects(maintenanceCommandsApi.gate(MACHINE_2, M2_A1, { operation: 'CLOSE_LOWER', workOrderId: wo.id, removed: { count: 2, reason: 'DISPENSE_FAILED' } }, key()), 400)
  await rejects(maintenanceCommandsApi.gate(MACHINE_2, M2_A1, { operation: 'CLOSE_LOWER', workOrderId: wo.id, removed: { count: 1, reason: 'DISPENSE_FAILED', note: 'dập' } }, key()), 400) // no note inside removed
  await press(state, MACHINE_2, M2_A1, gateCommandBody('CLOSE_LOWER', { workOrderId: wo.id }, { kind: 'jam', values: { outcome: 'REMOVED', orderId: '', note: 'khách đã đi' } }))
  await signIn(state, 'admin')
  const order = await ordersApi.get(STUCK_ORDER)
  assert.equal(order.status, 'DISPENSE_FAILED')
  assert.ok(!order.deliveredManually)
  assert.equal((await inventoryApi.list({ slotId: M2_A1, status: 'REMOVED', page: 0, size: 20 })).totalElements, 1)
})

test('jam put back (BE #168): the bowl is for sale again, the jam task is done and the order still waits for its refund', async () => {
  const { state, fetcher } = setup()
  const wo = await jamWork(state, fetcher)
  const [stuck] = (await inventoryApi.list({ slotId: M2_A1, status: 'DISPENSE_FAILED', page: 0, size: 20 })).content
  await press(state, MACHINE_2, M2_A1, { operation: 'OPEN_LOWER', workOrderId: wo.id })
  await press(state, MACHINE_2, M2_A1, gateCommandBody('CLOSE_LOWER', { workOrderId: wo.id }, { kind: 'jam', values: { outcome: 'NONE', orderId: '', note: '' } }))
  const back = (await inventoryApi.list({ slotId: M2_A1, status: 'AVAILABLE', page: 0, size: 20 })).content
  assert.ok(back.some(item => item.id === stuck.id))
  assert.equal((await slotOf(MACHINE_2, M2_A1)).headReady, true)
  assert.equal((await workOrderTasksApi.list(wo.id))[0].status, 'DONE')
  await signIn(state, 'admin')
  assert.equal((await ordersApi.get(STUCK_ORDER)).status, 'DISPENSE_FAILED')
})

test('"Cổng mở quá 15 phút" goes once to the worker, then the gates close in any order', async () => {
  const { state } = setup()
  await signIn(state, 'admin')
  await machinesApi.setStatus(MACHINE_1, 'MAINTENANCE')
  await signIn(state, 'staff')
  await press(state, MACHINE_1, M1_A1, { operation: 'OPEN_UPPER', workOrderId: WO3 })
  const alerts = async () => (await notificationsApi.mine({ page: 0, size: 50 })).content.filter(row => row.type === 'COLUMN_OPEN_TOO_LONG')
  assert.equal((await alerts()).length, 0)
  state.clock += GATE_OPEN_LIMIT_MS
  // BE #141: the access token lasts 15 minutes; the app refreshes it, this test signs in again.
  await signIn(state, 'staff')
  await maintenanceCommandsApi.list({ machineId: MACHINE_1, page: 0, size: 1 })
  assert.equal((await alerts()).length, 1)
  state.clock += 60_000
  await maintenanceCommandsApi.list({ machineId: MACHINE_1, page: 0, size: 1 })
  assert.equal((await alerts()).length, 1, 'once per opening')
  // Lower opened while the upper is open, then closed first: any order.
  await press(state, MACHINE_1, M1_A1, { operation: 'OPEN_LOWER', workOrderId: WO3 })
  await press(state, MACHINE_1, M1_A1, { operation: 'CLOSE_LOWER', workOrderId: WO3 })
  await press(state, MACHINE_1, M1_A1, { operation: 'CLOSE_UPPER', workOrderId: WO3 })
  assert.deepEqual(gatesOf(await slotOf(MACHINE_1, M1_A1)), { lower: false, upper: false })
})

// ---- ĐX-9

test('options: at most 20 short rows, narrowed by q', async () => {
  const { state } = setup()
  await signIn(state, 'admin')
  const machines = await optionsApi.machines({})
  assert.ok(machines.length > 0 && machines.length <= 20)
  assert.deepEqual(Object.keys(machines[0]).sort(), ['code', 'detail', 'id', 'name'])
  const one = await optionsApi.machines({ q: machines[0].code })
  assert.ok(one.some(row => row.id === machines[0].id))
  assert.equal((await optionsApi.machines({ q: 'không-có-máy-này' })).length, 0)
  const products = await optionsApi.products({ activeOnly: true })
  assert.ok(products.length <= 20)
  const batches = await optionsApi.batches({ productId: products[0].id })
  assert.ok(batches.length <= 20)
  const staff = await optionsApi.users({ role: 'STAFF' })
  assert.ok(staff.some(row => row.id === STAFF))
  assert.ok(staff.every(row => row.name), 'every staff choice has a label')
  // L4 of the manual test: without `role` the list holds the admins too (an admin may take every staff job).
  const everyone = await optionsApi.users({})
  assert.ok(everyone.some(row => row.id === STAFF))
  assert.ok(everyone.length > staff.length, 'admins are offered as assignees')
})

test('L4: the assignee list puts the signed-in person first, marked (Tôi)', () => {
  const rows = [{ id: 'a', code: 'a@x.vn', name: 'An' }, { id: 'b', code: null, name: 'Bình' }, { id: 'me', code: 'me@x.vn', name: 'Chi' }]
  assert.deepEqual(assigneeOptions(rows, 'me').map(option => option.label), ['Chi (me@x.vn) (Tôi)', 'An (a@x.vn)', 'Bình'])
  assert.deepEqual(assigneeOptions(rows, 'nobody').map(option => option.value), ['a', 'b', 'me'], 'order kept when the signed-in person is not in the list')
  assert.deepEqual(assigneeOptions(undefined, 'me'), [])
})

test('options: rows of the real BE get a label (fullName, sku, batchCode)', () => {
  assert.deepEqual(toOptionRow({ id: 'u1', fullName: 'Nguyễn Văn A', email: 'a@x.vn', roles: ['STAFF'] }), { id: 'u1', code: 'a@x.vn', name: 'Nguyễn Văn A', detail: null })
  assert.equal(toOptionRow({ id: 'u2', email: 'b@x.vn' }).name, 'b@x.vn')
  assert.deepEqual(toOptionRow({ id: 'p1', sku: 'TAO-01', name: 'Táo' }), { id: 'p1', code: 'TAO-01', name: 'Táo', detail: null })
  const batch = toOptionRow({ id: 'b1', batchCode: 'LOT-1', remaining: 5, expiresAt: '2026-12-20T00:00:00Z' })
  assert.equal(batch.code, 'LOT-1'); assert.equal(batch.name, 'còn 5 hộp'); assert.equal(batch.detail, '2026-12-20T00:00:00Z')
  assert.deepEqual(toOptionRow({ id: 'm1', code: 'M1', name: 'Máy 1' }), { id: 'm1', code: 'M1', name: 'Máy 1', detail: null })
})

test('work order history is paged, newest first', async () => {
  const { state } = setup()
  await signIn(state, 'admin')
  const all = await workOrdersApi.events(WO3)
  const page = await workOrdersApi.eventsPage(WO3, { page: 0, size: 1 })
  assert.equal(page.totalElements, all.length)
  assert.equal(page.content.length, Math.min(1, all.length))
  if (all.length) assert.equal(page.content[0].id, all[all.length - 1].id)
})

test('X1: the page names every column with a gate open', () => {
  assert.equal(openGatesText([]), '')
  assert.equal(openGatesText(['A1', 'B2']), 'Đang mở cổng: ngăn A1, B2. Máy không bán cho tới khi đóng hết cổng; đóng hết mới check-out được.')
})

test('a batch recall task (REMOVE_DAMAGED, reasonHint BATCH_BLOCKED) has no inspection step (backend #125: 409 INSPECTION_NOT_NEEDED)', async () => {
  const { needsInspection } = await import('../src/admin/work-order-tasks.ts')
  const open = { type: 'REMOVE_DAMAGED', status: 'OPEN', inspectedCount: null }
  assert.equal(needsInspection(open), true)
  assert.equal(needsInspection({ ...open, reasonHint: 'BATCH_BLOCKED' }), false)
  assert.equal(needsInspection({ ...open, inspectedCount: 1 }), false)
})

test('check-out refused with HEAD_NOT_READY says to feed a bowl, and does not claim the ticket changed (backend #118)', async () => {
  const { ticketActionError, isStale, HEAD_NOT_READY_TEXT } = await import('../src/admin/tickets.ts')
  const { ApiError } = await import('../src/api/client.ts')
  const error = new ApiError(409, 'HEAD_NOT_READY: no bowl in the selling position of column A', {}, undefined, { code: 'HEAD_NOT_READY' })
  const shown = ticketActionError(error, 'checkOut', 'detail')
  assert.equal(shown.message, HEAD_NOT_READY_TEXT)
  const named = new ApiError(409, 'HEAD_NOT_READY: x', {}, undefined, { code: 'HEAD_NOT_READY', params: { HEAD_NOT_READY: 'A, B', slotCodes: ['A', 'B'] } })
  assert.match(ticketActionError(named, 'checkOut', 'detail').message, /^Ngăn A, B chưa có hộp ở vị trí bán\./)
  assert.equal(isStale(error, 'checkOut'), false)
})
