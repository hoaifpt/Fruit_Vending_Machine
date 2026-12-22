// Backend #80 (media) and #82 (work order evidence and review), foundation layer: the API functions of resources.ts,
// PENDING_REVIEW and its labels, WORK_ORDER_REVIEW, the dashboard count, the safe image URL, and the mock that plays
// docs/work-order-evidence.md and docs/media-storage.md (photos, checklist, evidence rules, review, approve / reject, plan
// template, catalog images). UI rules of the evidence screens live in work-order-evidence-ui.test.mjs.
import test from 'node:test'
import assert from 'node:assert/strict'
import { needsMonorepo, readMonorepoFile } from './monorepo.mjs'
import { addEvidence, pngBlob } from './helpers.mjs'
import { ApiError, configureClient } from '../src/api/client.ts'
import { UPLOAD_TIMEOUT_MS, authApi, dashboardApi, machinesApi, maintenancePlansApi, productsApi, workOrderEvidenceApi, workOrdersApi } from '../src/api/resources.ts'
import { createKioskApi } from '../src/kiosk/api.ts'
import { createMockFetcher, groupOf, parseSelection } from '../src/api/mock/fetcher.ts'
import { MOCK_ACCOUNTS, MOCK_PASSWORDS } from '../src/api/mock/seed.ts'
import { EVIDENCE_RULES } from '../src/api/mock/work-order-evidence.ts'
import { STATUS_CATALOG, statusMeta } from '../src/lib/status.ts'
import { safeMediaUrl } from '../src/lib/media-url.ts'
import { PERMISSIONS, ROLE_PERMISSIONS, can } from '../src/admin/permissions.ts'
import { PERMISSION_GROUPS, permissionLabel } from '../src/admin/roles.ts'
import { PENDING_REVIEW_TICKETS_PATH, workOrderRows } from '../src/admin/overview.ts'
import {
  EVIDENCE_REQUIREMENT_LABELS, TICKET_STATUSES, UNFINISHED_TICKET_STATUSES, evidenceMissingLines, isStale, ticketActionError, ticketSteps,
} from '../src/admin/tickets.ts'

const yaml = readMonorepoFile('api-contract/api.yaml')?.replace(/\r\n/g, '\n')
const NEEDS_CONTRACT = needsMonorepo('api-contract/api.yaml')
const id = (prefix, n) => `${prefix}-0000-0000-0000-${String(n).padStart(12, '0')}`
const ADMIN = id('11000000', 1)
const STAFF = id('11000000', 2)
const MACHINE_1 = id('20000000', 1)
const PRODUCT_1 = id('40000000', 1)
const PLAN_1 = id('62000000', 1)
const W = n => id('61000000', n)

function setup() {
  const state = { token: null, clock: Date.parse('2026-12-04T03:00:00Z') }
  const fetcher = createMockFetcher(parseSelection('all'), { now: () => state.clock, getSearch: () => '', realFetch: async () => { throw new Error('no network') } })
  const calls = []
  configureClient({ baseUrl: '', fetcher: (url, init) => { calls.push({ url: String(url), init }); return fetcher(url, init) }, getToken: () => state.token, onUnauthorized: () => {} })
  return { state, calls }
}
async function signIn(state, account) {
  state.token = (await authApi.login({ email: MOCK_ACCOUNTS[account], password: MOCK_PASSWORDS[account] })).accessToken
}
async function rejects(promise, status, check) {
  await assert.rejects(promise, error => error instanceof ApiError && error.status === status && (!check || check(error)))
}
const codeOf = error => /^([A-Z_]+):/.exec(error.message)?.[1]

// ---- contract, vocabulary, permissions

test('contract (#80/#82): every endpoint of resources.ts exists in api.yaml; PENDING_REVIEW and the new event types are there', NEEDS_CONTRACT, () => {
  for (const path of ['/work-orders/{id}/attachments', '/work-orders/{id}/attachments/{attachmentId}', '/work-orders/{id}/checklist', '/work-orders/{id}/checklist/{itemId}/check',
    '/work-orders/{id}/review', '/work-orders/{id}/approve', '/work-orders/{id}/reject', '/maintenance-plans/{id}/checklist', '/products/{id}/image', '/machines/{id}/image']) {
    assert.ok(yaml.includes(`"/api/v1${path}":`), path)
  }
  for (const type of ['ATTACHMENT_ADDED', 'ATTACHMENT_REMOVED', 'CHECKLIST_CHECKED', 'CHECKLIST_UNCHECKED', 'SUBMITTED', 'APPROVED', 'REJECTED', 'REVIEW_REMINDER']) assert.ok(yaml.includes(`"${type}"`), type)
  assert.ok(yaml.includes('"pendingReview"'))
})

test('PENDING_REVIEW is "Chờ duyệt", unfinished (default "Chưa xong" filter), between IN_PROGRESS and DONE', () => {
  assert.deepEqual([...TICKET_STATUSES], ['OPEN', 'ASSIGNED', 'IN_PROGRESS', 'PENDING_REVIEW', 'DONE', 'CANCELLED'])
  assert.equal(statusMeta('ticket', 'PENDING_REVIEW').label, 'Chờ duyệt')
  assert.equal(STATUS_CATALOG.ticket.PENDING_REVIEW.tone, 'warning')
  assert.ok(UNFINISHED_TICKET_STATUSES.includes('PENDING_REVIEW'))
})

test('history: every #82 event type has a Vietnamese label', () => {
  const types = ['ATTACHMENT_ADDED', 'ATTACHMENT_REMOVED', 'CHECKLIST_CHECKED', 'CHECKLIST_UNCHECKED', 'SUBMITTED', 'APPROVED', 'REJECTED', 'REVIEW_REMINDER']
  const steps = ticketSteps(types.map((type, index) => ({ id: String(index), type, createdAt: '2026-12-04T03:00:00Z' })))
  assert.deepEqual(steps.map(step => step.label), ['Thêm ảnh bằng chứng', 'Gỡ ảnh bằng chứng', 'Đánh dấu mục kiểm tra', 'Bỏ đánh dấu mục kiểm tra', 'Nộp chờ duyệt', 'Duyệt phiếu', 'Trả lại phiếu', 'Nhắc duyệt phiếu'])
})

test('WORK_ORDER_REVIEW (V28): ADMIN only, in the work order group with a label', () => {
  assert.ok(PERMISSIONS.includes('WORK_ORDER_REVIEW'))
  assert.equal(can(['ADMIN'], 'WORK_ORDER_REVIEW'), true)
  assert.equal(can(['STAFF'], 'WORK_ORDER_REVIEW'), false)
  assert.ok(!ROLE_PERMISSIONS.STAFF.includes('WORK_ORDER_REVIEW'))
  assert.ok(PERMISSION_GROUPS.find(group => group.key === 'operations').codes.includes('WORK_ORDER_REVIEW'))
  assert.equal(permissionLabel('WORK_ORDER_REVIEW'), 'Duyệt hoặc trả lại phiếu công việc đã gửi')
})

test('EVIDENCE_INCOMPLETE: the dialog lists what is missing in Vietnamese and stays open', () => {
  const error = new ApiError(409, 'EVIDENCE_INCOMPLETE: at least 1 AFTER photo(s); has 0', { AFTER_PHOTO_REQUIRED: 'x', AT_MACHINE_PHOTO_REQUIRED: 'y', SOMETHING_NEW: 'z text' })
  const shown = ticketActionError(error, 'complete', 'detail')
  assert.match(shown.message, /^Chưa gửi duyệt được vì còn thiếu bằng chứng: Chụp ảnh máy tại chỗ .* Chụp ảnh “Sau khi làm”\. z text$/)
  assert.deepEqual(shown.fieldErrors, error.fieldErrors, 'fieldErrors kept for the evidence panel')
  assert.equal(isStale(error, 'complete'), false)
  assert.deepEqual(evidenceMissingLines({ CHECKLIST_PHOTO_REQUIRED: 'a', BEFORE_PHOTO_REQUIRED: 'b' }), [EVIDENCE_REQUIREMENT_LABELS.BEFORE_PHOTO_REQUIRED, EVIDENCE_REQUIREMENT_LABELS.CHECKLIST_PHOTO_REQUIRED])
  assert.deepEqual(evidenceMissingLines(undefined), [])
  assert.match(ticketActionError(new ApiError(409, 'EVIDENCE_LIMIT_REACHED: x'), 'complete').message, /15 ảnh/)
})

test('overview: "Chờ duyệt" row opens the pending-review list', () => {
  const row = workOrderRows({ pendingReview: 2 }).find(candidate => candidate.key === 'pendingReview')
  assert.deepEqual([row.label, row.value, row.tone, row.to], ['Chờ duyệt', 2, 'warning', PENDING_REVIEW_TICKETS_PATH])
  assert.equal(PENDING_REVIEW_TICKETS_PATH, '/admin/tickets?status=PENDING_REVIEW')
})

test('safeMediaUrl: https, http on localhost and data:image of the mock; nothing else', () => {
  assert.equal(safeMediaUrl('https://stfreshvend.blob.core.windows.net/catalog/p.jpg'), 'https://stfreshvend.blob.core.windows.net/catalog/p.jpg')
  assert.equal(safeMediaUrl('http://localhost:8080/x.png'), 'http://localhost:8080/x.png')
  assert.equal(safeMediaUrl('data:image/png;base64,iVBORw0KGgo='), 'data:image/png;base64,iVBORw0KGgo=')
  for (const bad of ['javascript:alert(1)', 'data:text/html;base64,PHNjcmlwdD4=', 'data:image/png,<svg onload=1>', '/p.jpg', 'http://evil.example/p.jpg', '', null, undefined]) assert.equal(safeMediaUrl(bad), null, String(bad))
})

// ---- resources.ts: requests

test('resources: uploads are multipart with one part `file`; phase, checklistItemId, caption go in the query; DELETE for removals', async () => {
  const { state, calls } = setup()
  await signIn(state, 'admin')
  calls.length = 0
  await productsApi.uploadImage(PRODUCT_1, pngBlob())
  await productsApi.removeImage(PRODUCT_1)
  await machinesApi.uploadImage(MACHINE_1, pngBlob())
  await machinesApi.removeImage(MACHINE_1)
  assert.deepEqual(calls.map(call => [call.init.method, new URL(call.url, 'http://x').pathname]), [
    ['PUT', `/api/v1/products/${PRODUCT_1}/image`], ['DELETE', `/api/v1/products/${PRODUCT_1}/image`],
    ['PUT', `/api/v1/machines/${MACHINE_1}/image`], ['DELETE', `/api/v1/machines/${MACHINE_1}/image`],
  ])
  assert.ok(calls[0].init.body instanceof FormData)
  assert.deepEqual([...calls[0].init.body.keys()], ['file'])
  assert.equal(calls[0].init.headers['Content-Type'], undefined, 'the browser sets the multipart boundary')
  assert.ok(calls[0].init.headers.Authorization?.startsWith('Bearer '))

  await signIn(state, 'staff')
  calls.length = 0
  await rejects(workOrderEvidenceApi.uploadAttachment(W(8), { file: pngBlob(), phase: 'CHECKLIST', checklistItemId: id('65000000', 2), caption: '  Dàn lạnh  ' }), 409)
  const url = new URL(calls[0].url, 'http://x')
  assert.equal(url.pathname, `/api/v1/work-orders/${W(8)}/attachments`)
  assert.deepEqual(Object.fromEntries(url.searchParams), { phase: 'CHECKLIST', checklistItemId: id('65000000', 2), caption: 'Dàn lạnh' })
  assert.deepEqual([...calls[0].init.body.keys()], ['file'])
})

test('uploads wait up to 120 s (10 MB on a slow network), not the client default of 20 s', async () => {
  assert.equal(UPLOAD_TIMEOUT_MS, 120_000)
  const seen = []
  const realTimeout = AbortSignal.timeout
  AbortSignal.timeout = ms => { seen.push(ms); return realTimeout.call(AbortSignal, ms) }
  try {
    configureClient({ baseUrl: '', getToken: () => 't', onUnauthorized: () => {}, fetcher: async () => new Response(JSON.stringify({ data: {} }), { status: 200, headers: { 'Content-Type': 'application/json' } }) })
    await productsApi.uploadImage(PRODUCT_1, pngBlob())
    await machinesApi.uploadImage(MACHINE_1, pngBlob())
    await workOrderEvidenceApi.uploadAttachment(W(9), { file: pngBlob(), phase: 'AFTER' })
    await workOrdersApi.get(W(9))
  } finally { AbortSignal.timeout = realTimeout }
  assert.deepEqual(seen, [120_000, 120_000, 120_000, 20_000])
})

// ---- mock: seed

test('mock seed: one work order PENDING_REVIEW with photos, one rejected back to IN_PROGRESS; dashboard counts it', async () => {
  const { state } = setup()
  await signIn(state, 'admin')
  const pending = await workOrdersApi.list({ status: ['PENDING_REVIEW'], page: 0, size: 20 })
  assert.deepEqual(pending.content.map(row => row.id), [W(8)])
  const review = await workOrderEvidenceApi.review(W(8))
  assert.equal(review.workOrder.status, 'PENDING_REVIEW')
  assert.deepEqual([review.attachments.atMachine.length, review.attachments.before.length, review.attachments.after.length, review.attachments.checklist.length], [1, 1, 1, 1])
  assert.deepEqual(review.missingEvidence, {})
  assert.deepEqual(review.attachments.after[0].flags, ['CAPTURE_TIME_MISSING'])
  assert.equal(review.checklist.length, 3)
  assert.ok(review.checklist.every(row => row.item.checked))
  assert.equal(review.checklist[1].photos.length, 1)
  assert.ok(safeMediaUrl(review.attachments.atMachine[0].url), 'the seed photos are renderable')
  assert.equal(review.machineActivity.to, review.workOrder.submittedAt)

  const rejected = await workOrderEvidenceApi.review(W(9))
  assert.deepEqual([rejected.workOrder.status, rejected.workOrder.rejectionCount, rejected.workOrder.reviewNote], ['IN_PROGRESS', 1, 'Ảnh tại máy không thấy mã máy, chụp lại'])
  assert.deepEqual(Object.keys(rejected.missingEvidence), ['AT_MACHINE_PHOTO_REQUIRED'], 'the old at-machine photo does not count after the rejection')
  assert.deepEqual(rejected.previousRejections.map(row => [row.reviewer.id, row.reason]), [[ADMIN, 'Ảnh tại máy không thấy mã máy, chụp lại']])
  assert.deepEqual(rejected.attachments.before[0].flags, ['DUPLICATE_PHOTO'])
  assert.equal(rejected.attachments.before[0].duplicateOf.workOrderId, W(8))

  const dashboard = await dashboardApi.overview()
  assert.equal(dashboard.workOrders.pendingReview, 1)
  assert.equal((await maintenancePlansApi.get(PLAN_1)).checklist.length, 3)
})

// ---- mock: photos

test('mock photos: only IN_PROGRESS, by the assignee (or Admin), JPEG/PNG only, caption ≤ 300, at most 15; only the uploader removes', async () => {
  const { state } = setup()
  await signIn(state, 'staff')
  await rejects(workOrderEvidenceApi.uploadAttachment(W(2), { file: pngBlob(), phase: 'AFTER' }), 409, error => codeOf(error) === 'WORK_ORDER_NOT_IN_PROGRESS')
  await rejects(workOrderEvidenceApi.uploadAttachment(W(6), { file: pngBlob(), phase: 'AFTER' }), 404, undefined)
  await rejects(workOrderEvidenceApi.uploadAttachment(W(9), { file: pngBlob(), phase: 'SELFIE' }), 400, error => !!error.fieldErrors.phase)
  await rejects(workOrderEvidenceApi.uploadAttachment(W(9), { file: pngBlob(), phase: 'CHECKLIST' }), 400, error => !!error.fieldErrors.checklistItemId)
  await rejects(workOrderEvidenceApi.uploadAttachment(W(9), { file: pngBlob(), phase: 'AFTER', caption: 'x'.repeat(301) }), 400, error => !!error.fieldErrors.caption)
  await rejects(workOrderEvidenceApi.uploadAttachment(W(9), { file: new Blob(['GIF89a not an image']), phase: 'AFTER' }), 400, error => !!error.fieldErrors.file)

  const photo = await workOrderEvidenceApi.uploadAttachment(W(9), { file: pngBlob(40, 30), phase: 'AT_MACHINE', caption: 'Nhãn mã máy' })
  assert.deepEqual([photo.phase, photo.caption, photo.uploadedBy.id, photo.width, photo.height, photo.flags], ['AT_MACHINE', 'Nhãn mã máy', STAFF, 40, 30, []])
  assert.ok(safeMediaUrl(photo.url) && safeMediaUrl(photo.thumbnailUrl))
  assert.equal((await workOrderEvidenceApi.listAttachments(W(9))).length, 4)
  assert.deepEqual(Object.keys((await workOrdersApi.get(W(9))).checklist), [])

  // Only the uploader removes, while IN_PROGRESS; removing again changes nothing (204).
  await signIn(state, 'admin')
  await rejects(workOrderEvidenceApi.removeAttachment(W(9), photo.id), 403)
  await signIn(state, 'staff')
  assert.equal(await workOrderEvidenceApi.removeAttachment(W(9), photo.id), undefined)
  assert.equal(await workOrderEvidenceApi.removeAttachment(W(9), photo.id), undefined)
  assert.equal((await workOrderEvidenceApi.listAttachments(W(9))).length, 3)
  const types = (await workOrdersApi.events(W(9))).map(event => event.type)
  assert.deepEqual(types.slice(-2), ['ATTACHMENT_ADDED', 'ATTACHMENT_REMOVED'])

  // Limit: 15 photos not removed per work order.
  for (let index = 3; index < EVIDENCE_RULES.maxPhotos; index++) await workOrderEvidenceApi.uploadAttachment(W(9), { file: pngBlob(4, 3, index), phase: 'AFTER' })
  await rejects(workOrderEvidenceApi.uploadAttachment(W(9), { file: pngBlob(), phase: 'AFTER' }), 409, error => codeOf(error) === 'EVIDENCE_LIMIT_REACHED')
})

// ---- mock: checklist

test('mock checklist: Admin replaces it while OPEN/ASSIGNED with the version; the assignee ticks it while IN_PROGRESS', async () => {
  const { state } = setup()
  await signIn(state, 'admin')
  const order = await workOrdersApi.create({ type: 'MAINTENANCE', machineId: MACHINE_1, title: 'Kiểm tra cửa', assigneeId: STAFF })
  await rejects(workOrderEvidenceApi.replaceChecklist(order.id, { version: order.version, items: [{ label: ' ' }] }), 400, error => !!error.fieldErrors['items[0].label'])
  await rejects(workOrderEvidenceApi.replaceChecklist(order.id, { version: order.version, items: Array.from({ length: 31 }, (_, index) => ({ label: `M${index}` })) }), 400, error => !!error.fieldErrors.items)
  const withList = await workOrderEvidenceApi.replaceChecklist(order.id, { version: order.version, items: [{ label: 'Lau gioăng' }, { label: 'Chụp bản lề', required: false, photoRequired: true }] })
  assert.deepEqual(withList.checklist.map(item => [item.position, item.label, item.required, item.photoRequired, item.checked, item.photoCount]), [[1, 'Lau gioăng', true, false, false, 0], [2, 'Chụp bản lề', false, true, false, 0]])
  assert.equal(withList.version, order.version + 1)
  await rejects(workOrderEvidenceApi.replaceChecklist(order.id, { version: order.version, items: [] }), 409, error => codeOf(error) === 'STALE_VERSION')

  await signIn(state, 'staff')
  await rejects(workOrderEvidenceApi.replaceChecklist(order.id, { version: withList.version, items: [] }), 403)
  const [first, second] = withList.checklist
  await rejects(workOrderEvidenceApi.checkItem(order.id, first.id, { checked: true }), 409, error => codeOf(error) === 'WORK_ORDER_NOT_IN_PROGRESS')
  const started = await workOrdersApi.start(order.id)
  await rejects(workOrderEvidenceApi.checkItem(order.id, first.id, {}), 400, error => !!error.fieldErrors.checked)
  const ticked = await workOrderEvidenceApi.checkItem(order.id, first.id, { checked: true, note: 'Đã lau' })
  assert.deepEqual([ticked.checklist[0].checked, ticked.checklist[0].checkedBy.id, ticked.checklist[0].note], [true, STAFF, 'Đã lau'])
  assert.equal(ticked.version, started.version, 'ticking does not change the version')
  const unticked = await workOrderEvidenceApi.checkItem(order.id, first.id, { checked: false })
  assert.deepEqual([unticked.checklist[0].checked, unticked.checklist[0].checkedAt], [false, null])

  await workOrderEvidenceApi.uploadAttachment(order.id, { file: pngBlob(), phase: 'AT_MACHINE' })
  await workOrderEvidenceApi.uploadAttachment(order.id, { file: pngBlob(), phase: 'BEFORE' })
  await workOrderEvidenceApi.uploadAttachment(order.id, { file: pngBlob(), phase: 'AFTER' })
  await rejects(workOrdersApi.complete(order.id, { resultNote: 'Xong' }), 409, error => codeOf(error) === 'EVIDENCE_INCOMPLETE'
    && Object.keys(error.fieldErrors).sort().join() === 'CHECKLIST_INCOMPLETE,CHECKLIST_PHOTO_REQUIRED' && /Lau gioăng/.test(error.message))
  await workOrderEvidenceApi.checkItem(order.id, first.id, { checked: true })
  await workOrderEvidenceApi.uploadAttachment(order.id, { file: pngBlob(), phase: 'CHECKLIST', checklistItemId: second.id })
  assert.equal((await workOrdersApi.get(order.id)).checklist[1].photoCount, 1)
  assert.equal((await workOrdersApi.complete(order.id, { resultNote: 'Xong' })).status, 'PENDING_REVIEW')
  await rejects(workOrderEvidenceApi.checkItem(order.id, first.id, { checked: false }), 409, error => codeOf(error) === 'WORK_ORDER_NOT_IN_PROGRESS')
})

test('mock rules: BEFORE photos by type (RESTOCK 0, MAINTENANCE 1, INCIDENT 0), AFTER 1, AT_MACHINE only by the assignee', async () => {
  const { state } = setup()
  await signIn(state, 'admin')
  const incident = await workOrdersApi.create({ type: 'INCIDENT', machineId: MACHINE_1, title: 'Khách báo kẹt hộp', assigneeId: STAFF })
  await signIn(state, 'staff')
  await workOrdersApi.start(incident.id)
  await rejects(workOrdersApi.complete(incident.id, { resultNote: 'x' }), 409, error => Object.keys(error.fieldErrors).sort().join() === 'AFTER_PHOTO_REQUIRED,AT_MACHINE_PHOTO_REQUIRED')
  // The Admin acting for the staff member: their at-machine photo does not count.
  await signIn(state, 'admin')
  await workOrderEvidenceApi.uploadAttachment(incident.id, { file: pngBlob(), phase: 'AT_MACHINE' })
  await workOrderEvidenceApi.uploadAttachment(incident.id, { file: pngBlob(), phase: 'AFTER' })
  await rejects(workOrdersApi.complete(incident.id, { resultNote: 'x' }), 409, error => Object.keys(error.fieldErrors).join() === 'AT_MACHINE_PHOTO_REQUIRED')
  await signIn(state, 'staff')
  await workOrderEvidenceApi.uploadAttachment(incident.id, { file: pngBlob(), phase: 'AT_MACHINE' })
  // Admin submitting for the staff member still goes to PENDING_REVIEW.
  await signIn(state, 'admin')
  assert.equal((await workOrdersApi.complete(incident.id, { resultNote: 'Đã gỡ hộp kẹt' })).status, 'PENDING_REVIEW')
})

// ---- mock: review

test('mock review: STAFF 403; approve → DONE (stale version 409); reject → IN_PROGRESS, needs a new at-machine photo', async () => {
  const { state } = setup()
  await signIn(state, 'staff')
  await rejects(workOrderEvidenceApi.review(W(8)), 403)
  await rejects(workOrderEvidenceApi.approve(W(8), { version: 3 }), 403)
  await rejects(workOrderEvidenceApi.reject(W(8), { version: 3, reason: 'x' }), 403)

  await signIn(state, 'admin')
  const before = await workOrdersApi.get(W(8))
  await rejects(workOrderEvidenceApi.reject(W(8), { version: before.version, reason: ' ' }), 400, error => !!error.fieldErrors.reason)
  await rejects(workOrderEvidenceApi.approve(W(8), { version: before.version - 1 }), 409, error => codeOf(error) === 'STALE_VERSION')
  await rejects(workOrderEvidenceApi.approve(W(9), { version: 4 }), 409, error => codeOf(error) === 'INVALID_WORK_ORDER_TRANSITION')
  const back = await workOrderEvidenceApi.reject(W(8), { version: before.version, reason: 'Ảnh sau khi làm bị mờ' })
  assert.deepEqual([back.status, back.rejectionCount, back.reviewNote, back.reviewedBy.id], ['IN_PROGRESS', 1, 'Ảnh sau khi làm bị mờ', ADMIN])
  assert.deepEqual(Object.keys((await workOrderEvidenceApi.review(W(8))).missingEvidence), ['AT_MACHINE_PHOTO_REQUIRED'])
  assert.equal((await dashboardApi.overview()).workOrders.pendingReview, 0)

  await signIn(state, 'staff')
  await rejects(workOrdersApi.complete(W(8), { resultNote: 'Chụp lại' }), 409, error => Object.keys(error.fieldErrors).join() === 'AT_MACHINE_PHOTO_REQUIRED')
  await workOrderEvidenceApi.uploadAttachment(W(8), { file: pngBlob(), phase: 'AT_MACHINE' })
  const again = await workOrdersApi.complete(W(8), { resultNote: 'Đã chụp lại ảnh' })
  assert.equal(again.status, 'PENDING_REVIEW')

  await signIn(state, 'admin')
  const review = await workOrderEvidenceApi.review(W(8))
  assert.deepEqual(review.previousRejections.map(row => row.reason), ['Ảnh sau khi làm bị mờ'])
  const done = await workOrderEvidenceApi.approve(W(8), { version: again.version, note: 'Ảnh rõ, đúng máy' })
  assert.deepEqual([done.status, done.reviewNote, done.completedBy.id, !!done.completedAt], ['DONE', 'Ảnh rõ, đúng máy', STAFF, true])
  assert.deepEqual((await workOrdersApi.events(W(8))).slice(-1).map(event => event.type), ['APPROVED'])
})

test('mock plan template: Admin replaces it (STAFF 403); a generated work order gets a copy', async () => {
  const { state } = setup()
  await signIn(state, 'staff')
  await rejects(maintenancePlansApi.replaceChecklist(PLAN_1, { items: [] }), 403)
  await signIn(state, 'admin')
  const created = await maintenancePlansApi.create({ machineId: MACHINE_1, title: 'Kiểm tra quạt', intervalDays: 14, leadDays: 0, firstDueDate: '2026-12-20' })
  const plan = await maintenancePlansApi.replaceChecklist(created.id, { items: [{ label: 'Nghe tiếng quạt' }, { label: 'Chụp quạt', photoRequired: true }] })
  assert.deepEqual(plan.checklist.map(item => [item.position, item.label, item.required, item.photoRequired]), [[1, 'Nghe tiếng quạt', true, false], [2, 'Chụp quạt', true, true]])
  const generated = await maintenancePlansApi.generateNow(created.id)
  assert.deepEqual(generated.checklist.map(item => [item.label, item.checked]), [['Nghe tiếng quạt', false], ['Chụp quạt', false]])
  await maintenancePlansApi.replaceChecklist(created.id, { items: [] })
  assert.equal((await workOrdersApi.get(generated.id)).checklist.length, 2, 'work orders already generated keep theirs')
})

test('mock: a rejected work order goes through again: new photos by the assignee, submitted (never overdue), approved by the Admin', async () => {
  const { state } = setup()
  await signIn(state, 'staff')
  await addEvidence(W(9))
  const submitted = await workOrdersApi.complete(W(9), { resultNote: 'Đã thay gioăng, chụp lại ảnh tại máy' })
  assert.equal(submitted.status, 'PENDING_REVIEW')
  assert.equal(submitted.overdue, false)
  await signIn(state, 'admin')
  assert.equal((await workOrderEvidenceApi.approve(W(9), { version: submitted.version })).status, 'DONE')
})

// ---- mock: catalog images (#80)

test('mock images: ADMIN uploads JPEG/PNG ≤ 10 MB (STAFF 403); DELETE is idempotent and brings back the typed imageUrl; kiosk sees thumbnailUrl', async () => {
  const { state } = setup()
  await signIn(state, 'staff')
  await rejects(productsApi.uploadImage(PRODUCT_1, pngBlob()), 403)
  await rejects(machinesApi.uploadImage(MACHINE_1, pngBlob()), 403)
  await signIn(state, 'admin')
  await rejects(productsApi.uploadImage(PRODUCT_1, new Blob(['plain text'])), 400, error => !!error.fieldErrors.file)
  const big = new Uint8Array(10 * 1024 * 1024 + 1)
  big.set(new Uint8Array(await pngBlob().arrayBuffer()))
  await rejects(productsApi.uploadImage(PRODUCT_1, new Blob([big])), 400, error => /10 MB/.test(error.fieldErrors.file))

  const typed = await productsApi.update(PRODUCT_1, { name: 'Dưa hấu', price: 25000, imageUrl: 'https://img.example/typed.jpg' })
  assert.equal(typed.imageUrl, 'https://img.example/typed.jpg')
  const uploaded = await productsApi.uploadImage(PRODUCT_1, pngBlob())
  assert.ok(uploaded.imageUrl.startsWith('data:image/png;base64,') && uploaded.thumbnailUrl.startsWith('data:image/png;base64,'))
  const edited = await productsApi.update(PRODUCT_1, { name: 'Dưa hấu', price: 25000, imageUrl: 'https://img.example/other.jpg' })
  assert.equal(edited.imageUrl, uploaded.imageUrl, 'the uploaded image wins over the typed text')
  const kiosk = (await createKioskApi('any-kiosk-key').catalog()).data.products.find(product => product.productId === PRODUCT_1)
  if (kiosk) assert.equal(kiosk.thumbnailUrl, uploaded.thumbnailUrl)
  const removed = await productsApi.removeImage(PRODUCT_1)
  assert.deepEqual([removed.imageUrl, removed.thumbnailUrl], ['https://img.example/other.jpg', null])
  assert.deepEqual(await productsApi.removeImage(PRODUCT_1), removed)

  const machine = await machinesApi.uploadImage(MACHINE_1, pngBlob())
  assert.ok(machine.imageUrl && machine.thumbnailUrl)
  assert.equal((await machinesApi.get(MACHINE_1)).imageUrl, machine.imageUrl)
  assert.equal((await createKioskApi('any-kiosk-key').me()).data.thumbnailUrl, machine.thumbnailUrl)
  const cleared = await machinesApi.removeImage(MACHINE_1)
  assert.deepEqual([cleared.imageUrl, cleared.thumbnailUrl], [null, null])
  assert.deepEqual([groupOf(`/products/${PRODUCT_1}/image`), groupOf(`/machines/${MACHINE_1}/image`), groupOf(`/work-orders/${W(8)}/review`), groupOf(`/maintenance-plans/${PLAN_1}/checklist`)],
    ['products', 'machines', 'tickets', 'maintenance-schedules'])
})
