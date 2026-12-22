// FE 7.4 Điều khiển bảo trì máy on the real API (backend #64, docs/maintenance-commands.md): pure rules of
// src/admin/maintenance-commands.ts (locks and why, what a column command would take out, request bodies limited to
// CreateMaintenanceCommandRequest, Idempotency-Key per click, error text) and the mock that plays the backend
// (PENDING → SENT → ACCEPTED → COMPLETED, ACCEPT_TIMEOUT, NEEDS_RECONCILIATION → RECONCILED, effects on stock and gates).
import test from 'node:test'
import assert from 'node:assert/strict'
import { needsMonorepo, readMonorepoFile } from './monorepo.mjs'
import { ApiError, configureClient } from '../src/api/client.ts'
import { authApi, inventoryApi, machinesApi, maintenanceCommandsApi, slotsApi } from '../src/api/resources.ts'
import { createMockFetcher, groupOf, parseSelection } from '../src/api/mock/fetcher.ts'
import { MOCK_ACCOUNTS, MOCK_PASSWORDS } from '../src/api/mock/seed.ts'
import { STATUS_CATALOG } from '../src/lib/status.ts'
import { ROLE_PERMISSIONS } from '../src/admin/permissions.ts'
import {
  COLUMN_OPERATIONS, COMMAND_INFO, MAINTENANCE_MISSING, MAINTENANCE_OPERATIONS, MAINTENANCE_TARGET_GONE, NOT_MAINTENANCE_NEXT_ADMIN, NOT_MAINTENANCE_NEXT_STAFF,
  REASONS, commandDetail, createAttempts, describeMaintenanceError, failureText, isMaintenanceMissing, machineLock, maintenanceAvailability,
  maintenanceCommandBody, needsReconciliation, needsRefresh, reconcileBody, retryable, runningCommand, sendMaintenanceCommand, sendReset, slotPlan,
  validateCommand, headRemoveLock, headRemoveWarning, progressText, watchCommand, WATCH_INTERVAL_MS, WATCH_LIMIT_MS,
} from '../src/admin/maintenance-commands.ts'

const yaml = readMonorepoFile('api-contract/api.yaml')?.replace(/\r\n/g, '\n')
const NEEDS_CONTRACT = needsMonorepo('api-contract/api.yaml')
const id = (prefix, n) => `${prefix}-0000-0000-0000-${String(n).padStart(12, '0')}`
const MACHINE_1 = id('20000000', 1)
const MACHINE_2 = id('20000000', 2)
const M1_A1 = id('30000000', 1)
const M1_B1 = id('30000000', 3)
const M2_A1 = id('30000000', 4)
const NEEDS_RECONCILIATION_SEED = id('c7400000', 6)
// #89: column commands go under the caller's IN_PROGRESS work order of the machine: staff's seeded WO 3 on machine 01
// (started before #93, so legacyColumnScope: no task needed, free reason).
const WO3 = id('61000000', 3)
const W = { workOrderId: WO3 }

function setup(search = '') {
  const state = { token: null, clock: Date.parse('2026-12-08T03:00:00Z'), search }
  const fetcher = createMockFetcher(parseSelection('all'), { now: () => state.clock, getSearch: () => state.search })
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
const key = () => `test-key-${String(++keyN).padStart(4, '0')}`
const latest = async (machineId = MACHINE_1) => (await maintenanceCommandsApi.list({ machineId, page: 0, size: 1 })).content[0]
async function toMaintenance(state, machineId = MACHINE_1) {
  await signIn(state, 'admin')
  await machinesApi.setStatus(machineId, 'MAINTENANCE')
}

// ---- contract and vocabulary

test('contract: every operation of api.yaml has its text, the pre-#118 ones stay for the history, seven statuses, column POST + RESET + reconcile paths, permissions, no delete', NEEDS_CONTRACT, () => {
  assert.deepEqual([...MAINTENANCE_OPERATIONS].sort(), ['CLOSE_COLUMN', 'CLOSE_REFILL', 'EMPTY_COLUMN', 'OPEN_REFILL', 'REMOVE_ITEM', 'RESET'])
  assert.deepEqual([...COLUMN_OPERATIONS], ['OPEN_REFILL', 'CLOSE_REFILL', 'REMOVE_ITEM', 'EMPTY_COLUMN', 'CLOSE_COLUMN'])
  assert.deepEqual(Object.keys(STATUS_CATALOG.maintenanceCommand), ['PENDING', 'SENT', 'ACCEPTED', 'COMPLETED', 'FAILED', 'NEEDS_RECONCILIATION', 'RECONCILED'])
  assert.deepEqual([...REASONS], ['EXPIRED', 'DAMAGED', 'DISPENSE_FAILED', 'RESTOCK', 'INSPECTION', 'OTHER'])
  for (const path of ['/machines/{machineId}/slots/{slotId}/maintenance-commands', '/machines/{machineId}/reset', '/maintenance-commands', '/maintenance-commands/{id}/reconcile']) assert.ok(yaml.includes(`"/api/v1${path}":`), path)
  assert.ok(yaml.includes('Idempotency-Key'))
  // The operations the backend knows (MaintenanceOperation of api.yaml); those above are the names from before #118.
  const operations = yaml.match(/"enum":\n((?:\s+- "[A-Z_]+"\n)*\s+- "OPEN_UPPER"\n(?:\s+- "[A-Z_]+"\n)*\s+- "REMOVE_ITEM"\n)/)?.[1].match(/[A-Z_]+/g)
  assert.deepEqual(operations, ['OPEN_LOWER', 'CLOSE_LOWER', 'OPEN_UPPER', 'CLOSE_UPPER', 'OPEN_ALL', 'CLOSE_ALL', 'FEED_ONE', 'RESET', 'REMOVE_ITEM'])
  for (const type of new Set([...operations, ...MAINTENANCE_OPERATIONS])) assert.ok(COMMAND_INFO[type].label && COMMAND_INFO[type].does.length > 40, type)
  // #91: EMPTY_COLUMN only opens the column; CLOSE_COLUMN takes the bowls out.
  assert.equal(COMMAND_INFO.EMPTY_COLUMN.danger, false)
  assert.equal(COMMAND_INFO.CLOSE_COLUMN.danger, true)
  assert.equal(COMMAND_INFO.OPEN_REFILL.confirm, false)
  for (const code of ['MAINTENANCE_COMMAND_EXECUTE', 'MAINTENANCE_COMMAND_READ']) assert.ok(ROLE_PERMISSIONS.STAFF.includes(code), code)
  assert.ok(!ROLE_PERMISSIONS.STAFF.includes('MACHINE_RESET') && ROLE_PERMISSIONS.ADMIN.includes('MACHINE_RESET'))
  // #104 (V34) replaced #89: ADMIN holds every permission, column work included.
  for (const code of ['MAINTENANCE_COMMAND_EXECUTE', 'INVENTORY_REMOVE_EXECUTE']) assert.ok(ROLE_PERMISSIONS.ADMIN.includes(code), code)
  assert.equal(groupOf(`/machines/${MACHINE_1}/slots/${M1_A1}/maintenance-commands`), 'maintenance-commands')
  assert.equal(groupOf(`/machines/${MACHINE_1}/reset`), 'maintenance-commands')
  assert.equal(groupOf('/maintenance-commands'), 'maintenance-commands')
  assert.equal(groupOf(`/machines/${MACHINE_1}/slots`), 'slots')
})

test('Tiêu chí xong: nút khóa kèm lý do khi máy không MAINTENANCE (và hướng dẫn theo vai trò)', () => {
  const base = { canMaintain: true, canChangeStatus: true, machineStatus: 'MAINTENANCE', connection: 'ONLINE' }
  assert.equal(machineLock(base), null)
  for (const status of ['ACTIVE', 'INACTIVE']) {
    const admin = machineLock({ ...base, machineStatus: status })
    assert.equal(admin.code, 'status')
    assert.match(admin.reason, new RegExp(`Máy đang ở trạng thái ${STATUS_CATALOG.machine[status].label}\\.`))
    assert.equal(admin.next, NOT_MAINTENANCE_NEXT_ADMIN)
    assert.equal(machineLock({ ...base, machineStatus: status, canChangeStatus: false }).next, NOT_MAINTENANCE_NEXT_STAFF)
  }
})

test('lock order: missing API, permission, status, OFFLINE (never connected), running command; UNKNOWN never locks', () => {
  const base = { canMaintain: true, canChangeStatus: false, machineStatus: 'MAINTENANCE', connection: 'ONLINE' }
  const running = { operation: 'EMPTY_COLUMN', status: 'SENT', createdAt: '2026-12-08T06:05:00Z' }
  assert.equal(machineLock({ ...base, missing: true, canMaintain: false, machineStatus: 'ACTIVE' }).code, 'missing')
  assert.equal(machineLock({ ...base, canMaintain: false, machineStatus: 'ACTIVE' }).code, 'permission')
  assert.equal(machineLock({ ...base, machineStatus: 'ACTIVE', connection: 'OFFLINE' }).code, 'status')
  assert.equal(machineLock({ ...base, connection: 'OFFLINE', running }).code, 'offline')
  assert.match(machineLock({ ...base, connection: 'OFFLINE', neverConnected: true }).reason, /chưa từng kết nối/)
  const busy = machineLock({ ...base, running })
  assert.equal(busy.code, 'running')
  assert.match(busy.reason, /“Mở cột để xả \(bước 1\)” gửi lúc 08\/12\/2026 13:05 xong \(đã gửi\)/)
  assert.equal(machineLock({ ...base, hasWorkOrder: false }).code, 'workOrder', '#89: no IN_PROGRESS work order of the machine')
  assert.equal(machineLock({ ...base, hasWorkOrder: false, running }).code, 'workOrder', 'before the running command')
  assert.equal(machineLock({ ...base, connection: 'UNKNOWN' }), null)
  assert.equal(runningCommand([{ status: 'COMPLETED' }, { status: 'ACCEPTED', id: 'x' }])?.id, 'x')
  assert.equal(runningCommand([{ status: 'FAILED' }, { status: 'NEEDS_RECONCILIATION' }]), undefined)
})

test('slot plan: how many bowls a column command takes out, or why it cannot (gate, reserved, empty)', () => {
  const summary = patch => ({ occupiedCount: 5, reservedCount: 0, headStatus: 'AVAILABLE', ...patch })
  assert.deepEqual(slotPlan('EMPTY_COLUMN', summary()), { count: 5 })
  assert.deepEqual(slotPlan('REMOVE_ITEM', summary()), { count: 1 })
  assert.deepEqual(slotPlan('CLOSE_REFILL', undefined), { count: 0 })
  assert.match(slotPlan('REMOVE_ITEM', summary({ occupiedCount: 0 })).blocked, /trống/)
  assert.match(slotPlan('REMOVE_ITEM', summary(), true).blocked, /Cổng nạp của ngăn đang mở/)
  assert.match(slotPlan('OPEN_REFILL', summary(), true).blocked, /đã mở/)
  assert.match(slotPlan('EMPTY_COLUMN', summary({ reservedCount: 1 })).blocked, /đang được giữ cho đơn/)
  assert.match(slotPlan('EMPTY_COLUMN', undefined).blocked, /Chọn ngăn/)
})

test('body: only CreateMaintenanceCommandRequest fields; reason only for removals, inventoryItemId for REMOVE_ITEM, workOrderId when given', () => {
  const everything = { reason: 'EXPIRED', note: '  móp  ', inventoryItemId: id('70000000', 1), workOrderId: id('61000000', 2) }
  assert.deepEqual(maintenanceCommandBody('OPEN_REFILL', everything), { operation: 'OPEN_REFILL', note: 'móp', workOrderId: id('61000000', 2) })
  assert.deepEqual(maintenanceCommandBody('EMPTY_COLUMN', everything), { operation: 'EMPTY_COLUMN', reason: 'EXPIRED', note: 'móp', workOrderId: id('61000000', 2) })
  assert.deepEqual(maintenanceCommandBody('REMOVE_ITEM', everything), { operation: 'REMOVE_ITEM', reason: 'EXPIRED', note: 'móp', inventoryItemId: id('70000000', 1), workOrderId: id('61000000', 2) })
  assert.deepEqual(maintenanceCommandBody('CLOSE_REFILL'), { operation: 'CLOSE_REFILL' })
  // #91: CLOSE_COLUMN inherits reason and note of its EMPTY_COLUMN; #93: taskId when given.
  assert.deepEqual(maintenanceCommandBody('CLOSE_COLUMN', { ...everything, reason: undefined, taskId: 't1' }), { operation: 'CLOSE_COLUMN', workOrderId: id('61000000', 2), taskId: 't1' })
  assert.deepEqual(validateCommand('EMPTY_COLUMN', W), { reason: 'Chọn lý do rút hộp.' })
  assert.deepEqual(validateCommand('REMOVE_ITEM', { ...W, reason: 'OTHER' }), { note: 'Ghi rõ lý do khác.' })
  assert.deepEqual(validateCommand('OPEN_REFILL', W), {})
  assert.deepEqual(validateCommand('OPEN_REFILL', {}), { workOrderId: 'Chọn phiếu bạn đang thực hiện cho máy này.' }, '#89')
  assert.deepEqual(validateCommand('RESET', {}), {})
  assert.deepEqual(validateCommand('REMOVE_ITEM', { ...W, reason: 'DAMAGED', noteRequired: true }), { note: 'Ghi rõ hộp hỏng thế nào (bắt buộc với việc rút hộp hỏng).' }, '#93 REMOVE_DAMAGED')
  assert.deepEqual(reconcileBody('', ''), { errors: { outcome: 'Chọn máy đã làm hay chưa làm.' } })
  assert.deepEqual(reconcileBody('DONE', ' thấy rơi '), { body: { outcome: 'DONE', note: 'thấy rơi' } })
  assert.equal(needsReconciliation({ status: 'NEEDS_RECONCILIATION', operation: 'RESET' }), false)
})

test('Idempotency-Key: one per click, the same key when retrying after a network error or 5xx, forgotten after a success or a refusal', () => {
  const attempts = createAttempts()
  const first = attempts.keyFor('sig')
  assert.match(first, /^[\w-]{8,64}$/)
  attempts.settle('sig', new ApiError(0, 'network'))
  assert.equal(attempts.keyFor('sig'), first, 'retry of the same click')
  attempts.settle('sig', new ApiError(409, 'MACHINE_OFFLINE: x'))
  assert.notEqual(attempts.keyFor('sig'), first, 'a refusal forgets the key')
  attempts.settle('sig')
  assert.equal(attempts.has('sig'), false)
  assert.deepEqual([retryable(new ApiError(0, '')), retryable(new ApiError(502, '')), retryable(new ApiError(409, ''))], [true, true, false])
})

test('errors in Vietnamese by backend code with the next step; 404/501 explained', () => {
  const text = (status, message) => describeMaintenanceError(new ApiError(status, message)).message
  assert.match(text(409, 'MACHINE_NOT_IN_MAINTENANCE: x'), /không còn ở trạng thái Bảo trì/)
  assert.match(text(409, 'MACHINE_OFFLINE: x'), /mất kết nối/)
  assert.match(text(409, 'MACHINE_COMMAND_IN_PROGRESS: x'), /đang chạy một lệnh khác/)
  assert.match(text(409, 'REFILL_GATE_OPEN: x'), /Cổng nạp của ngăn đang mở/)
  assert.match(text(409, 'IDEMPOTENCY_KEY_REUSED: x'), /bấm lại nút/)
  assert.match(text(409, 'NOT_RECONCILABLE: x'), /đã được đối soát/)
  assert.match(text(409, 'Something else'), /vừa thay đổi/)
  assert.equal(text(404, 'x'), MAINTENANCE_TARGET_GONE)
  assert.equal(text(501, 'x'), MAINTENANCE_MISSING)
  assert.deepEqual(describeMaintenanceError(new ApiError(400, 'Validation Failed', { reason: 'must not be null' })).fieldErrors, { reason: 'must not be null' })
  assert.equal(needsRefresh(new ApiError(409, 'x')), true)
  assert.deepEqual([404, 405, 501, 403, 401, 500].map(status => maintenanceAvailability(new ApiError(status, ''))), ['missing', 'missing', 'missing', 'forbidden', 'unauthorized', 'error'])
  assert.equal(isMaintenanceMissing(new TypeError('Failed to fetch')), false)
})

test('history wording: column, target bowl, reason, removed count once applied, failure and reconciliation', () => {
  assert.equal(commandDetail({ slotCode: 'B1', operation: 'EMPTY_COLUMN', reason: 'EXPIRED', status: 'COMPLETED' }), 'Ngăn B1 · Hộp hết hạn · cột đã mở, chờ bước 2')
  assert.equal(commandDetail({ slotCode: 'B1', operation: 'CLOSE_COLUMN', reason: 'EXPIRED', removedCount: 2, bowlCount: 2, status: 'COMPLETED' }), 'Ngăn B1 · Hộp hết hạn · đã rút 2 hộp · máy đếm 2 hộp rơi qua cảm biến')
  assert.match(commandDetail({ slotCode: 'B1', operation: 'CLOSE_COLUMN', removedCount: 2, bowlCount: 1, countMismatch: true, status: 'COMPLETED' }), /khác số hộp đã rút/)
  assert.equal(commandDetail({ slotCode: 'A1', operation: 'REMOVE_ITEM', targetItem: { productName: 'Mango', batchCode: 'L1' }, status: 'SENT' }), 'Ngăn A1 · hộp Mango (lô L1)')
  assert.match(commandDetail({ slotCode: null, operation: 'RESET', status: 'FAILED', failureReason: 'ACCEPT_TIMEOUT' }), /30 giây/)
  assert.match(commandDetail({ operation: 'REMOVE_ITEM', status: 'RECONCILED', reconciliationOutcome: 'NOT_DONE' }), /máy chưa làm/)
  assert.match(failureText('ABORTED_BY_USER'), /dừng giữa chừng/)
  assert.match(failureText('WEIRD'), /mã WEIRD/)
})

// ---- mock of the real backend

test('mock: 409 MACHINE_NOT_IN_MAINTENANCE; then PENDING → SENT → ACCEPTED → COMPLETED over time; the same key answers the same command', async () => {
  const { state } = setup()
  await signIn(state, 'staff')
  const attempts = createAttempts()
  await rejects(sendMaintenanceCommand(attempts, MACHINE_1, M1_A1, 'OPEN_REFILL', W), 409, error => /không còn ở trạng thái Bảo trì/.test(error.message))
  await toMaintenance(state)
  await signIn(state, 'staff')
  await rejects(maintenanceCommandsApi.create(MACHINE_1, M1_A1, { operation: 'OPEN_REFILL', ...W }, 'short'), 400)
  await rejects(maintenanceCommandsApi.create(MACHINE_1, M1_A1, { operation: 'OPEN_REFILL' }, key()), 400, error => error.message.startsWith('WORK_ORDER_REQUIRED'))
  await rejects(maintenanceCommandsApi.create(MACHINE_1, M1_A1, { operation: 'OPEN_REFILL', workOrderId: id('61000000', 6) }, key()), 404, undefined, 'another staff\'s work order')
  const k = key()
  const sent = await maintenanceCommandsApi.create(MACHINE_1, M1_A1, { operation: 'OPEN_REFILL', ...W }, k)
  assert.deepEqual([sent.status, sent.operation, sent.slotCode, sent.requestedBy.fullName], ['PENDING', 'OPEN_REFILL', 'A1', 'Nhân viên vận hành'])
  assert.equal((await maintenanceCommandsApi.create(MACHINE_1, M1_A1, { operation: 'OPEN_REFILL', ...W }, k)).id, sent.id, 'same key + same body → the same command')
  await rejects(maintenanceCommandsApi.create(MACHINE_1, M1_A1, { operation: 'CLOSE_REFILL', ...W }, k), 409, error => error.message.startsWith('IDEMPOTENCY_KEY_REUSED'))
  await rejects(maintenanceCommandsApi.create(MACHINE_1, M1_B1, { operation: 'OPEN_REFILL', ...W }, key()), 409, error => error.message.startsWith('MACHINE_COMMAND_IN_PROGRESS'))
  state.clock += 1_000; assert.equal((await latest()).status, 'SENT')
  state.clock += 1_000; assert.equal((await latest()).status, 'ACCEPTED')
  state.clock += 2_000
  const done = await maintenanceCommandsApi.get(sent.id)
  assert.equal(done.status, 'COMPLETED')
  assert.equal((await slotsApi.list(MACHINE_1, { page: 0, size: 10 })).content.find(slot => slot.id === M1_A1).refillGateOpen, true)
  await rejects(maintenanceCommandsApi.create(MACHINE_1, M1_A1, { operation: 'REMOVE_ITEM', reason: 'EXPIRED', ...W }, key()), 409, error => error.message.startsWith('REFILL_GATE_OPEN'))
})

test('mock (#91): EMPTY_COLUMN opens the column, CLOSE_COLUMN takes every bowl out (REMOVED + REMOVE history referencing it); REMOVE_ITEM only the head', async () => {
  const { state } = setup()
  await toMaintenance(state)
  await signIn(state, 'staff')
  await rejects(maintenanceCommandsApi.create(MACHINE_1, M1_B1, { operation: 'EMPTY_COLUMN', ...W }, key()), 400, error => !!error.fieldErrors.reason)
  await rejects(maintenanceCommandsApi.create(MACHINE_1, M1_B1, { operation: 'CLOSE_COLUMN', ...W }, key()), 409, error => error.message.startsWith('COLUMN_NOT_OPEN'))
  const empty = await maintenanceCommandsApi.create(MACHINE_1, M1_B1, { operation: 'EMPTY_COLUMN', reason: 'EXPIRED', note: 'móp', ...W }, key())
  state.clock += 4_000
  assert.equal((await maintenanceCommandsApi.get(empty.id)).status, 'COMPLETED')
  assert.equal((await slotsApi.list(MACHINE_1, { page: 0, size: 10 })).content.find(slot => slot.id === M1_B1).columnOpen, true)
  assert.equal((await inventoryApi.list({ slotId: M1_B1, status: 'REMOVED', page: 0, size: 20 })).totalElements, 0, 'opening takes nothing out')
  await rejects(maintenanceCommandsApi.create(MACHINE_1, M1_A1, { operation: 'OPEN_REFILL', ...W }, key()), 409, error => error.message.startsWith('COLUMN_OPEN'))
  await signIn(state, 'admin')
  await rejects(machinesApi.setStatus(MACHINE_1, 'ACTIVE'), 409, error => error.message.startsWith('COLUMN_OPEN'), 'no activation with a column open')
  await signIn(state, 'staff')
  await rejects(maintenanceCommandsApi.create(MACHINE_1, M1_B1, { operation: 'CLOSE_COLUMN', reason: 'EXPIRED', ...W }, key()), 400, undefined, 'inherits the reason')
  const close = await maintenanceCommandsApi.create(MACHINE_1, M1_B1, { operation: 'CLOSE_COLUMN', ...W }, key())
  assert.deepEqual([close.parentCommandId, close.reason, close.note], [empty.id, 'EXPIRED', 'móp'])
  state.clock += 4_000
  const done = await maintenanceCommandsApi.get(close.id)
  assert.deepEqual([done.status, done.removedCount, done.bowlCount], ['COMPLETED', 2, 2])
  assert.equal((await slotsApi.list(MACHINE_1, { page: 0, size: 10 })).content.find(slot => slot.id === M1_B1).columnOpen, false)
  const removed = (await inventoryApi.list({ slotId: M1_B1, status: 'REMOVED', page: 0, size: 20 })).content
  assert.equal(removed.length, 2)
  const history = (await inventoryApi.history({ referenceId: close.id, page: 0, size: 20 })).content
  assert.ok(history.length === 2 && history.every(row => row.type === 'REMOVE'))
  const head = (await inventoryApi.list({ slotId: M1_A1, status: 'AVAILABLE', sort: 'loadedAt,asc', page: 0, size: 1 })).content[0]
  await rejects(maintenanceCommandsApi.create(MACHINE_1, M1_A1, { operation: 'REMOVE_ITEM', reason: 'DAMAGED', inventoryItemId: id('70000000', 2), ...W }, key()), 409, error => error.message.startsWith('NOT_HEAD_ITEM'))
  const one = await maintenanceCommandsApi.create(MACHINE_1, M1_A1, { operation: 'REMOVE_ITEM', reason: 'DAMAGED', inventoryItemId: head.id, ...W }, key())
  assert.equal(one.targetItem.inventoryItemId, head.id)
  state.clock += 4_000
  assert.equal((await maintenanceCommandsApi.get(one.id)).removedCount, 1)
})

test('mock: a silent machine → FAILED ACCEPT_TIMEOUT; dispense-failed → NEEDS_RECONCILIATION, reconciled once (DONE applies the effect)', async () => {
  const { state, fetcher } = setup()
  await toMaintenance(state)
  await signIn(state, 'staff')
  fetcher.control.stopHeartbeat('DEV-MACHINE-01')
  const silent = await maintenanceCommandsApi.create(MACHINE_1, M1_A1, { operation: 'OPEN_REFILL', ...W }, key())
  state.clock += 31_000
  assert.deepEqual([(await maintenanceCommandsApi.get(silent.id)).status, (await maintenanceCommandsApi.get(silent.id)).failureReason], ['FAILED', 'ACCEPT_TIMEOUT'])
  fetcher.control.resumeHeartbeat('DEV-MACHINE-01')
  state.search = '?scenario=dispense-failed'
  const empty = await maintenanceCommandsApi.create(MACHINE_1, M1_B1, { operation: 'REMOVE_ITEM', reason: 'RESTOCK', ...W }, key())
  state.clock += 4_000
  assert.equal((await maintenanceCommandsApi.get(empty.id)).status, 'NEEDS_RECONCILIATION')
  assert.equal((await inventoryApi.list({ slotId: M1_B1, status: 'REMOVED', page: 0, size: 5 })).totalElements, 0, 'nothing changed before the reconciliation')
  state.search = ''
  const reconciled = await maintenanceCommandsApi.reconcile(empty.id, { outcome: 'DONE', note: 'Thấy ngăn trống' })
  assert.deepEqual([reconciled.status, reconciled.reconciliationOutcome, reconciled.removedCount], ['RECONCILED', 'DONE', 1])
  await rejects(maintenanceCommandsApi.reconcile(empty.id, { outcome: 'NOT_DONE' }), 409, error => error.message.startsWith('NOT_RECONCILABLE'))
})

test('mock: RESET needs MACHINE_RESET; offline machine 409; seed has a command waiting for reconciliation; filters of the list', async () => {
  const { state } = setup()
  await signIn(state, 'staff')
  await rejects(maintenanceCommandsApi.reset(MACHINE_2, {}, key()), 403)
  await rejects(sendReset(createAttempts(), MACHINE_1), 403)
  const waiting = await maintenanceCommandsApi.get(NEEDS_RECONCILIATION_SEED)
  assert.deepEqual([waiting.status, waiting.operation, waiting.failureReason], ['NEEDS_RECONCILIATION', 'REMOVE_ITEM', 'COMPLETE_TIMEOUT'])
  const failed = await maintenanceCommandsApi.list({ machineId: MACHINE_2, status: 'NEEDS_RECONCILIATION', page: 0, size: 10 })
  assert.deepEqual(failed.content.map(row => row.id), [NEEDS_RECONCILIATION_SEED])
  await rejects(maintenanceCommandsApi.list({ operation: 'DISPENSE', page: 0, size: 10 }), 400)
  await signIn(state, 'admin')
  await rejects(maintenanceCommandsApi.reset(MACHINE_2, {}, key()), 409, error => error.message.startsWith('MACHINE_OFFLINE'))
  // ĐX-1: ADMIN holds MAINTENANCE_COMMAND_EXECUTE again, but still needs a work order of the machine assigned to them.
  await assert.rejects(maintenanceCommandsApi.create(MACHINE_1, M1_A1, { operation: 'OPEN_REFILL', ...W }, key()), error => error.status !== 403)
  await signIn(state, 'staff')
  await rejects(maintenanceCommandsApi.create(MACHINE_2, M2_A1, { operation: 'OPEN_REFILL', ...W }, key()), 409, error => error.message.startsWith('WORK_ORDER_OTHER_MACHINE'))
  await rejects(maintenanceCommandsApi.create(MACHINE_1, M2_A1, { operation: 'OPEN_REFILL', ...W }, key()), 404)
  await rejects(maintenanceCommandsApi.create(MACHINE_1, M1_A1, { operation: 'RESET', ...W }, key()), 400, error => !!error.fieldErrors.operation)
})

// ---- "Rút hộp" of a dispense-failed head on the stock map (guide part B)

test('head "Rút hộp": locked with why by machine rules first, then refill gate open and a held box; open otherwise', () => {
  const base = { canMaintain: true, canChangeStatus: true, machineStatus: 'MAINTENANCE', connection: 'ONLINE' }
  assert.equal(headRemoveLock(base), null)
  assert.equal(headRemoveLock({ ...base, machineStatus: 'ACTIVE' }).code, 'status', 'Chuyển máy sang Bảo trì trước')
  assert.equal(headRemoveLock({ ...base, connection: 'OFFLINE' }).code, 'offline')
  assert.equal(headRemoveLock({ ...base, running: { operation: 'OPEN_REFILL', status: 'ACCEPTED', createdAt: '2026-12-05T08:00:00Z' } }).code, 'running')
  assert.equal(headRemoveLock({ ...base, canMaintain: false }).code, 'permission')
  assert.equal(headRemoveLock({ ...base, refillGateOpen: true }).code, 'gate')
  assert.match(headRemoveLock({ ...base, refillGateOpen: true }).next, /Đóng ngăn trên/, 'N16: points at a button that exists')
  assert.equal(headRemoveLock({ ...base, reservedInSlot: 1 }).code, 'reserved')
  assert.equal(headRemoveLock({ ...base, machineStatus: 'ACTIVE', refillGateOpen: true }).code, 'status', 'machine rules come first')
  assert.match(headRemoveWarning('A1'), /Cửa dưới của ngăn A1 sẽ mở .* Đứng tránh cửa\./)
  assert.equal(progressText('PENDING'), 'Đang gửi lệnh tới máy…')
  assert.equal(progressText('SENT'), 'Đang gửi lệnh tới máy…')
  assert.equal(progressText('ACCEPTED'), 'Máy đang rút hộp…')
  const body = maintenanceCommandBody('REMOVE_ITEM', { reason: 'DISPENSE_FAILED', inventoryItemId: 'item-1', note: '  ' })
  assert.deepEqual(body, { operation: 'REMOVE_ITEM', reason: 'DISPENSE_FAILED', inventoryItemId: 'item-1' })
})

test('watchCommand: polls until the command ends, retries a network failure, stops after the limit, ends on 404', async () => {
  let clock = 0
  const sleep = async ms => { clock += ms }
  const now = () => clock
  const seen = []
  const statuses = ['SENT', 'ACCEPTED', 'COMPLETED']
  let calls = 0
  const get = async () => {
    calls++
    if (calls === 2) throw new ApiError(0, 'network')
    return { id: 'c1', status: statuses.shift() }
  }
  const end = await watchCommand({ id: 'c1', status: 'PENDING' }, { get, sleep, now, onUpdate: command => seen.push(command.status) })
  assert.equal(end.status, 'COMPLETED')
  assert.deepEqual(seen, ['SENT', 'ACCEPTED', 'COMPLETED'])
  assert.equal(clock, 4 * WATCH_INTERVAL_MS, 'every 1.5 s, the failed read included')
  clock = 0
  assert.equal(await watchCommand({ id: 'c2', status: 'PENDING' }, { get: async () => ({ id: 'c2', status: 'ACCEPTED' }), sleep, now }), null)
  assert.ok(clock >= WATCH_LIMIT_MS && clock < WATCH_LIMIT_MS + WATCH_INTERVAL_MS, 'gives up after about 60 s')
  await assert.rejects(watchCommand({ id: 'c3', status: 'SENT' }, { get: async () => { throw new ApiError(404, 'gone') }, sleep, now }), error => error.status === 404)
  const failed = { id: 'c4', status: 'FAILED', failureReason: 'CONTROLLER_FAULT' }
  assert.equal(await watchCommand(failed, { get: async () => assert.fail('no read for an ended command'), sleep, now }), failed)
})

test('mock: REMOVE_ITEM followed by watchCommand ends COMPLETED with the head REMOVED; a new click after it uses a new key', async () => {
  const { state } = setup()
  await toMaintenance(state)
  await signIn(state, 'staff')
  const attempts = createAttempts()
  const head = (await inventoryApi.list({ slotId: M1_A1, status: 'AVAILABLE', sort: 'loadedAt,asc', page: 0, size: 1 })).content[0]
  const sent = await sendMaintenanceCommand(attempts, MACHINE_1, M1_A1, 'REMOVE_ITEM', { reason: 'DISPENSE_FAILED', inventoryItemId: head.id, ...W })
  assert.equal(sent.status, 'PENDING')
  assert.equal(attempts.has(JSON.stringify([MACHINE_1, M1_A1, { operation: 'REMOVE_ITEM', workOrderId: WO3, reason: 'DISPENSE_FAILED', inventoryItemId: head.id }])), false, 'key forgotten after the success')
  const end = await watchCommand(sent, { sleep: async ms => { state.clock += ms }, now: () => state.clock })
  assert.deepEqual([end.status, end.removedCount], ['COMPLETED', 1])
  assert.equal((await inventoryApi.list({ slotId: M1_A1, status: 'REMOVED', page: 0, size: 5 })).content.some(item => item.id === head.id), true)
})

test('F1: GATE_ALREADY_OPEN says a gate of the column is open and what to press', () => {
  const error = describeMaintenanceError(new ApiError(409, 'GATE_ALREADY_OPEN: OPEN_ALL needs the gates it moves closed; open now: column A upper'))
  assert.match(error.message, /cổng đang mở sẵn.*cổng còn lại/)
})

test('BE #134 (X7): JAM_LOWER_GATE_ONLY and GATES_OPEN are explained in Vietnamese with the next step', () => {
  const jam = describeMaintenanceError(new ApiError(409, 'JAM_LOWER_GATE_ONLY: ngăn A1 chỉ có việc rút hộp kẹt: dùng Mở / Đóng ngăn dưới'))
  assert.match(jam.message, /chỉ mở được ngăn dưới/)
  assert.match(describeMaintenanceError(new ApiError(409, 'GATES_OPEN: slot B2 has its lower gate open')).message, /Đóng cổng đó trước/)
})
