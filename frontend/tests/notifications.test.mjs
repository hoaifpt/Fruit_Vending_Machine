// Đợt 2 ĐX-8: notifications with a target page. Pure rules (where a click goes, badge, labels, time), the bell's polling,
// and the mock end to end: who gets which notification (alerts, assignment, decline, cancel, customer report, refund),
// own notifications only, read one / read all, and each type opening the right page.
import test from 'node:test'
import assert from 'node:assert/strict'
import { ApiError, configureClient } from '../src/api/client.ts'
import { authApi, notificationsApi, workOrdersApi } from '../src/api/resources.ts'
import { createMockFetcher, parseSelection } from '../src/api/mock/fetcher.ts'
import { MOCK_ACCOUNTS, MOCK_PASSWORDS, createStore } from '../src/api/mock/seed.ts'
import { actionPathOf, notifyCustomerReport } from '../src/api/mock/notifications.ts'
import {
  NOTIFICATION_PAGE_SIZE, isAdminPath, notificationBadge, notificationBellLabel, notificationQuery, notificationTarget, notificationTime, notificationTypeLabel, unreadAnnouncement,
} from '../src/admin/notifications.ts'
import { settleNotifications, workIsOver } from '../src/admin/notification-settle.ts'
import { createNotificationBell } from '../src/admin/notification-bell.ts'

const id = (prefix, n) => `${prefix}-0000-0000-0000-${String(n).padStart(12, '0')}`
const MACHINE_2 = id('20000000', 2)
const STAFF = id('11000000', 2)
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
async function all(state, account) {
  await signIn(state, account)
  return (await notificationsApi.mine({ size: 100 })).content
}

// ---- pure rules

test('a notification opens its own page; an unsafe actionPath falls back to the target', () => {
  assert.equal(notificationTarget({ actionPath: '/admin/tickets?new=restock&machineId=m', targetType: 'ALERT', targetId: 'a' }), '/admin/tickets?new=restock&machineId=m')
  // Backend #106 paths.
  assert.equal(notificationTarget({ actionPath: '/admin/tickets/new?machineId=m&from=low-stock&alertId=a', targetType: 'ALERT', targetId: 'a' }), '/admin/tickets?new=restock&machineId=m&alertId=a')
  assert.equal(notificationTarget({ actionPath: '/admin/maintenance-schedules/p1', targetType: 'MAINTENANCE_PLAN', targetId: 'p1' }), '/admin/maintenance-schedules')
  assert.equal(notificationTarget({ actionPath: '/admin/my-work/w1', targetType: 'WORK_ORDER', targetId: 'w1' }), '/admin/my-work/w1')
  for (const bad of ['https://evil.test/admin', '//evil.test', '/admin\\x', '/admin/x y', '/kiosk', '/administrator', '/admin/"x']) {
    assert.equal(isAdminPath(bad), false, bad)
  }
  assert.equal(notificationTarget({ actionPath: 'https://evil.test', targetType: 'ALERT', targetId: 'a 1' }), '/admin/alerts/a%201')
  assert.equal(notificationTarget({ targetType: 'WORK_ORDER', targetId: 'w' }), '/admin/tickets/w')
  assert.equal(notificationTarget({ targetType: 'CUSTOMER_REPORT', targetId: 'r' }), '/admin/customer-reports/r')
  assert.equal(notificationTarget({ targetType: 'PAYMENT', targetId: 'p' }), '/admin/refunds?paymentId=p')
  assert.equal(notificationTarget({ targetType: 'MACHINE', targetId: 'm' }), '/admin/machines/m')
  assert.equal(notificationTarget({ workOrderId: 'w' }), '/admin/tickets/w', 'an older notification without a target still opens its work order')
  assert.equal(notificationTarget({ alertId: 'a' }), '/admin/alerts/a')
  assert.equal(notificationTarget({}), undefined)
})

test('badge, bell label, type label, time and announcement', () => {
  assert.equal(notificationBadge(5), '5')
  assert.equal(notificationBadge(120), '99+')
  assert.equal(notificationBellLabel(undefined), 'Thông báo')
  assert.equal(notificationBellLabel(0), 'Thông báo: không có thông báo chưa đọc')
  assert.equal(notificationBellLabel(3), 'Thông báo: 3 chưa đọc')
  assert.equal(notificationTypeLabel({ type: 'COLUMN_OPEN_TOO_LONG' }), 'Cổng mở quá lâu')
  assert.equal(notificationTime(new Date(NOW - 20_000).toISOString(), NOW), 'vừa xong')
  assert.equal(notificationTime(new Date(NOW - 5 * 60_000).toISOString(), NOW), '5 phút trước')
  assert.equal(notificationTime(new Date(NOW - 3 * 3_600_000).toISOString(), NOW), '3 giờ trước')
  assert.equal(notificationTime(null, NOW), '')
  assert.equal(unreadAnnouncement(undefined, 4), '', 'nothing on the first load')
  assert.equal(unreadAnnouncement(2, 3), 'Có 1 thông báo mới.')
  assert.equal(unreadAnnouncement(2, 5), 'Có 3 thông báo mới.')
  assert.equal(unreadAnnouncement(5, 2), '')
  assert.deepEqual(notificationQuery(true, 0), { unreadOnly: true, page: 0, size: NOTIFICATION_PAGE_SIZE })
})

test('the bell polls the unread count, announces a rise and turns off on 403', async () => {
  const timers = []
  const changes = []
  let unread = 1, fail = null
  const bell = createNotificationBell({
    load: async () => { if (fail) throw fail; return { unread } }, intervalMs: 30_000, onChange: snapshot => changes.push(snapshot),
    setTimer: (callback, ms) => { timers.push({ callback, ms }); return timers.length }, clearTimer: () => {},
  })
  bell.start()
  await new Promise(resolve => setTimeout(resolve, 0))
  assert.equal(bell.snapshot.status, 'ready')
  assert.equal(bell.snapshot.unread, 1)
  assert.equal(bell.snapshot.announcement, '')
  assert.equal(timers.at(-1).ms, 30_000)
  unread = 3
  timers.at(-1).callback()
  await new Promise(resolve => setTimeout(resolve, 0))
  assert.equal(bell.snapshot.unread, 3)
  assert.equal(bell.snapshot.announcement, 'Có 2 thông báo mới.')
  bell.setUnread(2)
  assert.equal(bell.snapshot.unread, 2, 'reading one lowers the badge at once')
  fail = new ApiError(403, 'forbidden')
  timers.at(-1).callback()
  await new Promise(resolve => setTimeout(resolve, 0))
  assert.equal(bell.snapshot.status, 'off')
  bell.dispose()
  assert.ok(changes.length >= 3)
})

// ---- mock

test('mock actionPath of each type', () => {
  const base = { id: 'n', userId: 'u', targetId: 't', machineId: 'm', alertId: 'a', workOrderId: null }
  assert.equal(actionPathOf({ ...base, type: 'ALERT', lowStock: true, targetType: 'ALERT' }), '/admin/tickets?new=restock&machineId=m&alertId=t')
  assert.equal(actionPathOf({ ...base, type: 'ALERT', targetType: 'ALERT' }), '/admin/alerts/t')
  assert.equal(actionPathOf({ ...base, type: 'CUSTOMER_REPORT', targetType: 'CUSTOMER_REPORT' }), '/admin/customer-reports/t')
  assert.equal(actionPathOf({ ...base, type: 'REFUND_CANDIDATE', targetType: 'PAYMENT' }), '/admin/refunds?paymentId=t')
  assert.equal(actionPathOf({ ...base, type: 'WORK_ORDER_DECLINED', targetType: 'WORK_ORDER' }), '/admin/tickets/t')
})

test('seed: admins get the open alerts and a refund; staff get their assigned work orders', async () => {
  const state = setup()
  const admin = await all(state, 'admin')
  assert.ok(admin.some(row => row.type === 'ALERT' && row.actionPath.startsWith('/admin/tickets?new=restock&machineId=')))
  assert.ok(admin.some(row => row.type === 'REFUND_CANDIDATE' && row.actionPath.startsWith('/admin/refunds?paymentId=')))
  assert.ok(admin.every(row => isAdminPath(row.actionPath)), 'every target is an admin page')
  assert.ok(!admin.some(row => row.type === 'WORK_ORDER_ASSIGNED'), 'the admin did not get the staff jobs')
  for (let index = 1; index < admin.length; index += 1) assert.ok(admin[index - 1].createdAt >= admin[index].createdAt, 'newest first')
  const staff = await all(state, 'staff')
  assert.ok(staff.some(row => row.type === 'WORK_ORDER_ASSIGNED' && row.targetType === 'WORK_ORDER'))
  assert.ok(!staff.some(row => row.type === 'ALERT' || row.type === 'REFUND_CANDIDATE'))
})

test('assign → staff notified; decline → admins notified; cancel → staff notified; never the actor', async () => {
  const state = setup()
  await signIn(state, 'admin')
  const before = (await notificationsApi.unreadCount()).unread
  const order = await workOrdersApi.create({ type: 'MAINTENANCE', machineId: MACHINE_2, title: 'Lau kính', assigneeId: STAFF })
  assert.equal((await notificationsApi.unreadCount()).unread, before, 'the admin does not notify themself')
  let staff = await all(state, 'staff')
  const assigned = staff.find(row => row.type === 'WORK_ORDER_ASSIGNED' && row.targetId === order.id)
  assert.ok(assigned, 'the assignee is told')
  assert.equal(notificationTarget(assigned), `/admin/tickets/${order.id}`)
  assert.equal(assigned.readAt, null)

  const declined = await workOrdersApi.decline(order.id, order.version, 'Đang ở máy khác')
  assert.ok(declined)
  const admin = await all(state, 'admin')
  const declineRow = admin.find(row => row.type === 'WORK_ORDER_DECLINED' && row.targetId === order.id)
  assert.ok(declineRow, 'the admins are told of the decline')
  assert.equal(declineRow.actionPath, `/admin/tickets/${order.id}`)
  staff = await all(state, 'staff')
  assert.ok(!staff.some(row => row.type === 'WORK_ORDER_DECLINED'), 'not the one who declined')

  await signIn(state, 'admin')
  const again = await workOrdersApi.create({ type: 'MAINTENANCE', machineId: MACHINE_2, title: 'Thay đèn', assigneeId: STAFF })
  await workOrdersApi.cancel(again.id, { reason: 'Trùng việc', version: again.version })
  staff = await all(state, 'staff')
  assert.ok(staff.some(row => row.type === 'WORK_ORDER_CANCELLED' && row.targetId === again.id))
})

test('customer report → every active admin, opening the report', () => {
  const store = createStore(NOW)
  const before = store.notifications.length
  const admins = store.users.filter(user => user.status === 'ACTIVE' && user.roles?.includes('ADMIN')).length
  notifyCustomerReport(store, { id: 'r-1', code: 'PA-1', machineId: MACHINE_2 }, NOW)
  const added = store.notifications.slice(before)
  assert.equal(added.length, admins)
  assert.ok(added.every(row => row.type === 'CUSTOMER_REPORT' && actionPathOf(row) === '/admin/customer-reports/r-1'))
})

test('read one (own only, idempotent), read all, unread filter and paging', async () => {
  const state = setup()
  const staff = await all(state, 'staff')
  await signIn(state, 'admin')
  const page = await notificationsApi.mine({ unreadOnly: true, page: 0, size: 2 })
  assert.equal(page.content.length, 2)
  assert.ok(page.content.every(row => row.readAt === null))
  const unread = (await notificationsApi.unreadCount()).unread
  assert.equal(page.totalElements, unread)
  assert.deepEqual(await notificationsApi.read(page.content[0].id), { marked: 1 })
  assert.deepEqual(await notificationsApi.read(page.content[0].id), { marked: 0 }, 'reading twice changes nothing')
  assert.equal((await notificationsApi.unreadCount()).unread, unread - 1)
  await assert.rejects(notificationsApi.read(staff[0].id), error => error instanceof ApiError && error.status === 404, 'someone else\'s notification')
  await assert.rejects(notificationsApi.read('not-a-uuid'), error => error instanceof ApiError && error.status === 400)
  assert.deepEqual(await notificationsApi.readAll(), { marked: unread - 1 })
  assert.equal((await notificationsApi.unreadCount()).unread, 0)
  assert.equal((await notificationsApi.mine({ unreadOnly: true })).totalElements, 0)
  await assert.rejects(notificationsApi.mine({ size: 101 }), error => error instanceof ApiError && error.status === 400)
})

test('Thông báo page: filters from the URL, query only of what is in effect, a route of ADMIN and STAFF', async () => {
  const { NOTIFICATIONS_PATH, readNotificationFilters, notificationListQuery } = await import('../src/admin/notifications.ts')
  const { matchRoute, canOpen } = await import('../src/admin/routes.ts')
  const filters = readNotificationFilters(new URLSearchParams('unread=true&type=ALERT&page=2'))
  assert.deepEqual(filters, { unread: true, type: 'ALERT', page: 2 })
  assert.deepEqual(notificationListQuery(filters, 20), { page: 2, size: 20, unreadOnly: true, type: 'ALERT' })
  assert.deepEqual(readNotificationFilters(new URLSearchParams('type=NOPE&machineId=x&page=-1&sort=title,asc')), { unread: false, type: '', page: 0 })
  assert.deepEqual(notificationListQuery(readNotificationFilters(new URLSearchParams('sort=severity,desc')), 20), { page: 0, size: 20 }, 'an old link with a sort still opens, by time')
  assert.deepEqual(notificationListQuery(readNotificationFilters(new URLSearchParams()), 20), { page: 0, size: 20 })
  const route = matchRoute(NOTIFICATIONS_PATH)
  assert.equal(route.page, 'notifications')
  assert.equal(canOpen(['ADMIN'], route), true)
  assert.equal(canOpen(['STAFF'], route), true)
})

test('STAFF: a notification never leads to a page they may not open, and says what the click does', async () => {
  const { STAFF_NOTIFICATION_TYPES, notificationAction, NOTIFICATION_TYPES } = await import('../src/admin/notifications.ts')
  const { canOpenPath } = await import('../src/admin/routes.ts')
  const staff = { manager: false, canOpen: path => canOpenPath(['STAFF'], path) }
  const admin = { manager: true, canOpen: path => canOpenPath(['ADMIN'], path) }
  const of = row => { const { target, hint } = notificationAction(row, staff); return [target, hint] }
  const mine = { targetType: 'WORK_ORDER', targetId: 'w', workOrderId: 'w', actionPath: '/admin/my-work/w' }
  assert.deepEqual(of({ ...mine, type: 'WORK_ORDER_ASSIGNED', workOrderStatus: 'ASSIGNED' }), ['/admin/my-work/w', 'Mở phiếu để nhận việc'])
  assert.deepEqual(of({ ...mine, type: 'WORK_ORDER_ASSIGNED', workOrderStatus: 'IN_PROGRESS' }), ['/admin/my-work/w', 'Mở phiếu'])
  assert.deepEqual(of({ ...mine, type: 'COLUMN_OPEN_TOO_LONG' }), ['/admin/my-work/w', 'Mở phiếu đang làm'])
  assert.deepEqual(of({ ...mine, type: 'WORK_ORDER_UNASSIGNED', actionPath: '/admin/my-work' }), ['/admin/my-work', 'Xem việc của tôi'])
  const alert = { type: 'ALERT', targetType: 'ALERT', targetId: 'a', alertId: 'a' }
  assert.deepEqual(of({ ...alert, workOrderId: 'w', workOrderStatus: 'OPEN', actionPath: '/admin/my-work/w' }), ['/admin/my-work/w', 'Mở phiếu'], 'no "để giao việc"')
  assert.deepEqual(of({ ...alert, actionPath: null }), [undefined, undefined], 'the alert page is for the Admin')
  assert.deepEqual(of({ type: 'WORK_ORDER_CANCELLED', targetType: 'CUSTOMER_REPORT', targetId: 'r', workOrderId: 'w', actionPath: null }), ['/admin/my-work/w', 'Mở phiếu'])
  assert.deepEqual(of({ type: 'COLUMN_OPEN_TOO_LONG', targetType: 'MACHINE', targetId: 'm', actionPath: '/admin/machines/m' })[0], '/admin/machines/m')
  assert.deepEqual(notificationAction({ ...alert, actionPath: null }, admin), { target: '/admin/alerts/a', hint: 'Mở cảnh báo để giao việc' }, 'unchanged for the Admin')
  assert.ok(STAFF_NOTIFICATION_TYPES.every(type => NOTIFICATION_TYPES.includes(type)))
})

test('mock (draft, BE spec 9f): GET /notifications/me narrows by type and machine and names the machine', async () => {
  const state = setup()
  const every = await all(state, 'admin')
  const alerts = (await notificationsApi.mine({ size: 100, type: 'ALERT' })).content
  assert.ok(alerts.length > 0 && alerts.every(row => row.type === 'ALERT'))
  assert.equal(alerts.length, every.filter(row => row.type === 'ALERT').length)
  const ofMachine = (await notificationsApi.mine({ size: 100, machineId: MACHINE_2 })).content
  assert.ok(ofMachine.length > 0 && ofMachine.every(row => row.machineId === MACHINE_2 && row.machineCode))
  await assert.rejects(notificationsApi.mine({ type: 'NOPE' }), error => error instanceof ApiError && error.status === 400)
  await assert.rejects(notificationsApi.mine({ machineId: 'x' }), error => error instanceof ApiError && error.status === 400)
  // Always by time, newest first.
  const times = every.map(row => row.createdAt)
  assert.deepEqual(times, [...times].sort().reverse())
})

test('finished work: its notices are marked read, results and open problems stay', async () => {
  const row = (id, type, workOrderStatus, alertId) => ({ id, type, workOrderStatus, alertId })
  const content = [
    row('assigned', 'WORK_ORDER_ASSIGNED', 'DONE'), row('overdue', 'WORK_ORDER_OVERDUE', 'CANCELLED'), row('running', 'WORK_ORDER_ASSIGNED', 'IN_PROGRESS'),
    row('result', 'WORK_ORDER_DONE', 'DONE'), row('cancelled', 'WORK_ORDER_CANCELLED', 'CANCELLED'), row('refund', 'REFUND_CANDIDATE', 'DONE'),
    row('fixed', 'ALERT', 'DONE', 'a1'), row('still', 'ALERT', 'DONE', 'a2'), row('unknown', 'ALERT', 'DONE', 'a3'), row('dropped', 'ALERT', 'CANCELLED', 'a1'),
  ]
  const read = [], asked = []
  const api = {
    mine: async query => { assert.deepEqual(query, { unreadOnly: true, page: 0, size: 100 }); return { content } },
    read: async id => { read.push(id); return { marked: 1 } },
    alert: async id => { asked.push(id); if (id === 'a3') throw new ApiError(403, 'forbidden'); return { status: id === 'a1' ? 'RESOLVED' : 'OPEN' } },
  }
  assert.equal(await settleNotifications(api), 3)
  assert.deepEqual(read, ['assigned', 'overdue', 'fixed'])
  assert.deepEqual(asked, ['a1', 'a2', 'a3'], 'only alerts whose work order is done are looked up')
  assert.equal(workIsOver({ type: 'WORK_ORDER_ASSIGNED' }), false)
  assert.equal(await settleNotifications({ ...api, mine: async () => { throw new ApiError(500, 'x') } }), 0, 'a failure never breaks the bell')
})

test('mock: the assignment notice goes away once the work order is cancelled; the cancellation stays', async () => {
  const state = setup()
  await signIn(state, 'admin')
  const order = await workOrdersApi.create({ type: 'MAINTENANCE', machineId: MACHINE_2, title: 'Lau kính', assigneeId: STAFF })
  await workOrdersApi.cancel(order.id, { reason: 'Trùng việc', version: order.version })
  await signIn(state, 'staff')
  await settleNotifications({ mine: notificationsApi.mine, read: notificationsApi.read, alert: async () => ({ status: 'OPEN' }) })
  const rows = (await notificationsApi.mine({ size: 100 })).content.filter(row => row.targetId === order.id)
  assert.equal(rows.find(row => row.type === 'WORK_ORDER_ASSIGNED').read, true)
  assert.equal(rows.find(row => row.type === 'WORK_ORDER_CANCELLED').read, false)
})
