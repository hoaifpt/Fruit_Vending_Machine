// 2026-12-07: STAFF home "Việc của tôi" (work orders assigned to me, jammed and expired boxes on my machines), ADMIN only
// assigns field work (restock, pulling boxes, maintenance commands), the dashboard focused on revenue and machine
// activity, and the machine detail tab "Doanh thu & hoạt động" (sales reports filtered on the machine).
import test from 'node:test'
import assert from 'node:assert/strict'
import { ApiError, configureClient } from '../src/api/client.ts'
import { authApi } from '../src/api/resources.ts'
import { createMockFetcher, parseSelection } from '../src/api/mock/fetcher.ts'
import { MOCK_ACCOUNTS, MOCK_PASSWORDS } from '../src/api/mock/seed.ts'
import { buildColumns } from '../src/admin/inventory-map.ts'
import { machineLock } from '../src/admin/maintenance-commands.ts'
import { machinesOfWorkOrders } from '../src/admin/machine-work.ts'
import { visibleTabs, readDetailTab } from '../src/admin/machine-detail.ts'
import {
  EXPIRED_REASON, MY_WORK_PATH, MY_WORK_STATUSES, clearExpiredFailure, loadMyWork, myWorkQuery, removeBoxes, slotChores, sortTasks, taskFlags, taskMachines,
} from '../src/admin/my-work.ts'
import { PERMISSIONS, can, worksOnSite } from '../src/admin/permissions.ts'
import { loadOverviewCharts, machineActivity, machineSalesPath, overviewChartRange } from '../src/admin/revenue.ts'
import { canOpen, homeFor, landingFor, matchRoute, navFor } from '../src/admin/routes.ts'

const M1 = '20000000-0000-0000-0000-000000000001'
const M2 = '20000000-0000-0000-0000-000000000002'

// ---- who does field work

test('ĐX-1: ADMIN holds every permission (field work included); STAFF works on site', () => {
  for (const code of PERMISSIONS) assert.equal(can(['ADMIN'], code), true, code)
  for (const code of ['WORK_ORDER_EXECUTE', 'RESTOCK_EXECUTE', 'MAINTENANCE_COMMAND_EXECUTE']) assert.equal(can(['STAFF'], code), true, code)
  // Đợt 4: coordination is the Admin's; bowls only come out through the gate buttons of a work order.
  for (const code of ['ALERT_READ', 'ALERT_MANAGE', 'CUSTOMER_REPORT_READ', 'DASHBOARD_READ', 'INVENTORY_REMOVE_EXECUTE', 'INVENTORY_WRITE']) assert.equal(can(['STAFF'], code), false, code)
  assert.equal(worksOnSite(['STAFF']), true)
  assert.equal(worksOnSite(['ADMIN']), false, 'an ADMIN sees every work order, so they start on the overview')
  assert.equal(worksOnSite({ roles: ['STAFF'], permissions: ['MACHINE_READ'] }), false)
})

test('maintenance lock: without the permission, ask for it', () => {
  const base = { canChangeStatus: true, machineStatus: 'MAINTENANCE', connection: 'ONLINE', neverConnected: false, missing: false }
  assert.match(machineLock({ ...base, canMaintain: false }).next, /cấp quyền/)
  assert.equal(machineLock({ ...base, canMaintain: true }), null)
})

// ---- routes

test('Việc của tôi: STAFF home; an ADMIN has it in the menu too (Tự làm) but lands on the dashboard', () => {
  assert.deepEqual(matchRoute(MY_WORK_PATH), { page: 'my-work', id: undefined, permission: 'WORK_ORDER_READ_ASSIGNED', roles: ['ADMIN', 'STAFF'] })
  assert.equal(homeFor(['STAFF']), MY_WORK_PATH)
  assert.equal(landingFor(['STAFF'], null), MY_WORK_PATH)
  assert.equal(homeFor(['ADMIN']), '/admin/overview')
  assert.equal(canOpen(['STAFF'], matchRoute(MY_WORK_PATH)), true)
  assert.equal(canOpen(['ADMIN'], matchRoute(MY_WORK_PATH)), true)
  assert.equal(landingFor(['ADMIN'], MY_WORK_PATH), MY_WORK_PATH)
  assert.ok(navFor(['STAFF']).some(item => item.to === MY_WORK_PATH))
  assert.ok(navFor(['ADMIN']).some(item => item.to === MY_WORK_PATH))
  assert.equal(homeFor({ roles: ['STAFF'], permissions: ['MACHINE_READ'] }), '/admin/machines', 'without work orders: the first screen of the menu')
})

// ---- work orders

const task = (code, patch = {}) => ({ id: `wo-${code}`, code, title: code, type: 'MAINTENANCE', status: 'ASSIGNED', priority: 'NORMAL', machineId: M1, machineCode: 'M1', machineName: 'Sảnh A', overdue: false, dueAt: null, ...patch })

test('GET /work-orders/me asks for the unfinished statuses of the caller only', () => {
  assert.deepEqual(MY_WORK_STATUSES, ['ASSIGNED', 'ACCEPTED', 'IN_PROGRESS'])
  assert.deepEqual(myWorkQuery(), { status: ['ASSIGNED', 'ACCEPTED', 'IN_PROGRESS'], page: 0, size: 50 })
})

test('tasks: under way, then accepted, then to accept; then overdue, priority, nearest due (none last), code', () => {
  const tasks = [
    task('E', { dueAt: null }),
    task('D', { dueAt: '2026-12-08T03:00:00Z' }),
    task('C', { dueAt: '2026-12-07T03:00:00Z' }),
    task('B', { priority: 'URGENT' }),
    task('A', { overdue: true, priority: 'LOW' }),
    task('S', { status: 'IN_PROGRESS', priority: 'LOW' }),
    task('K', { status: 'ACCEPTED', priority: 'LOW' }),
    task('R', { status: 'PENDING_REVIEW' }),
  ]
  assert.deepEqual(sortTasks(tasks).map(t => t.code), ['S', 'K', 'A', 'B', 'C', 'D', 'E'], 'an old PENDING_REVIEW row is left out')
})

test('machines of the tasks: once each, in task order, with their tasks', () => {
  const machines = taskMachines([task('A'), task('B', { machineId: M2, machineCode: 'M2' }), task('C'), task('X', { machineId: undefined })])
  assert.deepEqual(machines.map(m => [m.code, m.tasks.map(t => t.code)]), [['M1', ['A', 'C']], ['M2', ['B']]])
})

test('task flags: to accept, overdue', () => {
  assert.deepEqual(taskFlags({ status: 'ASSIGNED', overdue: true }), ['Chờ bạn nhận việc', 'Quá hạn'])
  assert.deepEqual(taskFlags({ status: 'ACCEPTED', overdue: false }), [])
  assert.deepEqual(taskFlags({ status: 'IN_PROGRESS', overdue: true }), ['Quá hạn'])
})

test('loadMyWork reads GET /work-orders/me of the signed-in STAFF (mock backend)', async () => {
  const state = { token: null, calls: [] }
  const mock = createMockFetcher(parseSelection('all'), { now: () => Date.now(), getSearch: () => '' })
  configureClient({ baseUrl: '', fetcher: (input, init) => { state.calls.push(String(input)); return mock(input, init) }, getToken: () => state.token, onUnauthorized: () => {} })
  state.token = (await authApi.login({ email: MOCK_ACCOUNTS.staff, password: MOCK_PASSWORDS.staff })).accessToken
  state.calls.length = 0
  const page = await loadMyWork()
  assert.match(state.calls[0], /\/work-orders\/me\?/)
  assert.match(state.calls[0], /status=ASSIGNED&status=ACCEPTED&status=IN_PROGRESS/)
  for (const row of page.content) assert.ok(MY_WORK_STATUSES.includes(row.status), row.status)
})

// ---- slots needing someone

const slot = (id, slotCode) => ({ id, machineId: M1, slotCode, capacity: 6, status: 'ACTIVE', createdAt: '', updatedAt: '' })
let seq = 0
const box = (slotId, patch = {}) => {
  seq += 1
  return { id: `70000000-0000-0000-0000-${String(seq).padStart(12, '0')}`, slotId, machineId: M1, status: 'AVAILABLE', expired: false, productName: 'Xoài', batchCode: 'B', expiresAt: '2026-12-20T01:00:00Z', loadedAt: `2026-12-01T0${seq % 10}:00:00Z`, ...patch }
}

test('chores: a jammed head is pulled by the machine; expired boxes (not held, not jammed) are cleared head first', () => {
  const columns = buildColumns([slot('a', 'A'), slot('b', 'B'), slot('c', 'C')], [
    box('a', { status: 'DISPENSE_FAILED', loadedAt: '2026-12-01T00:00:00Z' }),
    box('a', { status: 'EXPIRED', loadedAt: '2026-12-01T01:00:00Z' }),
    box('b', { expired: true, loadedAt: '2026-12-01T00:00:00Z' }),
    box('b', { status: 'RESERVED', expired: true, loadedAt: '2026-12-01T01:00:00Z' }),
    box('b', { status: 'EXPIRED', loadedAt: '2026-12-01T02:00:00Z' }),
    box('c', {}),
  ])
  const chores = slotChores(columns)
  assert.deepEqual(chores.map(c => [c.kind, c.column.slot.slotCode, c.kind === 'expired' ? c.items.length : 1]), [['jammed', 'A', 1], ['expired', 'A', 1], ['expired', 'B', 2]])
  assert.deepEqual(slotChores(buildColumns([slot('c', 'C')], [box('c', {})])), [], 'a healthy slot needs nothing')
})

test('clearing expired boxes: one call per box in order, stops at the first refusal and says how far it went', async () => {
  const items = [{ id: '1' }, { id: '2' }, { id: '3' }]
  const seen = []
  assert.deepEqual(await removeBoxes(items, async item => { seen.push(item.id) }), { done: 3 })
  assert.deepEqual(seen, ['1', '2', '3'])
  const refusal = new ApiError(409, 'Hộp vừa đổi trạng thái.')
  const result = await removeBoxes(items, async item => { if (item.id === '2') throw refusal })
  assert.equal(result.done, 1)
  assert.equal(result.failed.item.id, '2')
  assert.match(clearExpiredFailure(1, 3, refusal), /^Đã ghi nhận rút 1\/3 hộp/)
  assert.match(clearExpiredFailure(0, 3, refusal), /^Chưa rút được hộp nào/)
  assert.equal(EXPIRED_REASON, 'Hộp hết hạn')
})

// ---- revenue and activity

test('machine detail: the sales tab only with REPORT_SALES_READ, right after the overview', () => {
  assert.deepEqual(visibleTabs(true, true), ['overview', 'sales', 'sensors', 'maintenance', 'slots', 'kiosk'])
  assert.deepEqual(visibleTabs(false), ['overview', 'sensors', 'maintenance', 'slots'])
  assert.equal(readDetailTab(new URLSearchParams('tab=sales'), false, true), 'sales')
  assert.equal(readDetailTab(new URLSearchParams('tab=sales'), false, false), 'overview', 'STAFF never sees sales figures')
  assert.equal(machineSalesPath(M1), `/admin/machines/${M1}?tab=sales`)
  assert.equal(machineSalesPath('nope'), '/admin/machines')
})

test('activity per machine: most revenue first, then orders, then code; idle machines counted apart', () => {
  const report = { machines: [
    { machineId: 'a', code: 'M3', name: 'C', ordersSold: 2, netRevenue: 70_000 },
    { machineId: 'b', code: 'M1', name: 'A', ordersSold: 5, netRevenue: 70_000 },
    { machineId: 'c', code: 'M2', name: 'B', ordersSold: 0, netRevenue: 0 },
    { machineId: 'd', code: 'M4', name: 'D', ordersSold: 1, netRevenue: -10_000 },
    { machineId: 'e', code: 'M0', name: 'E', ordersSold: 9, netRevenue: 200_000 },
  ] }
  const { rows, idle, total } = machineActivity(report)
  assert.deepEqual(rows.map(row => row.code), ['M0', 'M1', 'M3', 'M4'])
  assert.equal(idle, 1)
  assert.equal(total, 5)
  assert.equal(machineActivity(report, 2).rows.length, 2)
  assert.deepEqual(machineActivity(undefined), { rows: [], idle: 0, total: 0 })
})

test('charts loader: dashboard adds every machine; a machine scope filters every call on it and adds its summary', async () => {
  const calls = []
  configureClient({ baseUrl: '', getToken: () => 't', onUnauthorized: () => {}, fetcher: async input => {
    const url = String(input)
    calls.push(url)
    const data = url.includes('/machines') ? { machines: [] } : url.includes('/summary') ? { ordersSold: 3 } : url.includes('/peak-hours') ? { hours: [] } : { buckets: [] }
    return new Response(JSON.stringify({ data }), { status: 200, headers: { 'Content-Type': 'application/json' } })
  } })
  const today = '2026-12-07'
  const range = overviewChartRange('week', today)
  const dashboard = await loadOverviewCharts('week', today, undefined, { byMachine: true })
  assert.deepEqual(calls.map(url => new URL(url, 'https://x.invalid').pathname.split('/').pop()).sort(), ['machines', 'peak-hours', 'timeseries'])
  assert.ok(calls.every(url => !url.includes('machineId')))
  assert.ok(dashboard.machines && !dashboard.summary)
  assert.equal(dashboard.from, range.from)
  calls.length = 0
  const machine = await loadOverviewCharts('day', today, undefined, { machineId: M1, byMachine: true })
  assert.deepEqual(calls.map(url => new URL(url, 'https://x.invalid').pathname.split('/').pop()).sort(), ['peak-hours', 'summary', 'timeseries'])
  assert.ok(calls.every(url => new URL(url, 'https://x.invalid').searchParams.getAll('machineId').join() === M1), 'every figure is this machine only')
  assert.equal(machine.machineId, M1)
  assert.equal(machine.summary.ordersSold, 3)
  assert.equal(machine.machines, undefined)
})

test('X4: Tồn kho of field work covers the machines of its open work orders, once each', () => {
  const orders = [
    { machineId: 'm2', machineCode: 'FV-02', machineName: 'Máy sảnh B', status: 'IN_PROGRESS' },
    { machineId: 'm1', machineCode: 'FV-01', machineName: 'Máy sảnh A', status: 'ASSIGNED' },
    { machineId: 'm2', machineCode: 'FV-02', machineName: 'Máy sảnh B', status: 'ACCEPTED' },
    { machineId: 'm3', machineCode: 'FV-03', machineName: 'Máy sảnh C', status: 'DONE' },
  ]
  assert.deepEqual(machinesOfWorkOrders(orders).map(machine => [machine.value, machine.label]), [['m1', 'Máy sảnh A · FV-01'], ['m2', 'Máy sảnh B · FV-02']])
  assert.deepEqual(machinesOfWorkOrders(undefined), [])
})
