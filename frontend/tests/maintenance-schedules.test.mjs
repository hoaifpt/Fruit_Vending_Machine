// FE 7.3 Lịch bảo trì on the real API (/maintenance-plans of api.yaml, backend #70, docs/maintenance-plans.md): calendar
// days in Vietnam, due state of a row, URL filters, create/update bodies (version, clearDefaultAssignee, nextDueDate), error
// text, and the mock that plays the backend (work order created leadDays before the due day, next due day after DONE /
// CANCELLED, generate-now, activate / deactivate, STALE_VERSION).
import test from 'node:test'
import assert from 'node:assert/strict'
import { needsMonorepo, readMonorepoFile } from './monorepo.mjs'
import { ApiError, configureClient } from '../src/api/client.ts'
import { authApi, maintenancePlansApi, workOrdersApi } from '../src/api/resources.ts'
import { checkInWork, checkOutWork } from './helpers.mjs'
import { createMockFetcher, groupOf, parseSelection } from '../src/api/mock/fetcher.ts'
import { MOCK_ACCOUNTS, MOCK_PASSWORDS } from '../src/api/mock/seed.ts'
import { ROLE_PERMISSIONS } from '../src/admin/permissions.ts'
import { NAV, matchRoute } from '../src/admin/routes.ts'
import {
  PLAN_STALE, SCHEDULES_MISSING, SCHEDULES_PATH, addDays, createScheduleBody, daysBetween, dueInfo, dueInstant, dueLabel, formatDay, intervalText, isDateString,
  isStaleSchedule, leadText, REPEAT_OPTIONS, addPeriod, newScheduleValues, previewFirstDue, readScheduleFilters, scheduleActionError, scheduleListQuery, scheduleValues, schedulesAvailability,
  updateScheduleBody, validateSchedule, vietnamDate, vietnamDateOf,
} from '../src/admin/maintenance-schedules.ts'

const yaml = readMonorepoFile('api-contract/api.yaml')?.replace(/\r\n/g, '\n')
const NEEDS_CONTRACT = needsMonorepo('api-contract/api.yaml')
const id = (prefix, n) => `${prefix}-0000-0000-0000-${String(n).padStart(12, '0')}`
const MACHINE_1 = id('20000000', 1)
const MACHINE_3 = id('20000000', 3)
const STAFF = id('11000000', 2)
const P = n => id('62000000', n)
const NOW = Date.parse('2026-12-04T03:00:00Z') // 10:00 on 04/12/2026 in Vietnam
const TODAY = '2026-12-04'

function setup() {
  const state = { token: null, clock: NOW }
  const fetcher = createMockFetcher(parseSelection('all'), { now: () => state.clock, getSearch: () => '' })
  configureClient({ baseUrl: '', fetcher, getToken: () => state.token, onUnauthorized: () => {} })
  return state
}
async function signIn(state, account) {
  state.token = (await authApi.login({ email: MOCK_ACCOUNTS[account], password: MOCK_PASSWORDS[account] })).accessToken
}
async function rejects(promise, status, check) {
  await assert.rejects(promise, error => error instanceof ApiError && error.status === status && (!check || check(error)))
}
const plan = fields => ({ id: P(9), machineId: MACHINE_1, title: 'Vệ sinh', instructions: null, intervalDays: 7, leadDays: 1, dueTime: '17:00', priority: 'NORMAL', defaultAssignee: null, nextDueDate: '2026-12-10', active: true, overdue: false, version: 3, ...fields })

test('calendar days in Vietnam: midnight is 17:00 UTC; dates cross months, years and 29/02', () => {
  assert.equal(vietnamDate(Date.parse('2026-12-04T16:59:59Z')), '2026-12-04')
  assert.equal(vietnamDate(Date.parse('2026-12-04T17:00:00Z')), '2026-12-05')
  assert.equal(vietnamDateOf('2026-12-31T18:00:00Z'), '2027-01-01')
  assert.equal(addDays('2028-02-28', 1), '2028-02-29')
  assert.equal(addDays('2026-12-30', 7), '2027-01-06')
  assert.equal(daysBetween('2026-12-04', '2026-12-01'), -3)
  assert.equal(dueInstant('2026-12-05'), '2026-12-04T17:00:00.000Z')
  assert.equal(isDateString('2026-02-31'), false)
  assert.equal(formatDay('2026-12-04'), '04/12/2026')
})

test('due state of a row from nextDueDate and overdue: overdue, working (past, work order open), today, soon, later, off', () => {
  const at = day => dueInfo(plan({ nextDueDate: day }), NOW)
  assert.deepEqual(dueInfo(plan({ nextDueDate: '2026-12-01', overdue: true }), NOW), { state: 'overdue', date: '2026-12-01', days: -3 })
  assert.equal(dueLabel(dueInfo(plan({ nextDueDate: '2026-12-01', overdue: true }), NOW)), 'Quá hạn 3 ngày, chưa có phiếu')
  assert.equal(dueLabel(at('2026-12-01')), 'Quá hạn 3 ngày · phiếu đang mở')
  assert.equal(dueLabel(at(TODAY)), 'Đến hạn hôm nay')
  assert.equal(dueLabel(at('2026-12-07')), 'Sắp đến hạn · còn 3 ngày')
  assert.equal(dueLabel(at('2026-12-08')), 'Còn 4 ngày')
  assert.equal(dueLabel(dueInfo(plan({ active: false }), NOW)), 'Đã tắt')
  assert.equal(intervalText({ intervalDays: 7 }), 'Hàng tuần', 'an older plan of 7 days reads weekly')
  assert.deepEqual([1, 30, 365, 14].map(days => intervalText({ intervalDays: days })), ['Hàng ngày', 'Hàng tháng', 'Hàng năm', 'Mỗi 14 ngày'])
  assert.equal(intervalText({ repeatUnit: 'MONTHLY', intervalDays: 30 }), 'Hàng tháng')
  assert.deepEqual(REPEAT_OPTIONS.map(option => option.value), ['DAILY', 'WEEKLY', 'MONTHLY', 'YEARLY'])
  assert.equal(leadText(0), 'tạo phiếu đúng ngày đến hạn')
  assert.equal(leadText(2), 'tạo phiếu trước 2 ngày')
})

test('contract: plan paths, PATCH with version and clearDefaultAssignee, no delete; permissions READ both roles, MANAGE admin; route kept', NEEDS_CONTRACT, () => {
  for (const path of ['/maintenance-plans', '/maintenance-plans/upcoming', '/maintenance-plans/{id}', '/maintenance-plans/{id}/activate', '/maintenance-plans/{id}/deactivate', '/maintenance-plans/{id}/generate-now', '/maintenance-plans/{id}/work-orders']) {
    assert.ok(yaml.includes(`"/api/v1${path}":`), path)
  }
  assert.ok(yaml.includes('"clearDefaultAssignee"'))
  assert.ok(ROLE_PERMISSIONS.STAFF.includes('MAINTENANCE_PLAN_READ') && !ROLE_PERMISSIONS.STAFF.includes('MAINTENANCE_PLAN_MANAGE'))
  assert.equal(matchRoute(SCHEDULES_PATH)?.page, 'maintenance-schedules')
  assert.equal(NAV.find(item => item.to === SCHEDULES_PATH)?.permission, 'MAINTENANCE_PLAN_READ')
  assert.equal(groupOf('/maintenance-plans'), 'maintenance-schedules')
})

test('URL filters keep contract values only and become the list query (no sort parameter)', () => {
  const filters = readScheduleFilters(new URLSearchParams(`machineId=${MACHINE_1}&active=false&page=2&sort=createdAt,desc`))
  assert.deepEqual(scheduleListQuery(filters, 20), { page: 2, size: 20, machineId: MACHINE_1, active: false })
  assert.deepEqual(scheduleListQuery(readScheduleFilters(new URLSearchParams('machineId=x&active=maybe')), 20), { page: 0, size: 20, machineId: undefined, active: undefined })
})

test('form checks: a repeat, lead 0..30 and below the shortest repeat, time HH:mm, due day from today (an unchanged past one is fine)', () => {
  const values = { ...newScheduleValues(), machineId: MACHINE_1, title: 'Vệ sinh', defaultAssigneeId: STAFF }
  assert.equal(values.repeatUnit, 'WEEKLY')
  assert.deepEqual(validateSchedule(values, NOW), {})
  // Backend #101: the default assignee is required.
  assert.match(validateSchedule({ ...values, defaultAssigneeId: '' }, NOW).defaultAssigneeId, /Chọn nhân viên/)
  assert.ok(validateSchedule({ ...values, repeatUnit: 'HOURLY' }, NOW).repeatUnit)
  assert.ok(validateSchedule({ ...values, repeatUnit: '', intervalDays: '0' }, NOW).repeatUnit)
  assert.ok(validateSchedule({ ...values, leadDays: '7' }, NOW).leadDays)
  assert.equal(validateSchedule({ ...values, repeatUnit: 'DAILY', leadDays: '1' }, NOW).leadDays, 'Lịch hàng ngày chỉ tạo phiếu đúng ngày (0).')
  assert.equal(validateSchedule({ ...values, repeatUnit: 'MONTHLY', leadDays: '28' }, NOW).leadDays, 'Phải nhỏ hơn 28 ngày.', 'February is the shortest month')
  assert.deepEqual(validateSchedule({ ...values, repeatUnit: 'YEARLY', leadDays: '30' }, NOW), {})
  assert.ok(validateSchedule({ ...values, leadDays: '31', repeatUnit: 'YEARLY' }, NOW).leadDays)
  assert.ok(validateSchedule({ ...values, dueTime: '25:00' }, NOW).dueTime)
  assert.ok(validateSchedule({ ...values, dueDate: '2026-12-03' }, NOW).dueDate)
  const current = plan({ nextDueDate: '2026-12-01', defaultAssignee: { id: STAFF, fullName: 'Nhân viên vận hành' } })
  assert.deepEqual(validateSchedule(scheduleValues(current), NOW, current), {}, 'an overdue plan can still be edited')
  assert.ok(validateSchedule({ ...scheduleValues(current), dueDate: '' }, NOW, current).dueDate)
})

test('addPeriod: a day, a week, or the same day next month / year, the last day of a shorter month', () => {
  assert.equal(addPeriod('2026-12-31', 'DAILY'), '2027-01-01')
  assert.equal(addPeriod('2026-12-29', 'WEEKLY'), '2027-01-05')
  assert.equal(addPeriod('2026-12-15', 'MONTHLY'), '2027-01-15')
  assert.equal(addPeriod('2027-01-31', 'MONTHLY'), '2027-02-28')
  assert.equal(addPeriod('2028-01-31', 'MONTHLY'), '2028-02-29')
  assert.equal(addPeriod('2028-02-29', 'YEARLY'), '2029-02-28')
  assert.equal(addPeriod('2026-12-13', 'YEARLY'), '2027-12-13')
})

test('create body: required fields and the filled optional ones; preview of the first due day and the day its work order appears', () => {
  const values = { ...newScheduleValues(), machineId: MACHINE_1, title: ' Vệ sinh khay ', defaultAssigneeId: STAFF, instructions: '  ' }
  assert.deepEqual(createScheduleBody(values), { machineId: MACHINE_1, title: 'Vệ sinh khay', intervalDays: 7, repeatUnit: 'WEEKLY', leadDays: 1, dueTime: '17:00', priority: 'NORMAL', defaultAssigneeId: STAFF })
  assert.deepEqual([createScheduleBody({ ...values, repeatUnit: 'MONTHLY' })].map(body => [body.repeatUnit, body.intervalDays]), [['MONTHLY', 30]])
  assert.deepEqual(createScheduleBody({ ...values, dueDate: '2026-12-20' }).firstDueDate, '2026-12-20')
  assert.deepEqual(previewFirstDue(values, NOW), { due: '2026-12-11', createdOn: '2026-12-10', days: 7 })
  assert.deepEqual(previewFirstDue({ ...values, dueDate: TODAY }, NOW), { due: TODAY, createdOn: TODAY, days: 0 })
  assert.equal(previewFirstDue({ ...values, repeatUnit: '' }, NOW), undefined)
  assert.equal(previewFirstDue({ ...values, repeatUnit: 'MONTHLY' }, NOW).due, '2027-01-04', 'a month by the calendar, not 30 days')
  assert.equal(previewFirstDue({ ...values, repeatUnit: 'YEARLY' }, NOW).due, '2027-12-04')
})

test('update body: version plus only what changed; cleared instructions ""; the assignee is never cleared; undefined when unchanged', () => {
  const current = plan({ instructions: 'Lau khay', defaultAssignee: { id: STAFF, fullName: 'Nhân viên vận hành' } })
  assert.equal(updateScheduleBody(current, scheduleValues(current)), undefined)
  assert.deepEqual(updateScheduleBody(current, { ...scheduleValues(current), instructions: '', defaultAssigneeId: '', repeatUnit: 'MONTHLY', dueDate: '2026-12-12' }),
    { version: 3, instructions: '', repeatUnit: 'MONTHLY', intervalDays: 30, nextDueDate: '2026-12-12' })
  const older = plan({ intervalDays: 14 })
  assert.equal(scheduleValues(older).repeatUnit, '', 'an older 14-day plan keeps its days until a repeat is chosen')
  assert.equal(updateScheduleBody(older, scheduleValues(older)), undefined)
  assert.deepEqual(updateScheduleBody(plan(), { ...scheduleValues(plan()), defaultAssigneeId: STAFF, dueTime: '08:30' }), { version: 3, dueTime: '08:30', defaultAssigneeId: STAFF })
})

test('errors: 404/405/501 mean "chưa có"; STALE_VERSION and generate-now codes explained; which ones close the dialog', () => {
  assert.equal(schedulesAvailability(new ApiError(404, 'x')), 'missing')
  assert.equal(scheduleActionError(new ApiError(501, 'x'), 'create').message, SCHEDULES_MISSING)
  assert.equal(scheduleActionError(new ApiError(409, 'STALE_VERSION: x'), 'update').message, PLAN_STALE)
  assert.match(scheduleActionError(new ApiError(409, 'PLAN_HAS_OPEN_WORK_ORDER: x'), 'generate').message, /chưa xong/)
  assert.match(scheduleActionError(new ApiError(409, 'MACHINE_INACTIVE: x'), 'create').message, /Ngừng hoạt động/)
  assert.equal(isStaleSchedule(new ApiError(409, 'STALE_VERSION: x'), 'update'), true)
  assert.equal(isStaleSchedule(new ApiError(409, 'MACHINE_INACTIVE: x'), 'create'), false)
  assert.equal(isStaleSchedule(new ApiError(409, 'x'), 'activate'), true)
  assert.equal(isStaleSchedule(new ApiError(400, 'x'), 'update'), false)
})

test('mock: seed plans by next due day; overdue only without an open work order; upcoming within N days; staff read only', async () => {
  const state = setup()
  await signIn(state, 'staff')
  const page = await maintenancePlansApi.list({ page: 0, size: 20 })
  assert.equal(page.totalElements, 4)
  assert.deepEqual(page.content.map(row => row.id), [P(3), P(2), P(1), P(4)])
  const [late, soon] = page.content
  assert.deepEqual([late.nextDueDate, late.overdue, late.currentWorkOrder.id], [addDays(TODAY, -3), false, id('61000000', 5)])
  assert.deepEqual([soon.nextDueDate, soon.currentWorkOrder], [addDays(TODAY, 2), null])
  assert.equal(page.content.find(row => row.id === P(1)).lastCompletedAt !== null, true)
  assert.deepEqual((await maintenancePlansApi.list({ active: false, page: 0, size: 20 })).content.map(row => row.id), [P(4)])
  assert.deepEqual((await maintenancePlansApi.upcoming({ days: 3 })).map(row => row.id), [P(3), P(2)])
  await rejects(maintenancePlansApi.upcoming({ days: 91 }), 400)
  await rejects(maintenancePlansApi.create({ machineId: MACHINE_1, title: 'x', intervalDays: 7 }), 403)
  assert.equal((await workOrdersApi.mine({ page: 0, size: 20 })).totalElements, 5, 'reading plans created no work order on the seed (3 + the 2 evidence seeds of #82)')
})

test('Tiêu chí xong (mock): a plan due within its lead days gets its work order at once; DONE moves the due day to completion + N', async () => {
  const state = setup()
  await signIn(state, 'admin')
  await rejects(maintenancePlansApi.create({ machineId: MACHINE_1, title: 'x', intervalDays: 7, leadDays: 7 }), 400, error => !!error.fieldErrors.leadDays)
  await rejects(maintenancePlansApi.create({ machineId: MACHINE_1, title: 'x', intervalDays: 7, firstDueDate: '2026-12-01' }), 400, error => !!error.fieldErrors.firstDueDate)
  await rejects(maintenancePlansApi.create({ machineId: MACHINE_3, title: 'x', intervalDays: 7 }), 409, error => error.message.startsWith('MACHINE_INACTIVE'))
  const created = await maintenancePlansApi.create({ machineId: MACHINE_1, title: 'Kiểm tra gioăng', intervalDays: 7, leadDays: 1, firstDueDate: addDays(TODAY, 1), defaultAssigneeId: STAFF })
  assert.equal(created.nextDueDate, addDays(TODAY, 1))
  const current = created.currentWorkOrder
  assert.equal(current.status, 'ASSIGNED', 'due tomorrow with 1 lead day: generated now and given to the default assignee')
  const order = await workOrdersApi.get(current.id)
  assert.deepEqual([order.type, order.source, order.maintenancePlan.id, order.scheduledFor, order.dueAt], ['MAINTENANCE', 'SCHEDULE', created.id, addDays(TODAY, 1), `${addDays(TODAY, 1)}T10:00:00.000Z`])
  await rejects(maintenancePlansApi.generateNow(created.id), 409, error => error.message.startsWith('PLAN_HAS_OPEN_WORK_ORDER'))
  // The default assignee accepts, checks in and checks out (V33); the plan moves on at the check-out.
  await signIn(state, 'staff')
  await checkInWork(order.id)
  await signIn(state, 'admin')
  assert.equal((await maintenancePlansApi.get(created.id)).currentWorkOrder.status, 'IN_PROGRESS')
  await signIn(state, 'staff')
  await checkOutWork(order.id, 'Đã kiểm tra')
  await signIn(state, 'admin')
  const after = await maintenancePlansApi.get(created.id)
  assert.deepEqual([after.nextDueDate, after.currentWorkOrder, !!after.lastCompletedAt], [addDays(TODAY, 7), null, true])
  assert.deepEqual((await maintenancePlansApi.workOrders(created.id)).map(row => [row.code, row.status]), [[order.code, 'DONE']])
  // Draft (BE spec 9e): a monthly plan is due the same day next month, not 30 days on; its lead stays below 28 days.
  await rejects(maintenancePlansApi.create({ machineId: MACHINE_1, title: 'x', intervalDays: 30, repeatUnit: 'MONTHLY', leadDays: 28 }), 400, error => !!error.fieldErrors.leadDays)
  await rejects(maintenancePlansApi.create({ machineId: MACHINE_1, title: 'x', intervalDays: 7, repeatUnit: 'HOURLY' }), 400, error => !!error.fieldErrors.repeatUnit)
  const monthly = await maintenancePlansApi.create({ machineId: MACHINE_1, title: 'Vệ sinh tủ lạnh', intervalDays: 30, repeatUnit: 'MONTHLY', leadDays: 0 })
  assert.deepEqual([monthly.repeatUnit, monthly.nextDueDate], ['MONTHLY', addPeriod(TODAY, 'MONTHLY')])
  const patched = await maintenancePlansApi.update(monthly.id, { version: monthly.version, title: 'Vệ sinh tủ lạnh' })
  assert.equal(patched.version, monthly.version, 'an unchanged plan keeps its version')
  const yearly = await maintenancePlansApi.update(monthly.id, { version: monthly.version, repeatUnit: 'YEARLY', intervalDays: 365 })
  assert.equal(yearly.repeatUnit, 'YEARLY')
})

test('mock: PATCH needs the current version (STALE_VERSION), clears the default assignee; generate-now, deactivate and activate', async () => {
  const state = setup()
  await signIn(state, 'admin')
  const soon = await maintenancePlansApi.get(P(2))
  await rejects(maintenancePlansApi.update(P(2), { version: soon.version + 1, title: 'x' }), 409, error => error.message.startsWith('STALE_VERSION'))
  await rejects(maintenancePlansApi.update(P(2), { title: 'x' }), 400, error => !!error.fieldErrors.version)
  const changed = await maintenancePlansApi.update(P(2), { version: soon.version, title: 'Kiểm tra cảm biến', defaultAssigneeId: STAFF })
  assert.deepEqual([changed.title, changed.defaultAssignee.id, changed.version], ['Kiểm tra cảm biến', STAFF, soon.version + 1])
  const cleared = await maintenancePlansApi.update(P(2), { version: changed.version, clearDefaultAssignee: true })
  assert.equal(cleared.defaultAssignee, null)
  const generated = await maintenancePlansApi.generateNow(P(2))
  assert.deepEqual([generated.source, generated.status, generated.scheduledFor], ['SCHEDULE', 'OPEN', addDays(TODAY, 2)])
  await workOrdersApi.cancel(generated.id, { reason: 'Bỏ lần này', version: generated.version })
  assert.equal((await maintenancePlansApi.get(P(2))).nextDueDate, addDays(TODAY, 16), 'cancelled: scheduled day + interval')
  const off = await maintenancePlansApi.deactivate(P(2))
  assert.equal(off.active, false)
  await rejects(maintenancePlansApi.generateNow(P(2)), 409, error => error.message.startsWith('MAINTENANCE_PLAN_INACTIVE'))
  assert.equal((await maintenancePlansApi.activate(P(2))).active, true)
})
