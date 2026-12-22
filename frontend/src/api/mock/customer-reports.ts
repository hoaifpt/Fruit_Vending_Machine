// Mock of the customer incident reports of the real backend (#74, docs/customer-reports.md, api.yaml): the public form
// behind a machine's report token (QR), the kiosk's report link, the management list / detail / photo / review /
// resolve / reject, and the rotation of a machine's token. Messages in English as the backend sends them; business 409s
// start with the backend's code. Every accepted report verifies its order (verdict), then opens or joins an INCIDENT
// work order (source CUSTOMER_REPORT). Contact data is masked in lists and for callers without CUSTOMER_REPORT_MANAGE,
// and never written on the work order. Nothing is deleted.
// Đợt 3 (ĐX-6, ĐX-7, drafts in api/drafts/incident-refund.d.ts): every order has its own report link (orders.report_token,
// /report/o/{token}, 7 days from the order's creation, then 410); Form 1 by order needs name, phone, details and the
// bank account (a photo for WRONG_ITEM / SPOILED_FRUIT), a second report of the order is added to the open one. The
// machine form (Form 2) lists MACHINE_FAULT, SCREEN_FAULT, OTHER with kind MACHINE, and still takes the older types the
// current backend accepts. Admin: confirm-refund (the refund recorded from the report), reject (SPAM, DUPLICATE) with a note,
// check-batch (batch off sale + a work order per machine holding its bowls); 2 SPOILED_FRUIT reports of one batch in
// 24 hours stop the batch by themselves.
import { bumpVersion, checkOptionalVersion, conflict, created, fixedPage, Form, MockHttpError, notFound, ok } from './http.ts'
import type { Reply } from './http.ts'
import type { HandlerContext, Route } from './handlers.ts'
import { permissionsOfUser } from './handlers.ts'
import type { MockOrder, MockStore } from './seed.ts'
import { closed, createWorkOrder, recordEvent } from './work-orders.ts'
import { applyRefund, payingPaymentOf } from './refunds.ts'
import type { Reason } from './refunds.ts'
import type { MockWorkOrder } from './work-orders.ts'
import type { components } from '../schema'
import type { CustomerReportDetailV33, RefundCandidateReportV33 } from '../drafts/incident-refund'
import { addDays, isDateString, vietnamDate } from '../../admin/maintenance-schedules.ts'
import { adminIds, notify, notifyCustomerReport } from './notifications.ts'

type S = components['schemas']
/** PAID_NOT_RECEIVED and PRODUCT_QUALITY: older machine-form types the mock still accepts (the backend takes them on the order form only, PRODUCT_QUALITY no more). */
export type ReportType = NonNullable<S['PublicReportRequest']['type']> | 'WRONG_ITEM' | 'SPOILED_FRUIT' | 'SCREEN_FAULT' | 'PAID_NOT_RECEIVED' | 'PRODUCT_QUALITY'
/** PRODUCT_QUALITY is SPOILED_FRUIT for the pages since the backend replaced it. */
const wireType = (type: ReportType): Exclude<ReportType, 'PRODUCT_QUALITY'> => (type === 'PRODUCT_QUALITY' ? 'SPOILED_FRUIT' : type)
export type ReportStatus = NonNullable<S['CustomerReportSummaryResponse']['status']>
export type ReportVerdict = NonNullable<S['CustomerReportSummaryResponse']['verdict']>
export type ReportResolution = NonNullable<S['CustomerReportSummaryResponse']['resolution']> | 'NOT_VALID' // L1: asked of the backend 16/12/2026

/** A file part of a multipart body, as fetcher.ts passes it to handlers. */
export interface MockUploadedFile { name: string; type: string; size: number; bytes?: Uint8Array }
/** `legacy`: a row not moved to blob storage (no signed URLs, read through the photo endpoint), as before backend #80. */
export interface MockReportPhoto { id: string; contentType: 'image/jpeg' | 'image/png'; sizeBytes: number; bytes: Uint8Array; legacy?: boolean }
export interface MockCustomerReport {
  /** BE #166: bumped by every review / decision; optional so stored mock data from before stays valid. */
  version?: number
  id: string; code: string; machineId: string; type: ReportType; status: ReportStatus; verdict: ReportVerdict
  description: string | null; orderCodeInput: string | null; orderId: string | null; batchCode: string | null
  contactName: string | null; contactPhone: string | null; contactEmail: string | null
  /** Đợt 3: Form 1's bank account (null on the machine form). */
  bankName?: string | null; bankAccountNumber?: string | null; bankAccountHolder?: string | null
  photos: MockReportPhoto[]; workOrderId: string | null
  resolution: ReportResolution | null; resolutionNote: string | null; resolvedById: string | null; resolvedAt: string | null
  createdAt: string; updatedAt: string
}

/** Types the machine form takes: Form 2's own (V33) and the older ones of the current backend. */
export const REPORT_TYPES: readonly ReportType[] = ['PAID_NOT_RECEIVED', 'PRODUCT_QUALITY', 'MACHINE_FAULT', 'SCREEN_FAULT', 'OTHER']
export const MACHINE_TYPES: readonly ReportType[] = ['MACHINE_FAULT', 'SCREEN_FAULT', 'OTHER']
export const ORDER_TYPES: readonly ReportType[] = ['PAID_NOT_RECEIVED', 'WRONG_ITEM', 'SPOILED_FRUIT']
/** ĐX-6: days an order's report link stays open, from the order's creation. */
export const ORDER_REPORT_DAYS = 7
const STATUSES: readonly ReportStatus[] = ['NEW', 'IN_REVIEW', 'RESOLVED', 'REJECTED']
const VERDICTS: readonly ReportVerdict[] = ['NOT_APPLICABLE', 'ORDER_NOT_FOUND', 'REFUND_ELIGIBLE', 'DISPENSE_PENDING', 'DELIVERED_PER_MACHINE', 'ALREADY_REFUNDED', 'NOT_PAID']
// Issue #134 (X6c): REFUNDED is set only by a recorded refund (confirm-refund, payment refund).
const RESOLVE: readonly ReportResolution[] = ['FIXED', 'NO_ACTION_NEEDED']
const REJECT: readonly ReportResolution[] = ['NOT_VALID', 'SPAM', 'DUPLICATE']
/** app.public-report limits of the backend (defaults). */
export const REPORT_LIMITS = { perMinute: 5, perMachineHour: 60, formPerMinute: 30, maxPhotos: 3, maxPhotoBytes: 2 * 1024 * 1024, maxRequestBytes: 7 * 1024 * 1024, maxPixels: 4000 } as const
/** Form path of the web (PUBLIC_REPORT_BASE_URL in the backend's configuration). */
export const REPORT_PATH = '/report'
const FIELDS = ['type', 'orderCode', 'description', 'contactName', 'contactPhone', 'contactEmail', 'consent', 'website'] as const
const ORDER_CODE = /^ORD-\d{8}-[0-9A-Z]{8}$/
const PHONE = /^(0|\+84)[0-9]{9,10}$/
const EMAIL = /^[^@\s]+@[^@\s]+\.[^@\s]+$/
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i
const PRIORITY: Record<ReportType, 'HIGH' | 'NORMAL' | 'LOW'> = { PAID_NOT_RECEIVED: 'HIGH', MACHINE_FAULT: 'HIGH', SCREEN_FAULT: 'HIGH', PRODUCT_QUALITY: 'NORMAL', WRONG_ITEM: 'NORMAL', SPOILED_FRUIT: 'HIGH', OTHER: 'LOW' }
const OPEN: readonly ReportStatus[] = ['NEW', 'IN_REVIEW']
const MINUTE = 60_000, HOUR = 60 * MINUTE, DAY = 24 * HOUR
const BUSY_ORDER: readonly MockOrder['status'][] = ['PAID', 'DISPENSING']

const iso = (ms: number) => new Date(ms).toISOString()
const newId = () => crypto.randomUUID()
const decode = (value: string) => decodeURIComponent(value)
const has = (ctx: HandlerContext, code: string) => permissionsOfUser(ctx.store, ctx.user!).includes(code)
const code4 = () => Array.from({ length: 4 }, () => '0123456789ABCDEFGHJKMNPQRSTVWXYZ'[Math.floor(Math.random() * 32)]).join('')
function route(method: string, template: string, policy: Route['policy'], handle: Route['handle']): Route {
  return { method, pattern: new RegExp(`^${template.replace(/:(\w+)/g, '(?<$1>[^/]+)')}/?$`), policy, handle }
}

// ---- report token of a machine (machines.report_token, never in a machine response)

/** Seed token of a machine: 22..32 characters of [A-Za-z0-9_-], readable in demos (`/report/mock-report-token-dev-machine-01`). */
export function seedReportToken(machineCode: string): string {
  return `mock-report-token-${machineCode.toLowerCase()}`.replace(/[^a-z0-9_-]/g, '-').slice(0, 32).padEnd(22, '0')
}
function newToken(): string {
  const bytes = crypto.getRandomValues(new Uint8Array(16))
  return btoa(String.fromCharCode(...bytes)).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '')
}
/** Base URL of the public form (the web serving the mock), as the backend reads PUBLIC_REPORT_BASE_URL. */
export function reportBaseUrl(): string {
  const origin = (globalThis as { location?: { origin?: string } }).location?.origin
  return `${origin && /^https?:/.test(origin) ? origin : 'http://localhost:5173'}${REPORT_PATH}`
}
export function reportUrl(store: MockStore, machineId: string, orderCode?: string | null): string {
  const url = new URL(`${reportBaseUrl()}/${store.reportTokens[machineId]}`)
  if (orderCode) url.searchParams.set('order', orderCode)
  return url.toString()
}
function machineOfToken(store: MockStore, token: string) {
  const entry = Object.entries(store.reportTokens).find(([, value]) => value === token)
  const machine = entry ? store.machines.find(candidate => candidate.id === entry[0]) : undefined
  if (!machine || machine.status === 'INACTIVE') throw notFound('Report form not found')
  return machine
}

// ---- report token of an order (ĐX-6: orders.report_token, 22 characters of base64url)

/** The order's token, made on first use: readable in demos (`/report/o/mock-order-ord-20261109-ab12cd34`). */
export function orderReportToken(store: MockStore, order: MockOrder): string {
  const tokens = (store.orderReportTokens ??= {})
  return (tokens[order.id] ??= `mock-order-${order.orderCode.toLowerCase()}`.replace(/[^a-z0-9_-]/g, '-').slice(0, 40).padEnd(22, '0'))
}
export const orderReportExpiry = (order: MockOrder) => iso(Date.parse(order.createdAt) + ORDER_REPORT_DAYS * DAY)
export function orderReportUrl(store: MockStore, order: MockOrder): string {
  return `${reportBaseUrl()}/o/${orderReportToken(store, order)}`
}
function orderOfToken(store: MockStore, token: string, now: number): MockOrder {
  const tokens = store.orderReportTokens ?? {}
  let order = store.orders.find(candidate => tokens[candidate.id] === token)
  // Seed orders get their token when first read (the kiosk link), or straight from the readable form.
  if (!order) order = store.orders.find(candidate => !tokens[candidate.id] && orderReportToken(store, candidate) === token)
  if (!order) throw notFound('Report link not found')
  if (now >= Date.parse(orderReportExpiry(order))) throw new MockHttpError(410, 'REPORT_LINK_EXPIRED: the report link of this order is older than 7 days')
  return order
}

// ---- rate limits (one in-memory sliding window, a single source in the mock)

function limit(log: number[], now: number, windowMs: number, max: number) {
  while (log.length && log[0] <= now - windowMs) log.shift()
  if (log.length >= max) throw new MockHttpError(429, 'Too many requests, try again later', undefined, { 'Retry-After': String(Math.max(1, Math.ceil((log[0] + windowMs - now) / 1000))) })
  log.push(now)
}

// ---- masking

export function maskPhone(phone: string | null): string | null {
  if (!phone) return null
  return phone.length <= 6 ? '****' : `${phone.slice(0, 3)}****${phone.slice(-3)}`
}
export function maskEmail(email: string | null): string | null {
  if (!email) return null
  const at = email.indexOf('@')
  return at <= 0 ? '***' : `${email[0]}***${email.slice(at)}`
}
const maskName = (name: string | null) => (name ? `${[...name][0]}***` : null)
function contactView(report: MockCustomerReport, full: boolean): S['ReportContactResponse'] {
  return full
    ? { name: report.contactName ?? undefined, phone: report.contactPhone ?? undefined, email: report.contactEmail ?? undefined, masked: false }
    : { name: maskName(report.contactName) ?? undefined, phone: maskPhone(report.contactPhone) ?? undefined, email: maskEmail(report.contactEmail) ?? undefined, masked: true }
}

/** data:image URL of a photo's bytes (chunked so a large photo does not overflow the argument list). */
function photoDataUrl(photo: MockReportPhoto): string {
  let binary = ''
  for (let index = 0; index < photo.bytes.length; index += 0x8000) binary += String.fromCharCode(...photo.bytes.subarray(index, index + 0x8000))
  return `data:${photo.contentType};base64,${btoa(binary)}`
}

// ---- photos: magic bytes and dimensions, as the backend checks them before decoding

export function photoKind(bytes: Uint8Array): 'image/jpeg' | 'image/png' | null {
  if (bytes.length >= 3 && bytes[0] === 0xff && bytes[1] === 0xd8 && bytes[2] === 0xff) return 'image/jpeg'
  if (bytes.length >= 8 && [0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a].every((byte, index) => bytes[index] === byte)) return 'image/png'
  return null
}
/** Width and height from the PNG IHDR or the first JPEG SOF marker; null when the header cannot be read. */
export function photoSize(bytes: Uint8Array): { width: number; height: number } | null {
  const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength)
  if (photoKind(bytes) === 'image/png') return bytes.length >= 24 ? { width: view.getUint32(16), height: view.getUint32(20) } : null
  let offset = 2
  while (offset + 9 < bytes.length) {
    if (bytes[offset] !== 0xff) return null
    const marker = bytes[offset + 1]
    const length = view.getUint16(offset + 2)
    if (marker >= 0xc0 && marker <= 0xcf && marker !== 0xc4 && marker !== 0xc8 && marker !== 0xcc) return { height: view.getUint16(offset + 5), width: view.getUint16(offset + 7) }
    offset += 2 + length
  }
  return null
}

const isFile = (value: unknown): value is MockUploadedFile => !!value && typeof value === 'object' && typeof (value as MockUploadedFile).size === 'number'

// ---- verdict, batch and work order of a new report

function payingPayment(store: MockStore, orderId: string) {
  return store.payments.filter(payment => payment.orderId === orderId && (payment.status === 'SUCCESS' || payment.status === 'REFUNDED') && payment.paidAt)
    .sort((a, b) => a.paidAt!.localeCompare(b.paidAt!) || a.id.localeCompare(b.id))[0]
}

/** Verdict of a report naming an order (docs/customer-reports.md "Đối chiếu đơn"). */
export function verdictOf(store: MockStore, order: MockOrder | undefined): ReportVerdict {
  if (!order) return 'ORDER_NOT_FOUND'
  const paying = payingPayment(store, order.id)
  if (order.status === 'REFUNDED' || paying?.status === 'REFUNDED') return 'ALREADY_REFUNDED'
  if (BUSY_ORDER.includes(order.status)) return 'DISPENSE_PENDING'
  if (order.status === 'DISPENSE_FAILED' && paying?.status === 'SUCCESS') return 'REFUND_ELIGIBLE'
  if (order.status === 'COMPLETED') return 'DELIVERED_PER_MACHINE'
  if (order.status === 'CANCELLED' && store.payments.some(payment => payment.orderId === order.id && payment.status === 'SUCCESS')) return 'REFUND_ELIGIBLE'
  return 'NOT_PAID'
}

function linkedView(report: MockCustomerReport): S['WorkOrderLinkedReport'] {
  // V33 types (WRONG_ITEM, SPOILED_FRUIT, SCREEN_FAULT) pass through as the backend will send them.
  return { id: report.id, code: report.code, type: report.type as S['WorkOrderLinkedReport']['type'], verdict: report.verdict, status: report.status }
}
/** Keeps the work order's linkedReports in step with the report (status after review / resolve / reject). */
function syncLinked(store: MockStore, report: MockCustomerReport) {
  const order = store.workOrders.find(candidate => candidate.id === report.workOrderId)
  if (!order) return
  const index = order.linkedReports.findIndex(row => row.id === report.id)
  if (index >= 0) order.linkedReports[index] = linkedView(report)
  else order.linkedReports.push(linkedView(report))
}

const TYPE_WORDS: Record<ReportType, string> = { PAID_NOT_RECEIVED: 'Paid, not received', PRODUCT_QUALITY: 'Product quality', WRONG_ITEM: 'Wrong item', SPOILED_FRUIT: 'Spoiled fruit', MACHINE_FAULT: 'Machine fault', SCREEN_FAULT: 'Screen fault', OTHER: 'Other' }

function attachWorkOrder(store: MockStore, report: MockCustomerReport, now: number) {
  const unfinished = (order: MockWorkOrder | undefined) => !!order && !closed(order.status)
  // 1. Another open report of the same order with an unfinished work order: join it, IN_REVIEW, no new notification.
  const sibling = report.orderId ? store.customerReports.find(other => other.id !== report.id && other.orderId === report.orderId && OPEN.includes(other.status)
    && unfinished(store.workOrders.find(order => order.id === other.workOrderId))) : undefined
  let target = sibling ? store.workOrders.find(order => order.id === sibling.workOrderId) : undefined
  if (target) report.status = 'IN_REVIEW'
  // 2. MACHINE_FAULT / OTHER while the machine has an unfinished INCIDENT work order from customer reports.
  if (!target && (report.type === 'MACHINE_FAULT' || report.type === 'SCREEN_FAULT' || report.type === 'OTHER')) {
    target = store.workOrders.find(order => order.machineId === report.machineId && order.type === 'INCIDENT' && order.source === 'CUSTOMER_REPORT' && !closed(order.status))
  }
  if (target) {
    report.workOrderId = target.id
    target.linkedReports.push(linkedView(report))
    recordEvent(store, target, 'NOTE', null, now, { before: target.status, note: `New customer report ${report.code}` })
    target.updatedAt = iso(now)
    return
  }
  // 3. A new INCIDENT work order created by the system, due in 24 hours. Never any contact data in it.
  const summary = [report.orderCodeInput ? `Order ${report.orderCodeInput} (${report.verdict})` : null, report.description].filter(Boolean).join('\n') || null
  const order = createWorkOrder(store, {
    type: 'INCIDENT', source: 'CUSTOMER_REPORT', machineId: report.machineId, title: `[${report.code}] ${TYPE_WORDS[report.type]}`, description: summary,
    priority: PRIORITY[report.type], dueAt: iso(now + DAY), createdById: null, linkedReports: [linkedView(report)],
  }, now)
  report.workOrderId = order.id
}

/** POST /payments/{id}/refund closes the open reports of the order (RESOLVED / REFUNDED by the refunding admin). */
export function resolveReportsOnRefund(store: MockStore, orderId: string, userId: string, now: number) {
  for (const report of store.customerReports) {
    if (report.orderId !== orderId || !OPEN.includes(report.status)) continue
    Object.assign(report, { status: 'RESOLVED', resolution: 'REFUNDED', resolvedById: userId, resolvedAt: iso(now), updatedAt: iso(now) })
    syncLinked(store, report)
  }
}

/** Đợt 4 (ĐX-5): the stuck bowl was handed to the customer: the order's open reports close as FIXED. */
export function resolveReportsOnHandover(store: MockStore, orderId: string, userId: string, now: number) {
  for (const report of store.customerReports) {
    if (report.orderId !== orderId || !OPEN.includes(report.status)) continue
    Object.assign(report, { status: 'RESOLVED', resolution: 'FIXED', resolutionNote: 'Nhân viên đã giao tay hộp bị kẹt cho khách.', resolvedById: userId, resolvedAt: iso(now), updatedAt: iso(now) })
    syncLinked(store, report)
  }
}

/** The open report of an order (oldest) that makes it a CUSTOMER_REPORT refund candidate, or undefined. */
export function refundReportOf(store: MockStore, orderId: string): MockCustomerReport | undefined {
  return store.customerReports.filter(report => report.orderId === orderId && OPEN.includes(report.status) && (report.verdict === 'REFUND_ELIGIBLE' || report.verdict === 'DELIVERED_PER_MACHINE'))
    .sort((a, b) => a.createdAt.localeCompare(b.createdAt))[0]
}
/** RefundCandidateReportResponse: contact masked. */
/** V33: plus the type and the bank account the customer gave (the candidate list is for PAYMENT_REFUND). */
export function candidateReportView(report: MockCustomerReport): RefundCandidateReportV33 {
  const bankAccount = report.bankAccountNumber
    ? { bankName: report.bankName ?? '', accountNumber: report.bankAccountNumber, accountHolder: report.bankAccountHolder ?? '', masked: false }
    : null
  return { id: report.id, reportCode: report.code, type: wireType(report.type), verdict: report.verdict, contactName: maskName(report.contactName) ?? undefined, contactPhone: maskPhone(report.contactPhone) ?? undefined, contactEmail: maskEmail(report.contactEmail) ?? undefined, bankAccount }
}

// ---- public form

function formInfo(ctx: HandlerContext): Reply {
  limit(ctx.store.formRequestLog, ctx.now, MINUTE, REPORT_LIMITS.formPerMinute)
  const machine = machineOfToken(ctx.store, decode(ctx.params.token))
  // V33 Form 2: the machine's own types only; order problems go through the order's link (Form 1).
  return ok({ kind: 'MACHINE', machineName: machine.name, machineCode: machine.code, types: [...MACHINE_TYPES], maxPhotos: REPORT_LIMITS.maxPhotos, maxPhotoBytes: REPORT_LIMITS.maxPhotoBytes })
}

function readReportPart(value: unknown): Record<string, unknown> {
  let text: string | undefined
  if (typeof value === 'string') text = value
  else if (isFile(value) && value.bytes) text = new TextDecoder().decode(value.bytes)
  if (text === undefined) throw new MockHttpError(400, 'Validation Failed', { report: 'Required part report is missing' })
  try {
    const parsed: unknown = JSON.parse(text)
    if (parsed && typeof parsed === 'object' && !Array.isArray(parsed)) return parsed as Record<string, unknown>
  } catch { /* below */ }
  throw new MockHttpError(400, 'Malformed report part')
}

/** Removes control characters except line breaks, as ReportSanitizer does. */
const clean = (value: string) => [...value].filter(char => { const code = char.codePointAt(0)!; return code === 10 || (code > 31 && code !== 127) }).join('').trim()

function submit(ctx: HandlerContext): Reply {
  const { store, now } = ctx
  // Counted before anything is read or checked (HandlerInterceptor), so a burst of invalid requests is limited too.
  limit(store.reportRequestLog, now, MINUTE, REPORT_LIMITS.perMinute)
  const machine = machineOfToken(store, decode(ctx.params.token))
  const machineLog = (store.machineReportLog[machine.id!] ??= [])
  limit(machineLog, now, HOUR, REPORT_LIMITS.perMachineHour)

  const parts = (ctx.body && typeof ctx.body === 'object' ? ctx.body : {}) as Record<string, unknown>
  const rawPhotos = parts.photos === undefined ? [] : Array.isArray(parts.photos) ? parts.photos : [parts.photos]
  const total = rawPhotos.reduce((sum: number, photo) => sum + (isFile(photo) ? photo.size : 0), 0)
  if (total > REPORT_LIMITS.maxRequestBytes) throw new MockHttpError(413, 'Request too large')
  const unknownParts = Object.keys(parts).filter(name => name !== 'report' && name !== 'photos')
  if (unknownParts.length) throw new MockHttpError(400, 'Validation Failed', Object.fromEntries(unknownParts.map(name => [name, 'Unknown part'])))

  const body = readReportPart(parts.report)
  const form = new Form(body, FIELDS)
  const website = body.website
  // Honeypot: accepted silently, nothing stored, same answer as a real report.
  if (typeof website === 'string' && website.trim()) return created({ reportCode: `RPT-${vietnamDate(now).replaceAll('-', '')}-${code4()}`, message: RECEIVED })
  const type = form.oneOf('type', REPORT_TYPES)
  const orderRaw = form.optionalText('orderCode', 32)
  const orderCode = orderRaw ? orderRaw.toUpperCase() : null
  if (orderCode && !ORDER_CODE.test(orderCode)) form.reject('orderCode', 'must match ORD-yyyyMMdd-XXXXXXXX')
  const descriptionRaw = body.description
  const description = typeof descriptionRaw === 'string' ? clean(descriptionRaw) || null : null
  if (descriptionRaw !== undefined && descriptionRaw !== null && typeof descriptionRaw !== 'string') form.reject('description', 'must be a string')
  if (description && description.length > 1000) form.reject('description', 'size must be between 1 and 1000')
  const contactName = form.optionalText('contactName', 100)
  const contactPhone = form.optionalText('contactPhone', 20)
  if (contactPhone && !PHONE.test(contactPhone)) form.reject('contactPhone', 'must match ^(0|\\+84)[0-9]{9,10}$')
  const emailRaw = form.optionalText('contactEmail', 254)
  const contactEmail = emailRaw ? emailRaw.toLowerCase() : null
  if (contactEmail && !EMAIL.test(contactEmail)) form.reject('contactEmail', 'must be a well-formed email address')
  if (body.consent !== true) form.reject('consent', 'must be true')
  if (!form.errors.type) {
    if (type === 'PAID_NOT_RECEIVED' && !orderCode && !form.errors.orderCode) form.reject('orderCode', 'is required for PAID_NOT_RECEIVED')
    if (type !== 'PAID_NOT_RECEIVED' && !description && !form.errors.description) form.reject('description', 'is required for this type')
    if ((type === 'PAID_NOT_RECEIVED' || type === 'PRODUCT_QUALITY') && !contactPhone && !contactEmail && !form.errors.contactPhone && !form.errors.contactEmail) form.reject('contactPhone', 'a phone or an e-mail is required for this type')
  }
  const photos: MockReportPhoto[] = []
  // Spoiled fruit needs a photo of the bowl (ko, 2026-12-12; backend rule PHOTO_REQUIRED for PRODUCT_QUALITY).
  if (type === 'PRODUCT_QUALITY' && !rawPhotos.length) form.reject('photos', 'PHOTO_REQUIRED: a photo of the spoiled fruit is required for PRODUCT_QUALITY')
  else if (rawPhotos.length > REPORT_LIMITS.maxPhotos) form.reject('photos', `at most ${REPORT_LIMITS.maxPhotos} photos`)
  else rawPhotos.forEach((photo, index) => {
    if (!isFile(photo) || !photo.bytes) { form.reject(`photos[${index}]`, 'must be a file'); return }
    const kind = photoKind(photo.bytes)
    if (photo.size > REPORT_LIMITS.maxPhotoBytes) form.reject(`photos[${index}]`, 'larger than 2 MB')
    else if (!kind) form.reject(`photos[${index}]`, 'must be a JPEG or PNG image')
    else {
      const size = photoSize(photo.bytes)
      if (!size) form.reject(`photos[${index}]`, 'unreadable image')
      else if (size.width > REPORT_LIMITS.maxPixels || size.height > REPORT_LIMITS.maxPixels) form.reject(`photos[${index}]`, 'at most 4000 x 4000 pixels')
      else photos.push({ id: newId(), contentType: kind, sizeBytes: photo.size, bytes: photo.bytes })
    }
  })
  form.done()

  // Order check: an order of this machine created within the last 7 days (from the start of the Vietnam day).
  const checks = !!orderCode && (type === 'PAID_NOT_RECEIVED' || type === 'PRODUCT_QUALITY')
  const since = Date.parse(`${addDays(vietnamDate(now), -7)}T00:00:00+07:00`)
  const order = checks ? store.orders.find(candidate => candidate.orderCode === orderCode && candidate.machineId === machine.id && Date.parse(candidate.createdAt) >= since) : undefined
  const verdict: ReportVerdict = checks ? verdictOf(store, order) : 'NOT_APPLICABLE'
  const batchCode = type === 'PRODUCT_QUALITY' && order?.status === 'COMPLETED'
    ? order.items.flatMap(line => line.allocations).find(allocation => allocation.status === 'DISPENSED')?.batchCode ?? null : null

  const day = vietnamDate(now).replaceAll('-', '')
  let code = `RPT-${day}-${code4()}`
  while (store.customerReports.some(report => report.code === code)) code = `RPT-${day}-${code4()}`
  const at = iso(now)
  const report: MockCustomerReport = {
    id: newId(), code, machineId: machine.id!, type, status: 'NEW', verdict, description, orderCodeInput: orderCode, orderId: order?.id ?? null, batchCode,
    contactName, contactPhone, contactEmail, photos, workOrderId: null, resolution: null, resolutionNote: null, resolvedById: null, resolvedAt: null, createdAt: at, updatedAt: at,
  }
  store.customerReports.push(report)
  attachWorkOrder(store, report, now)
  notifyCustomerReport(store, report, now)
  // Same body whatever the order: never tells whether an order exists or was paid.
  return created({ reportCode: code, message: RECEIVED })
}
const RECEIVED = 'Report received'

// ---- Form 1: by order (ĐX-6, ĐX-7)

const ORDER_FIELDS = ['type', 'description', 'contactName', 'contactPhone', 'contactEmail', 'bankName', 'bankAccountNumber', 'bankAccountHolder', 'consent', 'website'] as const
const ACCOUNT = /^\d{6,20}$/
const openReportOf = (store: MockStore, orderId: string) => store.customerReports.find(report => report.orderId === orderId && OPEN.includes(report.status))

function orderFormInfo(ctx: HandlerContext): Reply {
  limit(ctx.store.formRequestLog, ctx.now, MINUTE, REPORT_LIMITS.formPerMinute)
  const order = orderOfToken(ctx.store, decode(ctx.params.token), ctx.now)
  const machine = ctx.store.machines.find(candidate => candidate.id === order.machineId)
  return ok({
    kind: 'ORDER', machineCode: machine?.code ?? order.machineCode, machineName: machine?.name ?? null,
    order: {
      orderCode: order.orderCode, status: order.status, createdAt: order.createdAt, totalAmount: order.totalAmount,
      items: order.items.map(line => ({ productName: line.productName ?? '', quantity: line.quantity })),
    },
    expiresAt: orderReportExpiry(order), types: [...ORDER_TYPES], maxPhotos: REPORT_LIMITS.maxPhotos, maxPhotoBytes: REPORT_LIMITS.maxPhotoBytes,
    openReportCode: openReportOf(ctx.store, order.id)?.code ?? null,
  })
}

/** Photo parts checked as the machine form does (count, size, JPEG/PNG by content, 4000 px). */
function readPhotos(form: Form, rawPhotos: unknown[], required: string | null): MockReportPhoto[] {
  const photos: MockReportPhoto[] = []
  if (required && !rawPhotos.length) form.reject('photos', required)
  else if (rawPhotos.length > REPORT_LIMITS.maxPhotos) form.reject('photos', `at most ${REPORT_LIMITS.maxPhotos} photos`)
  else rawPhotos.forEach((photo, index) => {
    if (!isFile(photo) || !photo.bytes) { form.reject(`photos[${index}]`, 'must be a file'); return }
    const kind = photoKind(photo.bytes)
    if (photo.size > REPORT_LIMITS.maxPhotoBytes) form.reject(`photos[${index}]`, 'larger than 2 MB')
    else if (!kind) form.reject(`photos[${index}]`, 'must be a JPEG or PNG image')
    else {
      const size = photoSize(photo.bytes)
      if (!size) form.reject(`photos[${index}]`, 'unreadable image')
      else if (size.width > REPORT_LIMITS.maxPixels || size.height > REPORT_LIMITS.maxPixels) form.reject(`photos[${index}]`, 'at most 4000 x 4000 pixels')
      else photos.push({ id: newId(), contentType: kind, sizeBytes: photo.size, bytes: photo.bytes })
    }
  })
  return photos
}

/** The batch of the bowl the order delivered (allocation DISPENSED), for WRONG_ITEM / SPOILED_FRUIT of a COMPLETED order. */
const soldBatchCode = (order: MockOrder) => order.status === 'COMPLETED' || order.status === 'REFUNDED'
  ? order.items.flatMap(line => line.allocations).find(allocation => allocation.status === 'DISPENSED')?.batchCode ?? null : null

/** ĐX-7: 2 spoiled-fruit reports of one batch within 24 hours stop selling it and tell the admins. */
export const AUTO_BLOCK = { reports: 2, windowMs: DAY } as const
function autoBlockBatch(store: MockStore, report: MockCustomerReport, now: number) {
  if (report.type !== 'SPOILED_FRUIT' || !report.batchCode) return
  const recent = store.customerReports.filter(other => other.type === 'SPOILED_FRUIT' && other.batchCode === report.batchCode && Date.parse(other.createdAt) > now - AUTO_BLOCK.windowMs)
  const batch = store.batches.find(candidate => candidate.batchCode === report.batchCode)
  if (!batch || batch.saleBlocked || recent.length < AUTO_BLOCK.reports) return
  Object.assign(batch, { saleBlocked: true, saleBlockedAt: iso(now), saleBlockReason: `${recent.length} phản ánh trái cây hư trong 24 giờ` })
  notify(store, adminIds(store), {
    type: 'CUSTOMER_REPORT', targetType: 'CUSTOMER_REPORT', targetId: report.id, machineId: report.machineId, alertId: null, workOrderId: null,
    title: `Lô ${batch.batchCode} tự tạm ngừng bán`, message: `${recent.length} phản ánh trái cây hư trong 24 giờ. Kiểm tra lô và lấy hộp ra khỏi máy.`, severity: 'CRITICAL',
  }, now)
}

function orderSubmit(ctx: HandlerContext): Reply {
  const { store, now } = ctx
  limit(store.reportRequestLog, now, MINUTE, REPORT_LIMITS.perMinute)
  const order = orderOfToken(store, decode(ctx.params.token), now)
  limit((store.machineReportLog[order.machineId] ??= []), now, HOUR, REPORT_LIMITS.perMachineHour)

  const parts = (ctx.body && typeof ctx.body === 'object' ? ctx.body : {}) as Record<string, unknown>
  const rawPhotos = parts.photos === undefined ? [] : Array.isArray(parts.photos) ? parts.photos : [parts.photos]
  if (rawPhotos.reduce((sum: number, photo) => sum + (isFile(photo) ? photo.size : 0), 0) > REPORT_LIMITS.maxRequestBytes) throw new MockHttpError(413, 'Request too large')
  const unknownParts = Object.keys(parts).filter(name => name !== 'report' && name !== 'photos')
  if (unknownParts.length) throw new MockHttpError(400, 'Validation Failed', Object.fromEntries(unknownParts.map(name => [name, 'Unknown part'])))
  const body = readReportPart(parts.report)
  const form = new Form(body, ORDER_FIELDS)
  if (typeof body.website === 'string' && body.website.trim()) return created({ reportCode: `RPT-${vietnamDate(now).replaceAll('-', '')}-${code4()}`, message: RECEIVED })
  // Each form takes only its own types (400 otherwise).
  const type = form.oneOf('type', ORDER_TYPES)
  const description = typeof body.description === 'string' ? clean(body.description) : ''
  if (!description) form.reject('description', 'must not be blank')
  else if (description.length > 1000) form.reject('description', 'size must be between 1 and 1000')
  const contactName = form.text('contactName', 100)
  const contactPhone = form.text('contactPhone', 20)
  if (contactPhone && !PHONE.test(contactPhone)) form.reject('contactPhone', 'must match ^(0|\\+84)[0-9]{9,10}$')
  const emailRaw = form.optionalText('contactEmail', 254)
  const contactEmail = emailRaw ? emailRaw.toLowerCase() : null
  if (contactEmail && !EMAIL.test(contactEmail)) form.reject('contactEmail', 'must be a well-formed email address')
  const bankName = form.text('bankName', 100)
  const bankAccountNumber = form.text('bankAccountNumber', 20)
  if (bankAccountNumber && !ACCOUNT.test(bankAccountNumber)) form.reject('bankAccountNumber', 'must be 6 to 20 digits')
  const bankAccountHolder = form.text('bankAccountHolder', 100)
  if (body.consent !== true) form.reject('consent', 'must be true')
  const needsPhoto = type === 'WRONG_ITEM' || type === 'SPOILED_FRUIT'
  const photos = readPhotos(form, rawPhotos, needsPhoto ? `PHOTO_REQUIRED: a photo is required for ${type}` : null)
  form.done()

  // One open report per order: a new submission is added to it (photos, details), same code.
  const open = openReportOf(store, order.id)
  if (open) {
    open.photos.push(...photos.slice(0, Math.max(0, REPORT_LIMITS.maxPhotos * 2 - open.photos.length)))
    open.description = [open.description, `[${iso(now)}] ${TYPE_WORDS[type]}: ${description}`].filter(Boolean).join('\n---\n')
    Object.assign(open, { bankName, bankAccountNumber, bankAccountHolder, contactName, contactPhone, contactEmail: contactEmail ?? open.contactEmail, updatedAt: iso(now) })
    return created({ reportCode: open.code, message: RECEIVED, appended: true })
  }
  const day = vietnamDate(now).replaceAll('-', '')
  let code = `RPT-${day}-${code4()}`
  while (store.customerReports.some(report => report.code === code)) code = `RPT-${day}-${code4()}`
  const at = iso(now)
  const report: MockCustomerReport = {
    id: newId(), code, machineId: order.machineId, type, status: 'NEW', verdict: verdictOf(store, order), description, orderCodeInput: null, orderId: order.id,
    batchCode: type === 'PAID_NOT_RECEIVED' ? null : soldBatchCode(order),
    contactName, contactPhone, contactEmail, bankName, bankAccountNumber, bankAccountHolder,
    photos, workOrderId: null, resolution: null, resolutionNote: null, resolvedById: null, resolvedAt: null, createdAt: at, updatedAt: at,
  }
  store.customerReports.push(report)
  attachWorkOrder(store, report, now)
  notifyCustomerReport(store, report, now)
  autoBlockBatch(store, report, now)
  return created({ reportCode: code, message: RECEIVED })
}

// ---- kiosk link and token rotation

function kioskLink(ctx: HandlerContext): Reply {
  // Đợt 3 (ĐX-6): with orderId, the order's own link (Form 1) when the order is this machine's.
  const orderId = (ctx.query.get('orderId') ?? '').trim().toLowerCase()
  const ownOrder = orderId ? ctx.store.orders.find(order => order.id === orderId && order.machineId === ctx.machineId) : undefined
  if (ownOrder) return ok({ machineId: ctx.machineId, url: orderReportUrl(ctx.store, ownOrder), kind: 'ORDER', expiresAt: orderReportExpiry(ownOrder) })
  const orderCode = (ctx.query.get('orderCode') ?? '').trim().toUpperCase()
  const own = orderCode && ctx.store.orders.some(order => order.orderCode === orderCode && order.machineId === ctx.machineId)
  return ok({ machineId: ctx.machineId, url: reportUrl(ctx.store, ctx.machineId, own ? orderCode : null), kind: 'MACHINE' })
}

function rotate(ctx: HandlerContext): Reply {
  const id = decode(ctx.params.id)
  if (!UUID.test(id)) throw new MockHttpError(400, 'Invalid request parameter', { id: 'Must be a valid UUID' })
  const machine = ctx.store.machines.find(candidate => candidate.id === id)
  if (!machine) throw notFound('Machine not found')
  ctx.store.reportTokens[machine.id!] = newToken()
  const link: S['ReportLinkResponse'] = { machineId: machine.id, url: reportUrl(ctx.store, machine.id!) }
  return ok(link)
}

// ---- management

/** Without CUSTOMER_REPORT_MANAGE only the reports of work orders assigned to the caller. */
function visible(ctx: HandlerContext, report: MockCustomerReport): boolean {
  if (has(ctx, 'CUSTOMER_REPORT_MANAGE')) return true
  const order = ctx.store.workOrders.find(candidate => candidate.id === report.workOrderId)
  return !!order && order.assigneeId === ctx.user!.id
}
function findReport(ctx: HandlerContext): MockCustomerReport {
  const id = decode(ctx.params.id)
  if (!UUID.test(id)) throw new MockHttpError(400, 'Invalid request parameter', { id: 'Must be a valid UUID' })
  const report = ctx.store.customerReports.find(candidate => candidate.id === id)
  if (!report || !visible(ctx, report)) throw notFound('Customer report not found')
  return report
}

function workOrderRef(store: MockStore, report: MockCustomerReport): S['ReportWorkOrderResponse'] | undefined {
  const order = store.workOrders.find(candidate => candidate.id === report.workOrderId)
  return order ? { id: order.id, code: order.code, status: order.status as NonNullable<S['ReportWorkOrderResponse']['status']> } : undefined
}

function summaryView(store: MockStore, report: MockCustomerReport): Omit<S['CustomerReportSummaryResponse'], 'type' | 'resolution'> & { type?: ReportType; resolution?: ReportResolution } {
  const machine = store.machines.find(candidate => candidate.id === report.machineId)
  const order = store.orders.find(candidate => candidate.id === report.orderId)
  return {
    id: report.id, code: report.code, type: report.type, status: report.status, verdict: report.verdict, machineId: report.machineId, machineCode: machine?.code,
    orderCode: order?.orderCode ?? report.orderCodeInput ?? undefined, orderId: order?.id, contact: contactView(report, false), workOrder: workOrderRef(store, report),
    resolution: report.resolution ?? undefined, createdAt: report.createdAt, resolvedAt: report.resolvedAt ?? undefined, version: report.version ?? 0,
  }
}

/** "•••• 6789": the last 4 digits only. */
export const maskAccount = (number: string) => `•••• ${number.slice(-4)}`
/** The paying payment to refund from the report: SUCCESS, order finished (failed or delivered), report open. */
function refundable(store: MockStore, report: MockCustomerReport): { refundablePaymentId: string | null; refundedAmount: number | null } {
  const order = store.orders.find(candidate => candidate.id === report.orderId)
  const payment = order ? payingPaymentOf(store, order.id) : undefined
  const ok = !!order && !!payment && payment.status === 'SUCCESS' && OPEN.includes(report.status) && (order.status === 'COMPLETED' || order.status === 'DISPENSE_FAILED')
  return { refundablePaymentId: ok ? payment!.id : null, refundedAmount: payment?.amount ?? null }
}
/** Refund reason of a confirmed report: the report type for a delivered order, DISPENSE_FAILED for a failed one. */
function reasonOfReport(report: MockCustomerReport, order: MockOrder): Reason {
  if (order.status === 'DISPENSE_FAILED') return 'DISPENSE_FAILED'
  if (report.type === 'SPOILED_FRUIT' || report.type === 'WRONG_ITEM' || report.type === 'PRODUCT_QUALITY') return report.type
  return 'OTHER'
}

function confirmRefund(ctx: HandlerContext): Reply {
  const form = new Form(ctx.body, ['transferReference', 'note', 'version'])
  const transferReference = form.text('transferReference', 64)
  if (transferReference && !/^[A-Za-z0-9._/-]{4,64}$/.test(transferReference)) form.reject('transferReference', 'must match "^[A-Za-z0-9._/-]{4,64}$"')
  const note = form.optionalText('note', 500)
  form.done()
  const report = findReport(ctx)
  checkOptionalVersion(ctx.body, report, `report ${report.code}`)
  if (!OPEN.includes(report.status)) throw conflict('REPORT_ALREADY_CLOSED: the report is already closed')
  bumpVersion(report)
  const order = ctx.store.orders.find(candidate => candidate.id === report.orderId)
  if (!order) throw conflict('REPORT_HAS_NO_ORDER: the report is not linked to an order')
  const payment = payingPaymentOf(ctx.store, order.id)
  if (!payment) throw conflict('PAYMENT_NOT_REFUNDABLE: the order has no payment')
  const reason = reasonOfReport(report, order)
  applyRefund(ctx, payment, order, { reason, transferReference, note: note ?? (reason === 'OTHER' ? `Customer report ${report.code}` : null) },
    ctx.store.workOrders.find(candidate => candidate.id === report.workOrderId && candidate.type === 'INCIDENT' && candidate.status !== 'CANCELLED'))
  return ok(detailView(ctx, report))
}

/** ĐX-7 "Kiểm tra lô": the batch off sale, one INCIDENT work order per machine still holding its bowls. */
function checkBatch(ctx: HandlerContext): Reply {
  const { store, now } = ctx
  const form = new Form(ctx.body, ['reason', 'version'])
  const reason = form.text('reason', 255)
  form.done()
  const report = findReport(ctx)
  checkOptionalVersion(ctx.body, report, `report ${report.code}`)
  const batch = report.batchCode ? store.batches.find(candidate => candidate.batchCode === report.batchCode) : undefined
  if (!batch) throw conflict('REPORT_HAS_NO_BATCH: the report has no batch to check')
  if (batch.saleBlocked) throw conflict('BATCH_ALREADY_BLOCKED: the batch is already off sale')
  Object.assign(batch, { saleBlocked: true, saleBlockedAt: iso(now), saleBlockReason: reason })
  const present = store.items.filter(item => item.batchId === batch.id && ['AVAILABLE', 'RESERVED', 'EXPIRED', 'DISPENSE_FAILED'].includes(item.status))
  const machines = [...new Set(present.map(item => item.machineId))]
  const workOrders = machines.map(machineId => {
    const machine = store.machines.find(candidate => candidate.id === machineId)
    const bowls = present.filter(item => item.machineId === machineId).length
    const order = createWorkOrder(store, {
      type: 'INCIDENT', source: 'CUSTOMER_REPORT', machineId, title: `[${report.code}] Lấy ${bowls} hộp lô ${batch.batchCode}`, priority: 'HIGH', dueAt: iso(now + DAY), createdById: ctx.user!.id,
      description: `Lô ${batch.batchCode} tạm ngừng bán (phản ánh trái cây hư). "Mở tất cả", lấy hết hộp của lô (lý do Hỏng), "Đóng tất cả", rồi check-out.`, linkedReports: [linkedView(report)],
    }, now)
    const slotCodes = [...new Set(present.filter(item => item.machineId === machineId).map(item => store.slots.find(slot => slot.id === item.slotId)?.slotCode).filter(code => code !== undefined) as string[])]
    return { id: order.id, code: order.code, machineId, machineCode: machine?.code ?? '', slotCodes, bowls }
  })
  return ok({ batch: { id: batch.id, batchCode: batch.batchCode, saleBlocked: true }, workOrders })
}

export function detailView(ctx: HandlerContext, report: MockCustomerReport): CustomerReportDetailV33 {
  const { store } = ctx
  const machine = store.machines.find(candidate => candidate.id === report.machineId)
  const order = store.orders.find(candidate => candidate.id === report.orderId)
  const batch = report.batchCode ? store.batches.find(candidate => candidate.batchCode === report.batchCode) : undefined
  const resolver = store.users.find(user => user.id === report.resolvedById)
  return {
    version: report.version ?? 0,
    id: report.id, code: report.code, type: wireType(report.type), status: report.status, verdict: report.verdict, machineId: report.machineId, machineCode: machine?.code, machineName: machine?.name,
    description: report.description ?? undefined, orderCodeInput: report.orderCodeInput ?? undefined,
    order: order ? { id: order.id, orderCode: order.orderCode, status: order.status } : undefined,
    batch: batch ? {
      id: batch.id, batchCode: batch.batchCode, productName: batch.productName, expiresAt: batch.expiresAt, saleBlocked: !!batch.saleBlocked,
      sameBatchReports: store.customerReports.filter(other => other.id !== report.id && other.batchCode === batch.batchCode && (other.type === 'SPOILED_FRUIT' || other.type === 'PRODUCT_QUALITY'))
        .sort((a, b) => b.createdAt.localeCompare(a.createdAt)).map(other => ({ id: other.id, code: other.code, createdAt: other.createdAt, status: other.status })),
    } : undefined,
    bankAccount: report.bankAccountNumber ? {
      bankName: report.bankName ?? '', accountHolder: report.bankAccountHolder ?? '', masked: !has(ctx, 'PAYMENT_REFUND'),
      accountNumber: has(ctx, 'PAYMENT_REFUND') ? report.bankAccountNumber : maskAccount(report.bankAccountNumber),
    } : null,
    ...refundable(store, report),
    contact: contactView(report, has(ctx, 'CUSTOMER_REPORT_MANAGE')),
    // BE-80-CORS: blob photos carry signed URLs (the mock has no blob storage: a data:image URL of the bytes stands in).
    photos: report.photos.map(photo => {
      const url = photo.legacy ? null : photoDataUrl(photo)
      return { id: photo.id, contentType: photo.contentType, sizeBytes: photo.sizeBytes, thumbnailUrl: url, url }
    }),
    workOrder: workOrderRef(store, report), resolution: (report.resolution ?? undefined) as never /* NOT_VALID (L1) is not in the schema yet */, resolutionNote: report.resolutionNote ?? undefined,
    resolvedBy: report.resolvedById ? { id: report.resolvedById, fullName: resolver?.fullName ?? '' } : undefined, resolvedAt: report.resolvedAt ?? undefined,
    createdAt: report.createdAt, updatedAt: report.updatedAt,
  }
}

function dateRange(query: URLSearchParams, errors: Record<string, string>): { from: number | null; to: number | null } {
  const read = (name: string) => {
    const value = query.get(name)
    if (!value) return null
    if (!isDateString(value)) { errors[name] = 'Must be a date (yyyy-MM-dd)'; return null }
    return value
  }
  const from = read('from'), to = read('to')
  if (from && to && to < from) errors.to = 'Must not be before from'
  return { from: from ? Date.parse(`${from}T00:00:00+07:00`) : null, to: to ? Date.parse(`${addDays(to, 1)}T00:00:00+07:00`) : null }
}

function list(ctx: HandlerContext): Reply {
  const { query, store } = ctx
  const errors: Record<string, string> = {}
  const check = (name: string, values: readonly string[]) => { const value = query.get(name); if (value && !values.includes(value)) errors[name] = `Must be one of: ${values.join(', ')}` }
  check('status', STATUSES); check('type', REPORT_TYPES); check('verdict', VERDICTS)
  check('resolution', ['REFUNDED', 'FIXED', 'NO_ACTION_NEEDED', 'SPAM', 'DUPLICATE', 'NOT_VALID', 'DELIVERED_MANUALLY'])
  const machineId = query.get('machineId')
  if (machineId && !UUID.test(machineId)) errors.machineId = 'Must be a valid UUID'
  const hasOrder = query.get('hasOrder')
  if (hasOrder && hasOrder !== 'true' && hasOrder !== 'false') errors.hasOrder = 'Must be true or false'
  const range = dateRange(query, errors)
  if (Object.keys(errors).length) throw new MockHttpError(400, 'Invalid request parameter', errors)
  const eq = (name: string, value: string | null) => !query.get(name) || query.get(name) === value
  const rows = store.customerReports.filter(report => visible(ctx, report) && eq('status', report.status) && eq('type', report.type) && eq('verdict', report.verdict) && eq('resolution', report.resolution ?? null)
    && eq('machineId', report.machineId) && (!hasOrder || (hasOrder === 'true') === !!report.orderId)
    && (range.from === null || Date.parse(report.createdAt) >= range.from) && (range.to === null || Date.parse(report.createdAt) < range.to))
    .sort((a, b) => b.createdAt.localeCompare(a.createdAt) || b.id.localeCompare(a.id))
    .map(report => summaryView(store, report))
  return ok(fixedPage(rows, query, { defaultSize: 20, maxSize: 100 }))
}

function photo(ctx: HandlerContext): Reply {
  const report = findReport(ctx)
  const found = report.photos.find(candidate => candidate.id === decode(ctx.params.photoId))
  if (!found) throw notFound('Photo not found')
  return { status: 200, data: null, raw: { body: found.bytes, headers: {
    'Content-Type': found.contentType, 'Content-Disposition': 'inline', 'X-Content-Type-Options': 'nosniff', 'Cache-Control': 'private, no-store',
  } } }
}

function decide(ctx: HandlerContext, allowed: readonly ReportResolution[], status: 'RESOLVED' | 'REJECTED'): Reply {
  const form = new Form(ctx.body, ['resolution', 'note', 'version'])
  const value = (ctx.body as Record<string, unknown>).resolution
  if (!(RESOLVE as readonly unknown[]).concat(REJECT).includes(value)) form.reject('resolution', `Must be one of: ${[...RESOLVE, ...REJECT].join(', ')}`)
  else if (!allowed.includes(value as ReportResolution)) form.reject('resolution', `Must be one of: ${allowed.join(', ')}`)
  const note = form.optionalText('note', 1000)
  if (status === 'REJECTED' && note === null) form.reject('note', 'note is required to reject a report')
  form.done()
  const report = findReport(ctx)
  checkOptionalVersion(ctx.body, report, `report ${report.code}`)
  if (!OPEN.includes(report.status)) throw conflict('REPORT_ALREADY_CLOSED: the report is already closed')
  // Issue #134 (X6c): a failed, paid, unrefunded order (bowl not handed over) closes only by recording the refund.
  const order = report.orderId ? ctx.store.orders.find(candidate => candidate.id === report.orderId) : undefined
  if (status === 'RESOLVED' && order?.status === 'DISPENSE_FAILED' && !order.deliveredManually
    && ctx.store.payments.some(payment => payment.orderId === order.id && payment.status === 'SUCCESS'))
    throw conflict(`REFUND_REQUIRED: the order failed to dispense and is paid; record the refund (POST /customer-reports/${report.id}/confirm-refund) to close the report`)
  bumpVersion(report)
  Object.assign(report, { status, resolution: value as ReportResolution, resolutionNote: note, resolvedById: ctx.user!.id, resolvedAt: iso(ctx.now), updatedAt: iso(ctx.now) })
  syncLinked(ctx.store, report)
  return ok(detailView(ctx, report))
}

export const customerReportRoutes: Route[] = [
  route('GET', '/public/report-forms/:token', 'public', formInfo),
  route('POST', '/public/report-forms/:token/reports', 'public', submit),
  route('GET', '/public/order-reports/:token', 'public', orderFormInfo),
  route('POST', '/public/order-reports/:token/reports', 'public', orderSubmit),
  route('GET', '/kiosk/incident-report-link', 'kiosk', kioskLink),
  route('POST', '/machines/:id/report-token/rotate', { permission: 'MACHINE_REPORT_LINK_MANAGE' }, rotate),
  route('GET', '/customer-reports', { permission: 'CUSTOMER_REPORT_READ' }, list),
  route('GET', '/customer-reports/:id', { permission: 'CUSTOMER_REPORT_READ' }, ctx => ok(detailView(ctx, findReport(ctx)))),
  route('GET', '/customer-reports/:id/photos/:photoId', { permission: 'CUSTOMER_REPORT_READ' }, photo),
  route('POST', '/customer-reports/:id/review', { permission: 'CUSTOMER_REPORT_MANAGE' }, ctx => {
    const report = findReport(ctx)
    if (!OPEN.includes(report.status)) throw conflict('REPORT_ALREADY_CLOSED: the report is already closed')
    if (report.status !== 'NEW') throw conflict('REPORT_NOT_NEW: only a NEW report can be taken into review')
    bumpVersion(report)
    Object.assign(report, { status: 'IN_REVIEW', updatedAt: iso(ctx.now) })
    syncLinked(ctx.store, report)
    return ok(detailView(ctx, report))
  }),
  route('POST', '/customer-reports/:id/resolve', { permission: 'CUSTOMER_REPORT_MANAGE' }, ctx => decide(ctx, RESOLVE, 'RESOLVED')),
  route('POST', '/customer-reports/:id/reject', { permission: 'CUSTOMER_REPORT_MANAGE' }, ctx => decide(ctx, REJECT, 'REJECTED')),
  route('POST', '/customer-reports/:id/confirm-refund', { permission: 'PAYMENT_REFUND' }, confirmRefund),
  route('POST', '/customer-reports/:id/check-batch', { permission: 'CUSTOMER_REPORT_MANAGE' }, checkBatch),
]
