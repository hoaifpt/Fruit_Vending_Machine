// Backend #93 (docs/work-orders.md "Việc theo cột"): the pure rules of src/admin/work-order-tasks.ts (scope of a column
// command and of a bowl taken out by hand, the reason of a task, bodies, error text) and the mock that plays the backend
// (tasks on create, allowedOperations, OPERATION_NOT_IN_TASKS / REASON_MISMATCH, automatic DONE, TASKS_INCOMPLETE,
// ASSIGNEE_CANNOT_OPERATE, reopen, plan templates).
import test from 'node:test'
import assert from 'node:assert/strict'
import { ApiError, configureClient } from '../src/api/client.ts'
import { authApi, inventoryApi, maintenanceCommandsApi, maintenancePlansApi, workOrderTasksApi, workOrdersApi } from '../src/api/resources.ts'
import { createMockFetcher, parseSelection } from '../src/api/mock/fetcher.ts'
import { MOCK_ACCOUNTS, MOCK_PASSWORDS, SEED_STAFF_PERMISSIONS } from '../src/api/mock/seed.ts'
import { checkInWork, pngBlob } from './helpers.mjs'
import {
  TASK_TYPES, cancelColumnWarning, commandScope, jamClearedText, describePlanTaskError, describeTaskError, duplicateTask, inTaskScope, manualRemoveBody, operateWarning,
  planTaskBody, planTaskDraft, planTasksChanged, removalTasks, taskInputBody, taskProgressText, taskReason, taskSummaryText,
} from '../src/admin/work-order-tasks.ts'
import { createTicketBody, ticketSteps } from '../src/admin/tickets.ts'

const id = (prefix, n) => `${prefix}-0000-0000-0000-${String(n).padStart(12, '0')}`
const ADMIN = id('11000000', 1)
const STAFF = id('11000000', 2)
const MACHINE_1 = id('20000000', 1)
const M1_A1 = id('30000000', 1)
const M1_B1 = id('30000000', 3)
const NOW = Date.parse('2026-12-08T03:00:00Z')

function setup() {
  const state = { token: null, clock: NOW }
  const fetcher = createMockFetcher(parseSelection('all'), { now: () => state.clock, getSearch: () => '', realFetch: async () => { throw new Error('no network') } })
  configureClient({ baseUrl: '', fetcher, getToken: () => state.token, onUnauthorized: () => {} })
  state.control = fetcher.control
  return state
}
async function signIn(state, account) {
  state.token = (await authApi.login({ email: MOCK_ACCOUNTS[account], password: MOCK_PASSWORDS[account] })).accessToken
}
async function rejects(promise, status, check) {
  await assert.rejects(promise, error => error instanceof ApiError && error.status === status && (!check || check(error)))
}
let keyN = 0
const key = () => `task-key-${String(++keyN).padStart(4, '0')}`
const task = patch => ({ id: 't1', slotId: 's1', type: 'REMOVE_EXPIRED', status: 'OPEN', allowedOperations: ['REMOVE_ITEM'], ...patch })

// ---- pure rules

test('task reason: EXPIRED / DISPENSE_FAILED / DAMAGED; EMPTY_COLUMN is RESTOCK in a RESTOCK work order, else INSPECTION', () => {
  assert.deepEqual([...TASK_TYPES], ['REMOVE_EXPIRED', 'REMOVE_JAMMED', 'REMOVE_DAMAGED', 'EMPTY_COLUMN', 'GATE_SERVICE'])
  assert.deepEqual(['REMOVE_EXPIRED', 'REMOVE_JAMMED', 'REMOVE_DAMAGED'].map(type => taskReason(type, 'MAINTENANCE')), ['EXPIRED', 'DISPENSE_FAILED', 'DAMAGED'])
  assert.equal(taskReason('EMPTY_COLUMN', 'RESTOCK'), 'RESTOCK')
  assert.equal(taskReason('EMPTY_COLUMN', 'INCIDENT'), 'INSPECTION')
  assert.equal(taskReason('GATE_SERVICE', 'MAINTENANCE'), undefined)
})

test('command scope: legacy chooses the reason; safety operations always; else an OPEN task that allows it now (non-damaged first)', () => {
  const legacy = commandScope({ type: 'MAINTENANCE', legacyColumnScope: true }, undefined, 's1', 'REMOVE_ITEM')
  assert.deepEqual([legacy.allowed, legacy.chooseReason], [true, true])
  const wo = { type: 'MAINTENANCE', legacyColumnScope: false }
  assert.equal(commandScope(wo, [], 's1', 'CLOSE_COLUMN').allowed, true)
  assert.equal(commandScope(wo, [], 's1', 'CLOSE_REFILL').allowed, true)
  assert.equal(commandScope({ ...wo, type: 'RESTOCK' }, [], 's1', 'OPEN_REFILL').allowed, true, 'restock lines allow the gate')
  assert.match(commandScope(wo, undefined, 's1', 'REMOVE_ITEM').blocked, /Đang tải/)
  assert.match(commandScope(wo, [], 's1', 'REMOVE_ITEM').blocked, /không có việc nào đang mở/)
  const tasks = [task({ id: 'd', type: 'REMOVE_DAMAGED' }), task()]
  const scope = commandScope(wo, tasks, 's1', 'REMOVE_ITEM')
  assert.deepEqual([scope.allowed, scope.task.id, scope.reason, scope.noteRequired, scope.chooseReason], [true, 't1', 'EXPIRED', false, false])
  const damaged = commandScope(wo, [task({ type: 'REMOVE_DAMAGED' })], 's1', 'REMOVE_ITEM')
  assert.deepEqual([damaged.reason, damaged.noteRequired], ['DAMAGED', true])
  const blocked = commandScope(wo, [task({ allowedOperations: [], blockedReason: 'HEAD_NOT_IN_SCOPE' })], 's1', 'REMOVE_ITEM')
  assert.match(blocked.blocked, /không thuộc việc này/)
  assert.equal(commandScope(wo, [task({ status: 'DONE' })], 's1', 'REMOVE_ITEM').allowed, false)
  assert.equal(commandScope(wo, [task()], 'other', 'REMOVE_ITEM').allowed, false, 'another column')
})

test('removal by hand: tasks whose scope holds the bowl, most specific first; body with taskId, the task reason and the note', () => {
  const expired = { status: 'AVAILABLE', expiresAt: new Date(NOW - 1000).toISOString() }
  const fresh = { status: 'AVAILABLE', expiresAt: new Date(NOW + 86_400_000).toISOString() }
  assert.equal(inTaskScope('REMOVE_EXPIRED', expired, NOW), true)
  assert.equal(inTaskScope('REMOVE_EXPIRED', fresh, NOW), false)
  assert.equal(inTaskScope('REMOVE_JAMMED', { status: 'DISPENSE_FAILED' }, NOW), true)
  assert.equal(inTaskScope('EMPTY_COLUMN', { status: 'RESERVED' }, NOW), false)
  const tasks = [task({ id: 'd', type: 'REMOVE_DAMAGED' }), task({ id: 'e', type: 'EMPTY_COLUMN' }), task({ id: 'x' })]
  assert.deepEqual(removalTasks(tasks, 's1', expired, NOW).map(row => row.id), ['x', 'e', 'd'])
  assert.deepEqual(removalTasks(tasks, 's1', fresh, NOW).map(row => row.id), ['e', 'd'])
  const wo = { id: 'wo', type: 'MAINTENANCE', legacyColumnScope: false }
  assert.deepEqual(manualRemoveBody({ ...wo, legacyColumnScope: true }, undefined, ' Hộp móp '), { body: { workOrderId: 'wo', reason: 'Hộp móp' } })
  assert.match(manualRemoveBody({ ...wo, legacyColumnScope: true }, undefined, ' ').error, /Nhập lý do/)
  assert.deepEqual(manualRemoveBody(wo, task(), ''), { body: { workOrderId: 'wo', taskId: 't1', reason: 'EXPIRED' } })
  assert.deepEqual(manualRemoveBody(wo, task({ type: 'EMPTY_COLUMN' }), ' đổ '), { body: { workOrderId: 'wo', taskId: 't1', reason: 'INSPECTION', note: 'đổ' } })
  assert.match(manualRemoveBody(wo, task({ type: 'REMOVE_DAMAGED' }), '').error, /bắt buộc/)
  assert.match(manualRemoveBody(wo, task(), 'x'.repeat(451)).error, /450/)
  assert.match(manualRemoveBody(wo, undefined, 'x').error, /không có việc/)
})

test('wording: progress, summary, input body, duplicates, errors, warnings, TASK_* history', () => {
  assert.equal(taskProgressText(task({ removedCount: 1, remaining: 2 })), 'đã rút 1 hộp · còn 2 hộp cần xử lý')
  assert.equal(taskProgressText(task({ type: 'GATE_SERVICE', removedCount: 0, remaining: null })), '')
  assert.equal(taskSummaryText({ open: 0, done: 0, skipped: 0 }), '')
  assert.equal(taskSummaryText({ open: 1, done: 2, skipped: 0 }), '1 việc đang mở · 2 đã xong · 0 bỏ qua')
  assert.deepEqual(taskInputBody({ slotId: '', type: '', instructions: '' }).errors, { slotId: 'Chọn ngăn.', type: 'Chọn loại việc.' })
  assert.deepEqual(taskInputBody({ slotId: 's', type: 'GATE_SERVICE', instructions: '  ' }).body, { slotId: 's', type: 'GATE_SERVICE' })
  assert.deepEqual(taskInputBody({ slotId: 's', type: 'GATE_SERVICE', instructions: ' xem lò xo ' }).body, { slotId: 's', type: 'GATE_SERVICE', instructions: 'xem lò xo' })
  assert.equal(duplicateTask([task()], 's1', 'REMOVE_EXPIRED'), true)
  assert.equal(duplicateTask([task()], 's1', 'EMPTY_COLUMN'), false)
  for (const code of ['TASK_DUPLICATE', 'TASK_IN_USE', 'TASK_CONDITION_NOT_MET', 'TASK_NOT_REOPENABLE', 'TASKS_INCOMPLETE', 'ASSIGNEE_CANNOT_OPERATE']) {
    const described = describeTaskError(new ApiError(code === 'ASSIGNEE_CANNOT_OPERATE' ? 400 : 409, `${code}: x`))
    assert.ok(!described.message.includes(code) && described.message.length > 30, code)
  }
  assert.match(operateWarning({ canOperateMachine: false, assignee: { fullName: 'Quản trị' } }), /^Quản trị không có quyền thao tác cột/)
  assert.equal(operateWarning({ canOperateMachine: true }), '')
  assert.equal(operateWarning({ canOperateMachine: null }), '')
  assert.match(cancelColumnWarning(['B1']), /cột B1 .* vẫn đang mở/)
  assert.equal(cancelColumnWarning(null), '')
  const [step] = ticketSteps([{ id: 'e', type: 'TASK_SKIPPED', createdAt: '2026-12-08T03:00:00Z', actor: { id: STAFF, fullName: 'Nhân viên' }, note: 'Hết giờ', details: { type: 'REMOVE_EXPIRED', slotCode: 'B1' } }])
  assert.deepEqual([step.label, step.note], ['Bỏ qua việc theo cột', 'Rút hộp hết hạn · ngăn B1: Hết giờ'])
  assert.equal(ticketSteps([{ id: 'f', type: 'TASK_DONE', createdAt: '2026-12-08T03:00:00Z', details: { type: 'EMPTY_COLUMN', slotCode: 'A1' } }])[0].by, 'Hệ thống')
})

// ---- mock of the real backend

test('mock: a work order with tasks; six free buttons on its columns; the count typed after the gates finishes it; check-out needs every task closed', async () => {
  const state = setup()
  await signIn(state, 'admin')
  // ĐX-1: an ADMIN holds MAINTENANCE_COMMAND_EXECUTE, so a work order with column tasks may go to them ("Tự làm").
  const own = await workOrdersApi.create({ type: 'MAINTENANCE', machineId: MACHINE_1, title: 'Admin tự làm', assigneeId: ADMIN, tasks: [{ slotId: M1_B1, type: 'REMOVE_EXPIRED' }] })
  assert.equal(own.assignee?.id, ADMIN)
  await workOrdersApi.cancel(own.id, { version: own.version, reason: 'Thử' })
  await rejects(workOrdersApi.create({ type: 'MAINTENANCE', machineId: MACHINE_1, title: 'Trùng', assigneeId: STAFF, tasks: [{ slotId: M1_B1, type: 'REMOVE_EXPIRED' }, { slotId: M1_B1, type: 'REMOVE_EXPIRED' }] }), 409, error => error.message.startsWith('TASK_DUPLICATE'))
  const wo = await workOrdersApi.create({ type: 'MAINTENANCE', machineId: MACHINE_1, title: 'Rút hộp hết hạn B1', assigneeId: STAFF, tasks: [{ slotId: M1_B1, type: 'REMOVE_EXPIRED', instructions: 'Rút hết hộp quá hạn' }] })
  assert.deepEqual([wo.legacyColumnScope, wo.canOperateMachine, wo.taskSummary], [false, true, { open: 1, done: 0, skipped: 0 }])
  await signIn(state, 'staff')
  await checkInWork(wo.id)
  const [expired] = await workOrderTasksApi.list(wo.id)
  assert.deepEqual([expired.slotCode, expired.status, expired.remaining, expired.expectedCount, expired.needsResult, expired.blockedReason], ['B1', 'OPEN', 2, 2, true, null])
  const W = { workOrderId: wo.id }
  const run = async body => {
    const command = await maintenanceCommandsApi.gate(MACHINE_1, body.slotId ?? M1_B1, { ...W, ...body, slotId: undefined }, key())
    state.clock += 4_000
    assert.equal((await maintenanceCommandsApi.get(command.id)).status, 'COMPLETED', body.operation)
    return command
  }
  // Đợt 4 (luồng staff): no task or restock line on A1, so no button there; on B1 the six buttons are free.
  await rejects(maintenanceCommandsApi.gate(MACHINE_1, M1_A1, { operation: 'OPEN_UPPER', ...W }, key()), 409, error => error.message.startsWith('OPERATION_NOT_IN_TASKS'))
  await rejects(workOrdersApi.checkOut(wo.id, { photos: [pngBlob()], version: (await workOrdersApi.get(wo.id)).version, note: 'Xong' }), 409, error => error.message.startsWith('TASKS_INCOMPLETE'))
  await rejects(workOrderTasksApi.done(wo.id, expired.id), 409, error => error.message.startsWith('RESULT_REQUIRED'))
  const opened = await run({ operation: 'OPEN_ALL' })
  assert.equal(opened.reason, 'EXPIRED', 'the task reason')
  await run({ operation: 'CLOSE_ALL' })
  await run({ operation: 'OPEN_UPPER' })
  await rejects(workOrderTasksApi.result(wo.id, expired.id, { count: 2 }), 409, error => error.message.startsWith('COLUMN_OPEN'))
  await run({ operation: 'CLOSE_UPPER' })
  assert.equal((await workOrderTasksApi.list(wo.id))[0].status, 'OPEN', 'a close takes nothing out and finishes nothing')
  // The count typed after the gates is compared with the system: a difference needs a note.
  await rejects(workOrderTasksApi.result(wo.id, expired.id, { count: 1 }), 400, error => 'note' in error.fieldErrors)
  const done = await workOrderTasksApi.result(wo.id, expired.id, { count: 2 })
  assert.deepEqual([done.status, done.removedCount, done.reportedCount, done.expectedCount, done.doneBy?.id], ['DONE', 2, 2, 2, STAFF])
  assert.equal((await inventoryApi.list({ slotId: M1_B1, status: 'REMOVED', page: 0, size: 10 })).totalElements >= 2, true)
  await rejects(workOrderTasksApi.reopen(wo.id, done.id), 409, error => error.message.startsWith('TASK_NOT_REOPENABLE'))
  assert.deepEqual((await workOrdersApi.get(wo.id)).taskSummary, { open: 0, done: 1, skipped: 0 })
  assert.equal((await workOrdersApi.checkOut(wo.id, { photos: [pngBlob()], version: (await workOrdersApi.get(wo.id)).version, note: 'Xong' })).status, 'DONE', 'every task closed: check-out passes')
  const events = (await workOrdersApi.events(wo.id)).map(event => event.type)
  assert.ok(events.includes('TASK_DONE'), events.join(','))
})

test('mock: Admin adds, edits and (unused) deletes tasks; staff inspects, skips with a reason, reopens, finishes a damaged task with its count; removal by hand under a task', async () => {
  const state = setup()
  // Đợt 4: STAFF no longer removes boxes by hand; the legacy path under a task is checked with the permission granted back.
  state.control.setRolePermissions('STAFF', [...SEED_STAFF_PERMISSIONS, 'INVENTORY_REMOVE_EXECUTE'])
  await signIn(state, 'admin')
  const wo = await workOrdersApi.create({ type: 'MAINTENANCE', machineId: MACHINE_1, title: 'Kiểm tra A1', assigneeId: STAFF })
  const added = await workOrderTasksApi.add(wo.id, { slotId: M1_A1, type: 'REMOVE_DAMAGED' })
  assert.equal(added.task.type, 'REMOVE_DAMAGED')
  await rejects(workOrderTasksApi.add(wo.id, { slotId: M1_A1, type: 'REMOVE_DAMAGED' }), 409, error => error.message.startsWith('TASK_DUPLICATE'))
  const gate = (await workOrderTasksApi.add(wo.id, { slotId: M1_A1, type: 'GATE_SERVICE' })).task
  const edited = await workOrderTasksApi.update(wo.id, gate.id, { instructions: 'Xem lò xo cổng', version: gate.version })
  assert.equal(edited.instructions, 'Xem lò xo cổng')
  await rejects(workOrderTasksApi.update(wo.id, gate.id, { instructions: 'x', version: gate.version }), 409, error => error.message.startsWith('STALE_VERSION'))
  await workOrderTasksApi.remove(wo.id, gate.id)
  assert.deepEqual((await workOrderTasksApi.list(wo.id)).map(row => row.type), ['REMOVE_DAMAGED'])
  await signIn(state, 'staff')
  await rejects(workOrderTasksApi.skip(wo.id, added.task.id, 'x'), 409, error => error.message.startsWith('WORK_ORDER_NOT_IN_PROGRESS'))
  await checkInWork(wo.id)
  // BE #158 (RUN-11): the inspection of a damaged-bowls task is optional; nothing waits for it.
  assert.equal((await workOrderTasksApi.list(wo.id))[0].blockedReason, null)
  await rejects(workOrderTasksApi.inspect(wo.id, added.task.id, { count: 1, note: '' }), 400, error => 'note' in error.fieldErrors)
  const inspected = await workOrderTasksApi.inspect(wo.id, added.task.id, { count: 2, note: 'Móp nắp' })
  assert.deepEqual([inspected.inspectedCount, inspected.expectedCount, inspected.blockedReason], [2, 2, null])
  const box = (await inventoryApi.list({ slotId: M1_A1, status: 'AVAILABLE', sort: 'loadedAt,desc', page: 0, size: 1 })).content[0]
  await rejects(inventoryApi.remove(box.id, { workOrderId: wo.id, taskId: added.task.id, reason: 'DAMAGED' }), 400, error => error.message.startsWith('NOTE_REQUIRED'))
  await rejects(inventoryApi.remove(box.id, { workOrderId: wo.id, taskId: added.task.id, reason: 'EXPIRED', note: 'móp' }), 400, error => error.message.startsWith('REASON_MISMATCH'))
  await inventoryApi.remove(box.id, { workOrderId: wo.id, taskId: added.task.id, reason: 'DAMAGED', note: 'Hộp móp nắp' })
  const [counted] = await workOrderTasksApi.list(wo.id)
  assert.deepEqual([counted.status, counted.removedCount], ['OPEN', 1], 'REMOVE_DAMAGED never completes by itself')
  await signIn(state, 'admin')
  await rejects(workOrderTasksApi.remove(wo.id, counted.id), 409, error => error.message.startsWith('TASK_IN_USE'))
  await signIn(state, 'staff')
  const skipped = await workOrderTasksApi.skip(wo.id, counted.id, 'Không còn hộp hỏng')
  assert.deepEqual([skipped.status, skipped.skipReason], ['SKIPPED', 'Không còn hộp hỏng'])
  assert.equal((await workOrderTasksApi.reopen(wo.id, counted.id)).status, 'OPEN')
  await rejects(workOrderTasksApi.done(wo.id, counted.id), 409, error => error.message.startsWith('RESULT_REQUIRED'))
  const done = await workOrderTasksApi.result(wo.id, counted.id, { count: 1, note: 'Một hộp đã rút tay trước đó' })
  assert.deepEqual([done.status, done.doneBy?.id, done.reportedCount, done.expectedCount, done.resultNote], ['DONE', STAFF, 1, 2, 'Một hộp đã rút tay trước đó'])
})

test('mock: plan task templates are copied into the generated work order; legacy work orders keep the free reason', async () => {
  const state = setup()
  await signIn(state, 'admin')
  const plan = await maintenancePlansApi.create({ machineId: MACHINE_1, title: 'Kiểm tra cổng nạp', intervalDays: 7, leadDays: 0, firstDueDate: '2026-12-20', defaultAssigneeId: STAFF })
  const withTasks = await maintenancePlansApi.replaceTasks(plan.id, { tasks: [{ slotId: M1_A1, type: 'GATE_SERVICE', instructions: 'Tra dầu bản lề' }] })
  assert.deepEqual(withTasks.tasks.map(row => [row.slotCode, row.type, row.instructions]), [['A1', 'GATE_SERVICE', 'Tra dầu bản lề']])
  await rejects(maintenancePlansApi.replaceTasks(plan.id, { tasks: [{ slotId: M1_A1, type: 'GATE_SERVICE' }, { slotId: M1_A1, type: 'GATE_SERVICE' }] }), 409, error => error.message.startsWith('TASK_DUPLICATE'))
  const generated = await maintenancePlansApi.generateNow(plan.id)
  assert.deepEqual((await workOrderTasksApi.list(generated.id)).map(row => [row.slotCode, row.type, row.instructions]), [['A1', 'GATE_SERVICE', 'Tra dầu bản lề']])
  assert.equal(generated.assignee?.id, STAFF)
  const legacy = await workOrdersApi.get(id('61000000', 3))
  assert.deepEqual([legacy.legacyColumnScope, legacy.taskSummary], [true, { open: 0, done: 0, skipped: 0 }])
})

test('#91 wording elsewhere: machine events, activation and submission refusals, restock step while a column is open', async () => {
  const { eventView, EVENT_TYPES } = await import('../src/admin/telemetry.ts')
  const { describeStatusError, describeSlotStatusError } = await import('../src/admin/machine-detail.ts')
  const { ticketActionError } = await import('../src/admin/tickets.ts')
  const { restockStep, describeCompleteError } = await import('../src/admin/restock.ts')
  for (const type of ['MAINTENANCE_CLOSE_COLUMN_COMPLETED', 'BACKEND_COLUMN_OPEN_AT_BOOT']) assert.ok(EVENT_TYPES.includes(type), type)
  assert.match(eventView({ eventType: 'MAINTENANCE_CLOSE_COLUMN_COMPLETED', payload: { details: { bowlCount: 3, commandId: 'MC-1' } } }).summary, /cảm biến đếm 3 hộp/)
  assert.match(eventView({ eventType: 'MAINTENANCE_EMPTY_COLUMN_REJECTED', payload: { details: { reason: 'COLUMN_OPEN' } } }).summary, /một cột đang mở để xả/)
  assert.match(eventView({ eventType: 'BOOT', payload: { details: { resetReason: 'POWERON', openColumns: ['A'] } } }).summary, /Cột đang mở: A\./)
  assert.equal(eventView({ eventType: 'BOOT', payload: { details: { resetReason: 'POWERON', openColumns: [] } } }).tone, 'normal')
  // N16 of the manual test: the steps point at “Đóng tất cả” of the column task, not the old “Đóng cột, hoàn tất xả (bước 2)”.
  assert.match(describeStatusError(new ApiError(409, 'COLUMN_OPEN: column A of machine X is open')).message, /còn mở cổng.*“Đóng tất cả”/)
  assert.match(describeSlotStatusError(new ApiError(409, 'COLUMN_OPEN: x')).message, /còn mở cổng.*“Đóng tất cả”/)
  assert.match(ticketActionError(new ApiError(409, 'COLUMN_OPEN: x'), 'checkOut').message, /“Đóng tất cả”/)
  assert.doesNotMatch(ticketActionError(new ApiError(409, 'COLUMN_OPEN: x'), 'checkOut').message, /bước 2/)
  assert.match(ticketActionError(new ApiError(409, 'TASKS_INCOMPLETE: 1 task(s) still open'), 'checkOut').message, /Việc theo cột/)
  assert.match(ticketActionError(new ApiError(400, 'ASSIGNEE_CANNOT_OPERATE: x'), 'assign').message, /quyền thao tác máy/)
  const lines = [{ plannedQuantity: 2, loadedQuantity: 0 }]
  assert.equal(restockStep({ status: 'IN_PROGRESS', lines, gatesOpen: 0, columnsOpen: 1 }), 'operate')
  assert.equal(restockStep({ status: 'IN_PROGRESS', lines, gatesOpen: 0, running: { operation: 'CLOSE_COLUMN' } }), 'operate')
  assert.match(describeCompleteError(new ApiError(409, 'COLUMN_OPEN: x'), []).error.message, /Thao tác ngăn/)
})

test('history: an UPDATED event with a taskId is an instruction edit of that task', () => {
  const [edit, plain] = ticketSteps([
    { id: 'e1', type: 'UPDATED', details: { taskId: 't', type: 'GATE_SERVICE', slotCode: 'B', from: null, to: 'Lau ray' } },
    { id: 'e2', type: 'UPDATED', details: { title: 'x' } },
  ])
  assert.equal(edit.label, 'Sửa hướng dẫn việc theo cột')
  assert.equal(edit.note, 'Kiểm tra cổng nạp · ngăn B')
  assert.equal(plain.label, 'Sửa phiếu')
  assert.equal(plain.note, undefined)
})

test('task rows of the create sheet and of a plan: only complete rows, trimmed instructions; changes; plan errors', () => {
  const values = { type: 'MAINTENANCE', machineId: MACHINE_1, title: ' Rút hộp ', description: '', priority: 'NORMAL', dueAt: '', assigneeId: '' }
  assert.equal(createTicketBody(values).tasks, undefined)
  const rows = [{ slotId: M1_A1, type: 'REMOVE_EXPIRED', instructions: '  ' }, { slotId: '', type: 'EMPTY_COLUMN' }, { slotId: M1_B1, type: 'GATE_SERVICE', instructions: ' Lau cổng ' }]
  assert.deepEqual(createTicketBody(values, rows).tasks, [{ slotId: M1_A1, type: 'REMOVE_EXPIRED' }, { slotId: M1_B1, type: 'GATE_SERVICE', instructions: 'Lau cổng' }])
  assert.deepEqual(planTaskBody(rows), { tasks: createTicketBody(values, rows).tasks })
  const saved = [{ id: 'x', slotId: M1_A1, slotCode: 'A1', type: 'REMOVE_EXPIRED', instructions: null }]
  assert.deepEqual(planTaskDraft(saved), [{ slotId: M1_A1, type: 'REMOVE_EXPIRED' }])
  assert.equal(planTasksChanged(saved, planTaskDraft(saved)), false)
  assert.equal(planTasksChanged(saved, [...planTaskDraft(saved), { slotId: '', type: '' }]), false)
  assert.equal(planTasksChanged(saved, []), true)
  assert.equal(planTasksChanged(undefined, []), false)
  assert.match(describePlanTaskError(new ApiError(409, 'TASK_DUPLICATE: x')).message, /^Lịch đã lưu nhưng việc theo cột chưa lưu được: Ngăn này đã có việc cùng loại/)
  assert.match(describePlanTaskError(new ApiError(400, 'bad')).message, /quá 20 việc/)
})

test('a close belongs to the OPEN task that lists it now: the jammed bowl is asked at "Đóng ngăn dưới" once the gate is open', () => {
  const wo = { type: 'MAINTENANCE', legacyColumnScope: false }
  // BE: with the lower gate open, the task lists CLOSE_LOWER and no longer OPEN_LOWER.
  const jam = { id: 'j1', slotId: 's1', type: 'REMOVE_JAMMED', status: 'OPEN', allowedOperations: ['CLOSE_LOWER', 'OPEN_UPPER', 'FEED_ONE'] }
  const close = commandScope(wo, [jam], 's1', 'CLOSE_LOWER')
  assert.deepEqual([close.allowed, close.task?.id], [true, 'j1'])
  assert.deepEqual([commandScope(wo, [jam], 's1', 'OPEN_LOWER').allowed, commandScope(wo, [jam], 's1', 'OPEN_LOWER').task?.id], [true, 'j1'], 'ko 19/12: the 6 gate buttons stay usable')
  assert.deepEqual([commandScope(wo, [], 's1', 'CLOSE_LOWER').allowed, commandScope(wo, [], 's1', 'CLOSE_LOWER').task], [true, undefined])
  assert.equal(commandScope(wo, undefined, 's1', 'CLOSE_ALL').allowed, true, 'closing never waits for the tasks')
})

test('ko 19/12 (replaces X7): any OPEN task of a column opens all its gates; the task that lists the gate goes first', () => {
  const wo = { type: 'INCIDENT', legacyColumnScope: false }
  const all = ['OPEN_LOWER', 'OPEN_UPPER', 'OPEN_ALL', 'FEED_ONE']
  const jam = { id: 'j1', slotId: 's1', type: 'REMOVE_JAMMED', status: 'OPEN', allowedOperations: ['OPEN_LOWER', 'FEED_ONE'] }
  for (const operation of ['OPEN_LOWER', 'OPEN_UPPER', 'OPEN_ALL']) {
    const scope = commandScope(wo, [jam], 's1', operation)
    assert.deepEqual([scope.allowed, scope.task?.id], [true, 'j1'], operation)
  }
  assert.equal(commandScope(wo, [], 's1', 'OPEN_UPPER').allowed, false, 'a column without an open task stays shut')
  assert.equal(commandScope(wo, [jam], 's1', 'REMOVE_ITEM').allowed, false, 'only the gate buttons are widened')
  const expired = { id: 'e1', slotId: 's1', type: 'REMOVE_EXPIRED', status: 'OPEN', allowedOperations: all }
  assert.equal(commandScope(wo, [jam, expired], 's1', 'OPEN_ALL').task?.id, 'e1', 'the expired-bowl task opens both gates')
  assert.equal(commandScope({ type: 'RESTOCK', legacyColumnScope: false }, [jam], 's1', 'OPEN_UPPER').allowed, true, 'restock lines load through the upper gate')
})

test('ko 19/12: a column with a restock line gets all its gates without a task; a column outside the plan stays shut', () => {
  const restock = { type: 'RESTOCK', legacyColumnScope: false }
  for (const operation of ['OPEN_LOWER', 'OPEN_UPPER', 'OPEN_ALL']) {
    assert.deepEqual(commandScope(restock, [], 's1', operation, true), { allowed: true, chooseReason: false, noteRequired: false }, operation)
  }
  assert.equal(commandScope(restock, [], 's1', 'OPEN_ALL').allowed, false, 'no line, no task')
  assert.equal(commandScope(restock, [], 's1', 'REMOVE_ITEM', true).allowed, false, 'only the gate buttons are widened')
  assert.equal(commandScope({ ...restock, type: 'MAINTENANCE' }, [], 's1', 'OPEN_ALL', true).allowed, false)
  const expired = { id: 'e1', slotId: 's1', type: 'REMOVE_EXPIRED', status: 'OPEN', allowedOperations: ['OPEN_ALL'] }
  assert.equal(commandScope(restock, [expired], 's1', 'OPEN_ALL', true).task?.id, 'e1', 'an OPEN task still goes first')
})

test('FLOW-4a: a column without a bowl in place opens its upper gate after its tasks are finished', () => {
  const wo = { type: 'INCIDENT', legacyColumnScope: false }
  const done = { id: 'd1', slotId: 's1', type: 'REMOVE_DAMAGED', status: 'DONE' }
  assert.equal(commandScope(wo, [done], 's1', 'OPEN_UPPER', false, true).allowed, true)
  assert.equal(commandScope(wo, [done], 's1', 'OPEN_ALL', false, true).allowed, false, 'BE accepts only the upper gate')
  assert.equal(commandScope(wo, [done], 's1', 'OPEN_UPPER').allowed, false)
  assert.equal(commandScope(wo, [done], 's1', 'CLOSE_ALL', false, true).allowed, true)
})

test('X3: wording of a jammed-bowl task whose column has no jam left', () => {
  const task = { type: 'REMOVE_JAMMED', status: 'OPEN', remaining: 0, headReady: false, slotCode: 'A2' }
  assert.equal(jamClearedText(task), 'Ngăn A2 không còn hộp kẹt. Ngăn chưa có hộp ở vị trí bán: đóng ngăn dưới trước, nạp hàng nếu cần rồi bấm “Đóng tất cả”: hộp tự nằm ở vị trí bán. Rồi bấm “Đánh dấu xong”. Nếu việc này được tạo nhầm, bấm “Bỏ qua” và ghi lý do.')
  assert.match(jamClearedText({ ...task, headReady: true }), /Bấm “Đánh dấu xong” để đóng việc/)
  assert.equal(jamClearedText({ ...task, remaining: 1 }), '')
  assert.equal(jamClearedText({ ...task, status: 'DONE' }), '')
  assert.equal(jamClearedText({ ...task, type: 'REMOVE_EXPIRED' }), '')
})
