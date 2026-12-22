// Đợt 3 (ĐX-6, ĐX-7): the order's own report link (Form 1), the machine form (Form 2), and KM-05 on the mock:
// customer report → admin confirms the refund or rejects with a reason → "Kiểm tra lô" → bowls taken out.
import test from 'node:test'
import assert from 'node:assert/strict'
import { ApiError, configureClient } from '../src/api/client.ts'
import { authApi, batchesApi, customerReportsApi, notificationsApi, ordersApi, publicReportsApi, refundsApi } from '../src/api/resources.ts'
import { createMockFetcher, parseSelection } from '../src/api/mock/fetcher.ts'
import { seedReportToken } from '../src/api/mock/customer-reports.ts'
import { MOCK_ACCOUNTS, MOCK_PASSWORDS } from '../src/api/mock/seed.ts'
import { createKioskApi } from '../src/kiosk/api.ts'
import { resolvePage } from '../src/routing.ts'
import {
  EXPIRED_MESSAGE, MACHINE_REPORT_TYPES, ORDER_REPORT_TYPES, buildOrderReportForm, describeIncidentError, emptyDraft, formLoadProblem, offeredOrderTypes,
  orderReportBody, orderThankYou, orderTokenFromPath, photoLabel, tokenFromPath, validateOrderIncident,
} from '../src/features/incident/incident.ts'
import { REJECT_OPTIONS, RESOLVE_OPTIONS, bankAccountText, confirmRefundBody, reportActions, sameBatchText, validateConfirmRefund, validateDecision } from '../src/admin/customer-reports.ts'
import { REFUND_REASONS, refundAccountLines } from '../src/admin/refunds.ts'

const ORDER_1 = '90000000-0000-0000-0000-000000000001' // COMPLETED, machine 01, bowl of SEED-MIXED-01, 2026-11-30 00:00Z
const ORDER_13 = '90000000-0000-0000-0000-000000000013' // COMPLETED, machine 01, bowl of SEED-MIXED-01, 2026-11-28 12:00Z
const MIXED_BATCH = '50000000-0000-0000-0000-000000000001'
const NOW = Date.parse('2026-11-30T03:00:00Z')
const DAY = 24 * 60 * 60 * 1000

const png = () => {
  const bytes = new Uint8Array(64)
  bytes.set([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a, 0, 0, 0, 13, 0x49, 0x48, 0x44, 0x52])
  new DataView(bytes.buffer).setUint32(16, 800); new DataView(bytes.buffer).setUint32(20, 600)
  return new File([bytes], 'to-hu.png', { type: 'image/png' })
}
const filled = patch => ({
  ...emptyDraft(), type: 'SPOILED_FRUIT', description: 'Dưa hấu bị chua, có mùi', contactName: 'Nguyễn Văn An', contactPhone: '0912 345 678',
  bankName: 'Vietcombank', bankAccountNumber: '0123 4567 89', bankAccountHolder: ' nguyễn  văn an ', consent: true, photos: [png()], ...patch,
})
const fails = (status, check = () => true) => error => error instanceof ApiError && error.status === status && check(error)

// ---- pure rules

test('the order link lives at /report/o/{token}; the machine link keeps /report/{token}', () => {
  assert.equal(resolvePage('/report/o/mock-order-abc_DEF-123'), 'incident')
  assert.equal(orderTokenFromPath('/report/o/mock-order-abc_DEF-123'), 'mock-order-abc_DEF-123')
  assert.equal(orderTokenFromPath('/report/o/mock-order-abc/'), 'mock-order-abc')
  for (const bad of ['/report/o', '/report/o/', '/report/abc', '/report/o/a%20b', `/report/o/${'a'.repeat(65)}`]) assert.equal(orderTokenFromPath(bad), '', bad)
  assert.equal(tokenFromPath('/report/o/mock-order-abc'), '', 'an order token is not a machine token')
})

test('Form 1 offers the order types, Form 2 the machine types; a photo label per type', () => {
  assert.deepEqual([...ORDER_REPORT_TYPES], ['PAID_NOT_RECEIVED', 'WRONG_ITEM', 'SPOILED_FRUIT'])
  assert.deepEqual([...MACHINE_REPORT_TYPES], ['MACHINE_FAULT', 'SCREEN_FAULT', 'OTHER'])
  assert.deepEqual(offeredOrderTypes(['SPOILED_FRUIT', 'MACHINE_FAULT', 'NEW_KIND']).map(option => option.value), ['SPOILED_FRUIT'])
  assert.deepEqual(offeredOrderTypes(undefined).map(option => option.value), ['PAID_NOT_RECEIVED', 'WRONG_ITEM', 'SPOILED_FRUIT'])
  assert.match(photoLabel('SPOILED_FRUIT'), /hư/)
  assert.notEqual(photoLabel('WRONG_ITEM'), photoLabel('SPOILED_FRUIT'))
})

test('Form 1: without any one of the four required fields the form cannot be sent; a photo for wrong item and spoiled fruit', () => {
  assert.deepEqual(validateOrderIncident(filled({})), {})
  assert.deepEqual(Object.keys(validateOrderIncident(filled({ contactName: ' ' }))), ['contactName'])
  assert.deepEqual(Object.keys(validateOrderIncident(filled({ contactPhone: '' }))), ['contactPhone'])
  assert.deepEqual(Object.keys(validateOrderIncident(filled({ description: '' }))), ['description'])
  for (const field of ['bankName', 'bankAccountNumber', 'bankAccountHolder']) assert.deepEqual(Object.keys(validateOrderIncident(filled({ [field]: '' }))), [field], field)
  assert.deepEqual(Object.keys(validateOrderIncident(filled({ bankAccountNumber: '12345' }))), ['bankAccountNumber'], 'fewer than 6 digits')
  assert.deepEqual(Object.keys(validateOrderIncident(filled({ bankAccountHolder: 'AN 123' }))), ['bankAccountHolder'])
  assert.deepEqual(Object.keys(validateOrderIncident(filled({ photos: [] }))), ['photos'], 'spoiled fruit needs the photo of the bowl')
  assert.deepEqual(Object.keys(validateOrderIncident(filled({ type: 'WRONG_ITEM', photos: [] }))), ['photos'])
  assert.deepEqual(validateOrderIncident(filled({ type: 'PAID_NOT_RECEIVED', photos: [] })), {}, 'no photo of a bowl never received')
  assert.deepEqual(Object.keys(validateOrderIncident(filled({ type: 'MACHINE_FAULT' }))), ['type'], 'a machine type is not on Form 1')
  assert.deepEqual(Object.keys(validateOrderIncident(filled({ contactEmail: 'not-an-email' }))), ['contactEmail'])
  assert.deepEqual(Object.keys(validateOrderIncident(filled({ consent: false }))), ['consent'])
})

test('Form 1 body: normalised phone, account digits and holder; never an order code', () => {
  const body = orderReportBody(filled({ contactEmail: ' An@Example.COM ' }))
  assert.deepEqual(body, {
    type: 'SPOILED_FRUIT', description: 'Dưa hấu bị chua, có mùi', contactName: 'Nguyễn Văn An', contactPhone: '0912345678', contactEmail: 'an@example.com',
    bankName: 'Vietcombank', bankAccountNumber: '0123456789', bankAccountHolder: 'NGUYỄN VĂN AN', consent: true,
  })
  assert.ok(!('orderCode' in body))
  const form = buildOrderReportForm(filled({}))
  assert.equal(form.getAll('photos').length, 1)
  assert.equal(JSON.parse(form.get('report') instanceof Blob ? '{}' : form.get('report') ?? '{}').orderCode, undefined)
  assert.match(orderThankYou('RPT-20261130-AB12', true), /bổ sung vào phản ánh RPT-20261130-AB12/)
  assert.match(orderThankYou('RPT-20261130-AB12'), /RPT-20261130-AB12/)
})

test('an expired order link (410) says so, on load and on send', () => {
  const gone = new ApiError(410, 'REPORT_LINK_EXPIRED: the link of this order has expired')
  assert.deepEqual(formLoadProblem(gone), { kind: 'expired' })
  assert.equal(describeIncidentError(gone).message, EXPIRED_MESSAGE)
})

test('admin rules: actions per report and role; account text; refund needs the transfer ref; rejecting as not valid needs the reason', () => {
  const report = { status: 'IN_REVIEW', type: 'SPOILED_FRUIT', refundablePaymentId: 'p1', batch: { id: 'b1', saleBlocked: false } }
  assert.deepEqual(reportActions(report, true, true), ['confirm-refund', 'resolve', 'reject', 'check-batch'])
  assert.deepEqual(reportActions(report, true, false), ['resolve', 'reject', 'check-batch'], 'no PAYMENT_REFUND, no refund button')
  assert.deepEqual(reportActions({ ...report, batch: { id: 'b1', saleBlocked: true } }, true, true), ['confirm-refund', 'resolve', 'reject'], 'a blocked batch is not checked twice')
  assert.deepEqual(reportActions({ ...report, type: 'WRONG_ITEM' }, true, true), ['confirm-refund', 'resolve', 'reject'])
  assert.deepEqual(reportActions({ ...report, refundablePaymentId: null }, true, true), ['resolve', 'reject', 'check-batch'])
  assert.deepEqual(reportActions({ ...report, status: 'NEW', type: 'MACHINE_FAULT', batch: null }, true, true), ['review', 'resolve', 'reject'])
  assert.deepEqual(reportActions(report, false, true), [])
  assert.equal(bankAccountText({ bankName: 'Vietcombank', accountNumber: '0123456789', accountHolder: 'NGUYEN VAN AN', masked: false }), 'Vietcombank · 0123 4567 89 · NGUYEN VAN AN')
  assert.equal(bankAccountText({ bankName: 'Vietcombank', accountNumber: '•••• 6789', accountHolder: 'NGUYEN VAN AN', masked: true }), 'Vietcombank · •••• 6789 · NGUYEN VAN AN')
  assert.equal(bankAccountText(null), '—')
  assert.match(sameBatchText(2), /2 phản ánh khác/)
  assert.deepEqual(Object.keys(validateConfirmRefund({ transferReference: ' ', note: '' })), ['transferReference'])
  assert.deepEqual(confirmRefundBody({ transferReference: ' FT26334000001 ', note: ' ' }), { transferReference: 'FT26334000001' })
  // L1 (ko, 16/12/2026): rejecting offers NOT_VALID first, then SPAM and DUPLICATE, all with a reason (issue #114).
  assert.deepEqual(REJECT_OPTIONS, ['NOT_VALID', 'SPAM', 'DUPLICATE'])
  assert.deepEqual(Object.keys(validateDecision({ resolution: 'SPAM', note: ' ' }, REJECT_OPTIONS)), ['note'])
  assert.deepEqual(validateDecision({ resolution: 'NOT_VALID', note: 'Máy ghi đã nhả hộp' }, REJECT_OPTIONS), {})
  assert.deepEqual(Object.keys(validateDecision({ resolution: 'NOT_VALID', note: '' }, REJECT_OPTIONS)), ['note'])
  assert.deepEqual(validateDecision({ resolution: 'DUPLICATE', note: 'Trùng PA-0001' }, REJECT_OPTIONS), {})
  assert.deepEqual(validateDecision({ resolution: 'FIXED', note: '' }, ['FIXED']), {}, 'resolving needs no note')
})

test('refunds: the delivered-order reasons; the account the customer gave comes before the payer', () => {
  assert.ok(REFUND_REASONS.includes('SPOILED_FRUIT') && REFUND_REASONS.includes('WRONG_ITEM'))
  const payer = { accountName: 'NGUYEN VAN B', accountNumber: '999888777', bankName: 'ACB' }
  assert.deepEqual(refundAccountLines({ payer, customerReport: { bankAccount: { bankName: 'Vietcombank', accountNumber: '0123456789', accountHolder: 'NGUYEN VAN AN', masked: false } } }),
    { name: 'NGUYEN VAN AN', account: '0123456789', bank: 'Vietcombank', fromReport: true })
  assert.equal(refundAccountLines({ payer, customerReport: null }).fromReport, false)
})

// ---- mock, KM-05

function setup() {
  const state = { clock: NOW, token: null }
  const fetcher = createMockFetcher(parseSelection('all'), { getSearch: () => '', now: () => state.clock, realFetch: async () => { throw new Error('no network') } })
  configureClient({ baseUrl: '', fetcher, getToken: () => state.token, onUnauthorized: () => {} })
  return state
}
async function signIn(state, who) {
  state.token = (await authApi.login({ email: MOCK_ACCOUNTS[who], password: MOCK_PASSWORDS[who] })).accessToken
}
const tokenOf = url => orderTokenFromPath(new URL(url).pathname)
async function orderToken(orderId) {
  const link = (await createKioskApi('any-kiosk-key').incidentReportLink(undefined, undefined, orderId)).data
  assert.equal(link.kind, 'ORDER')
  return tokenOf(link.url)
}

test('mock kiosk: with orderId the link is the order\'s own (7 days); without it the machine\'s', async () => {
  setup()
  const kiosk = createKioskApi('any-kiosk-key')
  const own = (await kiosk.incidentReportLink(undefined, undefined, ORDER_1)).data
  assert.equal(own.kind, 'ORDER')
  assert.match(new URL(own.url).pathname, /^\/report\/o\/[A-Za-z0-9_-]+$/)
  assert.equal(own.expiresAt, new Date(Date.parse('2026-11-30T00:00:00Z') + 7 * DAY).toISOString())
  const machine = (await kiosk.incidentReportLink()).data
  assert.equal(machine.kind, 'MACHINE')
  assert.equal(tokenFromPath(new URL(machine.url).pathname), seedReportToken('DEV-MACHINE-01'))
})

test('mock Form 1: the order is shown read-only; the customer types no order code; an unknown token is 404, after 7 days 410', async () => {
  const state = setup()
  const token = await orderToken(ORDER_1)
  const form = await publicReportsApi.orderForm(token)
  assert.equal(form.kind, 'ORDER')
  assert.equal(form.machineCode, 'DEV-MACHINE-01')
  assert.equal(form.order.orderCode, 'ORD-20261130-00000001')
  assert.equal(form.order.status, 'COMPLETED')
  assert.deepEqual(form.order.items.map(line => line.productName), ['Mixed fruit bowl'])
  assert.deepEqual(form.types, ['PAID_NOT_RECEIVED', 'WRONG_ITEM', 'SPOILED_FRUIT'])
  await assert.rejects(publicReportsApi.orderForm('mock-order-unknown-000000'), fails(404))
  state.clock = Date.parse('2026-11-30T00:00:00Z') + 7 * DAY + 1
  await assert.rejects(publicReportsApi.orderForm(token), fails(410))
  await assert.rejects(publicReportsApi.orderSubmit(token, buildOrderReportForm(filled({}))), fails(410))
})

test('mock Form 1: each of the four fields and the photo are required by the server too; a machine type is refused', async () => {
  const state = setup()
  const token = await orderToken(ORDER_1)
  const raw = (patch, photos = [png()]) => {
    state.clock += 61_000 // 5 sends a minute
    const data = new FormData()
    data.append('report', new Blob([JSON.stringify({ ...orderReportBody(filled({})), ...patch })], { type: 'application/json' }))
    for (const photo of photos) data.append('photos', photo)
    return publicReportsApi.orderSubmit(token, data)
  }
  for (const field of ['contactName', 'contactPhone', 'description', 'bankName', 'bankAccountNumber', 'bankAccountHolder']) {
    await assert.rejects(raw({ [field]: '' }), fails(400, error => !!error.fieldErrors?.[field]), field)
  }
  await assert.rejects(raw({}, []), fails(400, error => !!error.fieldErrors?.photos))
  await assert.rejects(raw({ type: 'MACHINE_FAULT' }), fails(400, error => !!error.fieldErrors?.type))
  await assert.rejects(raw({ orderCode: 'ORD-20261130-00000001' }), fails(400), 'an order code is not a field of Form 1')
})

test('mock Form 2: the machine form lists the machine types (kind MACHINE)', async () => {
  setup()
  const form = await publicReportsApi.form(seedReportToken('DEV-MACHINE-01'))
  assert.equal(form.kind, 'MACHINE')
  assert.deepEqual(form.types, ['MACHINE_FAULT', 'SCREEN_FAULT', 'OTHER'])
})

test('mock KM-05: report → notification → detail (order, batch, account) → confirm the refund → order REFUNDED for SPOILED_FRUIT', async () => {
  const state = setup()
  const token = await orderToken(ORDER_1)
  const receipt = await publicReportsApi.orderSubmit(token, buildOrderReportForm(filled({})))
  assert.match(receipt.reportCode, /^RPT-\d{8}-[0-9A-Z]{4}$/)
  assert.ok(!receipt.appended)
  // Sending again adds to the open report of the order.
  const again = await publicReportsApi.orderSubmit(token, buildOrderReportForm(filled({ description: 'Bổ sung: thêm ảnh' })))
  assert.deepEqual([again.reportCode, again.appended], [receipt.reportCode, true])
  assert.equal((await publicReportsApi.orderForm(token)).openReportCode, receipt.reportCode)

  await signIn(state, 'staff')
  // Đợt 4: customer reports are the Admin's; STAFF cannot list them (nor see a bank account).
  await assert.rejects(customerReportsApi.list({ page: 0, size: 100 }), error => error.status === 403)

  await signIn(state, 'admin')
  const notes = (await notificationsApi.mine({ page: 0, size: 50 })).content
  const note = notes.find(row => row.targetType === 'CUSTOMER_REPORT')
  assert.ok(note, 'the admin is told about the report')
  const report = (await customerReportsApi.list({ page: 0, size: 100 })).content.find(row => row.code === receipt.reportCode)
  const detail = await customerReportsApi.get(report.id)
  assert.equal(detail.type, 'SPOILED_FRUIT')
  assert.equal(detail.order.orderCode, 'ORD-20261130-00000001')
  assert.equal(detail.machineCode, 'DEV-MACHINE-01')
  assert.deepEqual([detail.batch.id, detail.batch.batchCode, detail.batch.saleBlocked], [MIXED_BATCH, 'SEED-MIXED-01', false])
  assert.deepEqual(detail.bankAccount, { bankName: 'Vietcombank', accountNumber: '0123456789', accountHolder: 'NGUYỄN VĂN AN', masked: false })
  assert.ok(detail.photos.length >= 1)
  assert.ok(detail.refundablePaymentId)
  assert.ok(reportActions(detail, true, true).includes('confirm-refund'))

  await assert.rejects(customerReportsApi.confirmRefund(report.id, { transferReference: '' }), fails(400))
  const refunded = await customerReportsApi.confirmRefund(report.id, { transferReference: 'FT26334000001' })
  assert.equal(refunded.status, 'RESOLVED')
  assert.equal((await ordersApi.get(ORDER_1)).status, 'REFUNDED')
  const row = (await refundsApi.list({ page: 0, size: 100 })).content.find(candidate => candidate.order?.id === ORDER_1)
  assert.deepEqual([row.reason, row.transferReference], ['SPOILED_FRUIT', 'FT26334000001'])
  await assert.rejects(customerReportsApi.confirmRefund(report.id, { transferReference: 'FT26334000002' }), fails(409))
})

test('mock KM-05: rejecting needs the reason', async () => {
  const state = setup()
  const token = await orderToken(ORDER_1)
  const receipt = await publicReportsApi.orderSubmit(token, buildOrderReportForm(filled({ type: 'WRONG_ITEM' })))
  await signIn(state, 'admin')
  const report = (await customerReportsApi.list({ page: 0, size: 100 })).content.find(row => row.code === receipt.reportCode)
  await assert.rejects(customerReportsApi.reject(report.id, { resolution: 'SPAM' }), fails(400, error => !!error.fieldErrors?.note))
  await assert.rejects(customerReportsApi.reject(report.id, { resolution: 'NOT_VALID' }), fails(400, error => !!error.fieldErrors?.note), 'NOT_VALID needs the reason too')
  const rejected = await customerReportsApi.reject(report.id, { resolution: 'DUPLICATE', note: 'Trùng phản ánh trước' })
  assert.deepEqual([rejected.status, rejected.resolution, rejected.resolutionNote], ['REJECTED', 'DUPLICATE', 'Trùng phản ánh trước'])
  assert.equal((await ordersApi.get(ORDER_1)).status, 'COMPLETED', 'no refund')
})

test('mock KM-05: "Kiểm tra lô" stops the batch, gives a work order to take its bowls out; the kiosk sells none; "Mở bán lại"', async () => {
  const state = setup()
  const kiosk = createKioskApi('any-kiosk-key')
  const mixedOnSale = async () => (await kiosk.catalog()).data.products.filter(product => product.name === 'Mixed fruit bowl').reduce((sum, product) => sum + (product.availableQuantity ?? 0), 0)
  const before = await mixedOnSale()
  assert.ok(before > 0)
  const token = await orderToken(ORDER_1)
  const receipt = await publicReportsApi.orderSubmit(token, buildOrderReportForm(filled({})))
  await signIn(state, 'admin')
  const report = (await customerReportsApi.list({ page: 0, size: 100 })).content.find(row => row.code === receipt.reportCode)
  // Backend #114: the reason is required.
  await assert.rejects(customerReportsApi.checkBatch(report.id, { reason: '' }), fails(400))
  const result = await customerReportsApi.checkBatch(report.id, { reason: 'Khách báo trái cây hư' })
  assert.deepEqual(result.batch, { id: MIXED_BATCH, batchCode: 'SEED-MIXED-01', saleBlocked: true })
  assert.ok(result.workOrders.length >= 1)
  assert.ok(result.workOrders.every(order => order.bowls > 0 && order.code && order.slotCodes.length > 0))
  await assert.rejects(customerReportsApi.checkBatch(report.id, { reason: 'lần nữa' }), fails(409))
  assert.equal((await customerReportsApi.get(report.id)).batch.saleBlocked, true)
  const batch = (await batchesApi.list({ page: 0, size: 100 })).content.find(row => row.id === MIXED_BATCH)
  assert.equal(batch.saleBlocked, true)
  assert.ok(batch.saleBlockReason)
  assert.equal(await mixedOnSale(), 0, 'the kiosk skips bowls of a blocked batch')

  await assert.rejects(batchesApi.unblockSale(MIXED_BATCH, '  '), fails(400), 'the note is required')
  const resumed = await batchesApi.unblockSale(MIXED_BATCH, 'Đã kiểm tra, lô bình thường')
  assert.equal(resumed.saleBlocked, false)
  assert.equal(await mixedOnSale(), before)
  await assert.rejects(batchesApi.unblockSale(MIXED_BATCH, 'Lần hai'), fails(409))
})

test('mock: two spoiled-fruit reports of one batch within 24 hours stop the batch and tell the admins', async () => {
  const state = setup()
  await publicReportsApi.orderSubmit(await orderToken(ORDER_1), buildOrderReportForm(filled({})))
  await signIn(state, 'admin')
  assert.equal((await batchesApi.list({ page: 0, size: 100 })).content.find(row => row.id === MIXED_BATCH).saleBlocked ?? false, false, 'one report is not enough')
  state.token = null
  await publicReportsApi.orderSubmit(await orderToken(ORDER_13), buildOrderReportForm(filled({ contactName: 'Trần Thị Bình' })))
  await signIn(state, 'admin')
  assert.equal((await batchesApi.list({ page: 0, size: 100 })).content.find(row => row.id === MIXED_BATCH).saleBlocked, true)
  const notes = (await notificationsApi.mine({ page: 0, size: 50 })).content
  assert.ok(notes.some(row => /SEED-MIXED-01/.test(row.title) && row.severity === 'CRITICAL'))
  const report = (await customerReportsApi.list({ page: 0, size: 100 })).content.find(row => row.type === 'SPOILED_FRUIT')
  const detail = await customerReportsApi.get(report.id)
  assert.equal(detail.batch.sameBatchReports.length, 1)
})

test('X6c: the manual decision cannot close a report as refunded; recording the refund does', () => {
  assert.deepEqual([...RESOLVE_OPTIONS], ['FIXED', 'NO_ACTION_NEEDED'])
})

test('BE #134 (X6c): resolve of a failed paid order is 409 REFUND_REQUIRED, explained as “record the refund”', async () => {
  const { ApiError: Err } = await import('../src/api/client.ts')
  const { reportActionError, REPORT_REFUND_REQUIRED } = await import('../src/admin/customer-reports.ts')
  assert.equal(reportActionError(new Err(409, 'REFUND_REQUIRED: the order failed to dispense and is paid')).message, REPORT_REFUND_REQUIRED)
})

test('order report form: the backend (#113) sends the order flat; the page reads it nested (it went blank on .items)', async () => {
  const flat = { kind: 'ORDER', machineName: 'Máy thử', machineCode: 'M1', orderCode: 'ORD-20261216-X', productName: 'Thơm', amount: 2000,
    purchasedAt: '2026-12-15T18:30:51Z', expiresAt: '2026-12-22T18:30:51Z', types: ['PAID_NOT_RECEIVED', 'WRONG_ITEM', 'SPOILED_FRUIT'],
    requiredFields: {}, consentText: 'x', maxPhotos: 3, maxPhotoBytes: 2097152 }
  configureClient({ baseUrl: '', getToken: () => null, onUnauthorized: () => {}, fetcher: async () => new Response(JSON.stringify({ data: flat }), { status: 200, headers: { 'Content-Type': 'application/json' } }) })
  const form = await publicReportsApi.orderForm('mZqjmDL2Hbi07cm4AeJK7g')
  assert.deepEqual(form.order, { orderCode: 'ORD-20261216-X', status: '', createdAt: '2026-12-15T18:30:51Z', totalAmount: 2000, items: [{ productName: 'Thơm', quantity: 1 }] })
  assert.deepEqual([form.machineCode, form.machineName, form.types.length, form.maxPhotos], ['M1', 'Máy thử', 3, 3])
})

test('the customer bank account: the backend (#114) sends `bank`, the draft `bankAccount`; the refund goes to the declared account', async () => {
  const { declaredBank } = await import('../src/admin/customer-reports.ts')
  const bank = { bankName: 'Vietcombank', accountNumber: '****6789', accountHolder: 'N.V.A', masked: true }
  assert.deepEqual(declaredBank({ bank }), bank)
  assert.deepEqual(declaredBank({ bankAccount: bank }), bank)
  assert.equal(declaredBank({ bank: { bankName: 'MB' } }), null)
  assert.equal(declaredBank(null), null)
  const lines = refundAccountLines({ payer: { accountName: 'PAYER', accountNumber: '111', bankId: '970436' }, customerReport: { bank } })
  assert.deepEqual(lines, { name: 'N.V.A', account: '****6789', bank: 'Vietcombank', fromReport: true })
})

test('L1: a report can be rejected as not valid; a backend without the value is explained', async () => {
  const { reportActionError, NOT_VALID_UNSUPPORTED, resolutionLabel } = await import('../src/admin/customer-reports.ts')
  const { ApiError } = await import('../src/api/client.ts')
  assert.equal(resolutionLabel('NOT_VALID'), 'Không đúng sự thật')
  const old = new ApiError(400, 'Validation failed', { resolution: 'Must be one of: SPAM, DUPLICATE' })
  assert.equal(reportActionError(old, 'NOT_VALID').message, NOT_VALID_UNSUPPORTED)
  assert.equal(reportActionError(old, 'SPAM'), old, 'other resolutions keep the server message')
})
