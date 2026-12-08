// Mock of backend #82 (docs/work-order-evidence.md, api-contract/api.yaml): photos of a work order (attachments), its
// checklist, the evidence rules of the submission, the review screen, approve / reject, and the checklist template of a
// maintenance plan. Business 409s start with the backend's code, messages in English as the backend sends them.
// Photos are never deleted, only soft-deleted (they stop counting and stop being listed).
import { conflict, created, Form, MockHttpError, notFound, ok } from './http.ts'
import type { Reply } from './http.ts'
import type { HandlerContext, Route } from './handlers.ts'
import { permissionsOfUser } from './handlers.ts'
import { readImage } from './media.ts'
import type { MockStore, MockUser } from './seed.ts'
import type { MockPlan, MockWorkOrder, MockWorkOrderEvent } from './work-orders.ts'
import { applyDone, checkVersion, findExecutable, findWorkOrder, planView, recordEvent, workOrderCode, workOrderView } from './work-orders.ts'
import type { components } from '../schema'

type S = components['schemas']
export type EvidencePhase = NonNullable<S['WorkOrderAttachmentResponse']['phase']>
type Flag = NonNullable<S['WorkOrderAttachmentResponse']['flags']>[number]

export interface MockAttachment {
  id: string; workOrderId: string; phase: EvidencePhase; checklistItemId: string | null; caption: string | null
  uploadedById: string; uploadedAt: string; capturedAt: string | null; contentType: string; width: number; height: number
  flags: Flag[]; duplicateOf: S['DuplicateOf'] | null; hash: string; url: string; thumbnailUrl: string; deletedAt: string | null
}
export interface MockChecklistItem {
  id: string; workOrderId: string; position: number; label: string; required: boolean; photoRequired: boolean
  checked: boolean; checkedAt: string | null; checkedById: string | null; note: string | null
}
export interface MockPlanChecklistItem { id: string; planId: string; position: number; label: string; required: boolean; photoRequired: boolean }

export const EVIDENCE_PHASES: readonly EvidencePhase[] = ['AT_MACHINE', 'BEFORE', 'AFTER', 'CHECKLIST']
/** Defaults of the backend (WO_EVIDENCE_*): at-machine 1, BEFORE per type, AFTER 1, 15 photos, 30 uploads a minute. */
export const EVIDENCE_RULES = {
  atMachineMin: 1,
  beforeMin: { RESTOCK: 0, MAINTENANCE: 1, INCIDENT: 0 } as Record<MockWorkOrder['type'], number>,
  afterMin: { RESTOCK: 1, MAINTENANCE: 1, INCIDENT: 1 } as Record<MockWorkOrder['type'], number>,
  maxPhotos: 15, uploadsPerMinute: 30, captionMax: 300, checklistMax: 30, captureToleranceMs: 30 * 60_000,
} as const

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i
const iso = (ms: number) => new Date(ms).toISOString()
const newId = () => crypto.randomUUID()
const decode = (value: string) => decodeURIComponent(value)
const person = (store: MockStore, userId: string | null | undefined) => {
  if (!userId) return null
  const user = store.users.find(candidate => candidate.id === userId)
  return { id: userId, fullName: user?.fullName ?? '' }
}
const holds = (store: MockStore, userId: string | null, code: string) => {
  const user = store.users.find(candidate => candidate.id === userId)
  return !!user && permissionsOfUser(store, user).includes(code)
}
function route(method: string, template: string, policy: Route['policy'], handle: Route['handle']): Route {
  return { method, pattern: new RegExp(`^${template.replace(/:(\w+)/g, '(?<$1>[^/]+)')}/?$`), policy, handle }
}
function uuidOf(value: string, name: string): string {
  const text = decode(value)
  if (!UUID.test(text)) throw new MockHttpError(400, 'Invalid request parameter', { [name]: 'Must be a valid UUID' })
  return text
}
const notInProgress = (order: MockWorkOrder) => conflict(`WORK_ORDER_NOT_IN_PROGRESS: work order ${order.code} is ${order.status}`)

// ---- views

const liveAttachments = (store: MockStore, orderId: string) =>
  store.workOrderAttachments.filter(attachment => attachment.workOrderId === orderId && !attachment.deletedAt)
    .sort((a, b) => a.uploadedAt.localeCompare(b.uploadedAt) || a.id.localeCompare(b.id))

export function attachmentView(store: MockStore, attachment: MockAttachment): S['WorkOrderAttachmentResponse'] {
  return {
    id: attachment.id, workOrderId: attachment.workOrderId, phase: attachment.phase, checklistItemId: attachment.checklistItemId, caption: attachment.caption,
    uploadedBy: person(store, attachment.uploadedById) ?? undefined, uploadedAt: attachment.uploadedAt, capturedAt: attachment.capturedAt,
    contentType: attachment.contentType, width: attachment.width, height: attachment.height, flags: [...attachment.flags],
    ...(attachment.duplicateOf ? { duplicateOf: { ...attachment.duplicateOf } } : {}),
    url: attachment.url, thumbnailUrl: attachment.thumbnailUrl,
  }
}
const checklistOf = (store: MockStore, orderId: string) =>
  store.workOrderChecklist.filter(item => item.workOrderId === orderId).sort((a, b) => a.position - b.position)

function checklistItemView(store: MockStore, item: MockChecklistItem): S['WorkOrderChecklistItemResponse'] {
  return {
    id: item.id, position: item.position, label: item.label, required: item.required, photoRequired: item.photoRequired, checked: item.checked,
    checkedAt: item.checkedAt, checkedBy: person(store, item.checkedById) ?? undefined, note: item.note,
    photoCount: liveAttachments(store, item.workOrderId).filter(attachment => attachment.phase === 'CHECKLIST' && attachment.checklistItemId === item.id).length,
  }
}
/** The #82 fields of WorkOrderResponse (workOrderView spreads them in). */
export function reviewFields(store: MockStore, order: MockWorkOrder) {
  return {
    submittedAt: order.submittedAt ?? null, submittedBy: person(store, order.submittedById), reviewedAt: order.reviewedAt ?? null,
    reviewedBy: person(store, order.reviewedById), reviewNote: order.reviewNote ?? null, rejectionCount: order.rejectionCount ?? 0,
    checklist: checklistOf(store, order.id).map(item => checklistItemView(store, item)),
  }
}
export const planChecklistView = (store: MockStore, planId: string): S['PlanChecklistItemResponse'][] =>
  store.planChecklist.filter(item => item.planId === planId).sort((a, b) => a.position - b.position)
    .map(({ id, position, label, required, photoRequired }) => ({ id, position, label, required, photoRequired }))

/** A generated work order of a plan gets a copy of the plan's template (work-orders.ts `generate`). */
export function copyPlanChecklist(store: MockStore, planId: string, orderId: string) {
  for (const item of store.planChecklist.filter(candidate => candidate.planId === planId).sort((a, b) => a.position - b.position)) {
    store.workOrderChecklist.push({ id: newId(), workOrderId: orderId, position: item.position, label: item.label, required: item.required, photoRequired: item.photoRequired, checked: false, checkedAt: null, checkedById: null, note: null })
  }
}

// ---- rules of the submission

/** Start of the current attempt: the (re)start after the last rejection, else the first start. */
const attemptStart = (order: MockWorkOrder) => order.attemptStartedAt ?? order.startedAt
/** Evidence rules not met now (code → what is missing), as EvidenceRules lists them; empty when a submit would pass. */
export function evidenceMissing(store: MockStore, order: MockWorkOrder): Record<string, string> {
  const live = liveAttachments(store, order.id)
  const count = (phase: EvidencePhase) => live.filter(attachment => attachment.phase === phase).length
  const since = attemptStart(order)
  const missing: Record<string, string> = {}
  const atMachine = live.filter(attachment => attachment.phase === 'AT_MACHINE' && attachment.uploadedById === order.assigneeId && (!since || attachment.uploadedAt >= since)).length
  if (atMachine < EVIDENCE_RULES.atMachineMin) missing.AT_MACHINE_PHOTO_REQUIRED = `at least ${EVIDENCE_RULES.atMachineMin} AT_MACHINE photo(s) of the machine taken by the assignee after the start; has ${atMachine}`
  const before = count('BEFORE'), beforeMin = EVIDENCE_RULES.beforeMin[order.type]
  if (before < beforeMin) missing.BEFORE_PHOTO_REQUIRED = `at least ${beforeMin} BEFORE photo(s) for ${order.type}; has ${before}`
  const after = count('AFTER'), afterMin = EVIDENCE_RULES.afterMin[order.type]
  if (after < afterMin) missing.AFTER_PHOTO_REQUIRED = `at least ${afterMin} AFTER photo(s) for ${order.type}; has ${after}`
  const items = checklistOf(store, order.id)
  const unchecked = items.filter(item => item.required && !item.checked).map(item => item.label)
  if (unchecked.length) missing.CHECKLIST_INCOMPLETE = `required checklist items not checked: [${unchecked.join(', ')}]`
  const withoutPhoto = items.filter(item => item.photoRequired && !live.some(attachment => attachment.phase === 'CHECKLIST' && attachment.checklistItemId === item.id)).map(item => item.label)
  if (withoutPhoto.length) missing.CHECKLIST_PHOTO_REQUIRED = `checklist items without their CHECKLIST photo: [${withoutPhoto.join(', ')}]`
  return missing
}
/** 409 EVIDENCE_INCOMPLETE listing every missing item (message and fieldErrors), thrown by POST /complete. */
export function requireEvidence(store: MockStore, order: MockWorkOrder) {
  const missing = evidenceMissing(store, order)
  if (Object.keys(missing).length) throw new MockHttpError(409, `EVIDENCE_INCOMPLETE: ${Object.values(missing).join('; ')}`, missing)
}
/**
 * After the checks of POST /complete pass: PENDING_REVIEW and the reviewers are told; an assignee holding
 * WORK_ORDER_REVIEW (Admin on their own work) goes straight to DONE (APPROVED with selfApproved). completedBy = submitter.
 */
export function submitOrder(ctx: HandlerContext, order: MockWorkOrder, note: string, resolveLinkedAlerts: boolean): Reply {
  const { store, now } = ctx
  const before = order.status
  Object.assign(order, { submittedAt: iso(now), submittedById: ctx.user!.id, completedById: ctx.user!.id, resultNote: note, resolveLinkedAlerts })
  if (order.assigneeId && holds(store, order.assigneeId, 'WORK_ORDER_REVIEW')) {
    Object.assign(order, { status: 'DONE', completedAt: iso(now), reviewedAt: iso(now), reviewedById: ctx.user!.id, reviewNote: null })
    order.version += 1
    order.updatedAt = iso(now)
    recordEvent(store, order, 'APPROVED', ctx.user!.id, now, { before, note, details: { selfApproved: true } })
    applyDone(ctx, order)
  } else {
    order.status = 'PENDING_REVIEW'
    order.version += 1
    order.updatedAt = iso(now)
    recordEvent(store, order, 'SUBMITTED', ctx.user!.id, now, { before, note })
  }
  return ok(workOrderView(store, order, now))
}

// ---- review

function reviewOf(store: MockStore, order: MockWorkOrder, now: number): S['WorkOrderReviewResponse'] {
  const live = liveAttachments(store, order.id).map(attachment => ({ attachment, view: attachmentView(store, attachment) }))
  const group = (phase: EvidencePhase) => live.filter(row => row.attachment.phase === phase).map(row => row.view)
  const from = order.startedAt, to = order.status === 'IN_PROGRESS' ? null : order.submittedAt ?? null
  const within = (at: string | null | undefined) => !!from && !!at && at >= from && (!to || at <= to)
  const commands = store.maintenanceCommands.filter(command => command.machineId === order.machineId && within(command.createdAt)).slice(0, 200)
  const events = store.machineEvents.filter(event => event.machineId === order.machineId && within(event.createdAt)).slice(0, 200)
  return {
    workOrder: workOrderView(store, order, now) as S['WorkOrderResponse'],
    checklist: checklistOf(store, order.id).map(item => ({
      item: checklistItemView(store, item),
      photos: live.filter(row => row.attachment.phase === 'CHECKLIST' && row.attachment.checklistItemId === item.id).map(row => row.view),
    })),
    attachments: { atMachine: group('AT_MACHINE'), before: group('BEFORE'), after: group('AFTER'), checklist: group('CHECKLIST') },
    missingEvidence: evidenceMissing(store, order),
    machineActivity: {
      from, to,
      maintenanceCommands: commands.map(command => ({
        id: command.id, commandCode: command.commandCode, operation: command.operation, status: command.status,
        slotCode: store.slots.find(slot => slot.id === command.slotId)?.slotCode ?? null, reason: command.reason, removedCount: command.removedCount,
        createdAt: command.createdAt, finishedAt: command.finishedAt,
      })),
      machineEvents: events.map(event => ({ eventType: event.eventType, createdAt: event.createdAt })),
    },
    previousRejections: store.workOrderEvents.filter(event => event.workOrderId === order.id && event.type === 'REJECTED')
      .sort((a, b) => a.createdAt.localeCompare(b.createdAt))
      .map(event => ({ reviewer: event.actor, reason: event.note ?? '', rejectedAt: event.createdAt })),
  }
}

function findPending(ctx: HandlerContext, version: number): MockWorkOrder {
  const order = findWorkOrder(ctx)
  if (order.status !== 'PENDING_REVIEW') throw conflict(`INVALID_WORK_ORDER_TRANSITION: work order ${order.code} is ${order.status}, not PENDING_REVIEW`)
  checkVersion(order, version)
  return order
}

// ---- checklist bodies

function checklistItems(form: Form, data: Record<string, unknown>): Omit<MockPlanChecklistItem, 'id' | 'planId'>[] {
  const raw = data.items
  if (!Array.isArray(raw)) { form.reject('items', 'must not be null'); return [] }
  if (raw.length > EVIDENCE_RULES.checklistMax) { form.reject('items', `size must be between 0 and ${EVIDENCE_RULES.checklistMax}`); return [] }
  return raw.map((entry, index) => {
    const item = entry && typeof entry === 'object' && !Array.isArray(entry) ? entry as Record<string, unknown> : {}
    for (const key of Object.keys(item)) if (!['label', 'required', 'photoRequired'].includes(key)) form.reject(`items[${index}].${key}`, 'Unknown field')
    const label = typeof item.label === 'string' ? item.label.trim() : ''
    if (!label) form.reject(`items[${index}].label`, 'must not be blank')
    else if (label.length > 200) form.reject(`items[${index}].label`, 'size must be between 0 and 200')
    for (const flag of ['required', 'photoRequired'] as const) {
      if (item[flag] !== undefined && item[flag] !== null && typeof item[flag] !== 'boolean') form.reject(`items[${index}].${flag}`, 'Must be a boolean')
    }
    return { position: index + 1, label, required: item.required !== false, photoRequired: item.photoRequired === true }
  })
}

function uploadsAllowed(ctx: HandlerContext) {
  const log = (ctx.store.evidenceUploadLog[ctx.user!.id] ??= [])
  const recent = log.filter(at => ctx.now - at < 60_000)
  ctx.store.evidenceUploadLog[ctx.user!.id] = recent
  if (recent.length >= EVIDENCE_RULES.uploadsPerMinute) {
    const retry = Math.max(1, Math.ceil((recent[0] + 60_000 - ctx.now) / 1000))
    throw new MockHttpError(429, 'Too many uploads, try again later', undefined, { 'Retry-After': String(retry) })
  }
  recent.push(ctx.now)
}

export const workOrderEvidenceRoutes: Route[] = [
  route('GET', '/work-orders/:id/attachments', { permission: 'WORK_ORDER_READ_ASSIGNED' }, ctx => {
    const order = findWorkOrder(ctx)
    return ok(liveAttachments(ctx.store, order.id).map(attachment => attachmentView(ctx.store, attachment)))
  }),
  route('POST', '/work-orders/:id/attachments', { permission: 'WORK_ORDER_EXECUTE' }, ctx => {
    const { store, now, query } = ctx
    const errors: Record<string, string> = {}
    const phase = query.get('phase') as EvidencePhase | null
    if (!phase || !EVIDENCE_PHASES.includes(phase)) errors.phase = `Must be one of: ${EVIDENCE_PHASES.join(', ')}`
    const itemId = query.get('checklistItemId') || null
    if (itemId && !UUID.test(itemId)) errors.checklistItemId = 'Must be a valid UUID'
    else if (phase === 'CHECKLIST' && !itemId) errors.checklistItemId = 'Required for phase CHECKLIST'
    else if (phase && phase !== 'CHECKLIST' && itemId) errors.checklistItemId = 'Only for phase CHECKLIST'
    const caption = query.get('caption')?.trim() || null
    if (caption && caption.length > EVIDENCE_RULES.captionMax) errors.caption = `size must be between 0 and ${EVIDENCE_RULES.captionMax}`
    if (Object.keys(errors).length) throw new MockHttpError(400, 'Validation Failed', errors)
    const order = findExecutable(ctx)
    if (itemId && !store.workOrderChecklist.some(item => item.id === itemId && item.workOrderId === order.id)) throw notFound('Checklist item not found')
    if (order.status !== 'IN_PROGRESS') throw notInProgress(order)
    const image = readImage(ctx.body)
    if (liveAttachments(store, order.id).length >= EVIDENCE_RULES.maxPhotos) throw conflict(`EVIDENCE_LIMIT_REACHED: work order ${order.code} already has ${EVIDENCE_RULES.maxPhotos} photos`)
    uploadsAllowed(ctx)
    const same = store.workOrderAttachments.find(other => other.hash === image.hash && other.workOrderId !== order.id && !other.deletedAt)
    const sameOrder = same && store.workOrders.find(candidate => candidate.id === same.workOrderId)
    const attachment: MockAttachment = {
      id: newId(), workOrderId: order.id, phase: phase!, checklistItemId: itemId, caption, uploadedById: ctx.user!.id, uploadedAt: iso(now),
      // The mock cannot read EXIF: the capture time is taken as the upload time (no CAPTURE_TIME_* flag).
      capturedAt: iso(now), contentType: 'image/jpeg', width: image.width, height: image.height,
      flags: same ? ['DUPLICATE_PHOTO'] : [], duplicateOf: same ? { attachmentId: same.id, workOrderId: same.workOrderId, workOrderCode: sameOrder?.code } : null,
      hash: image.hash, url: image.dataUrl, thumbnailUrl: image.dataUrl, deletedAt: null,
    }
    store.workOrderAttachments.push(attachment)
    order.updatedAt = iso(now)
    recordEvent(store, order, 'ATTACHMENT_ADDED', ctx.user!.id, now, { before: order.status, details: { attachmentId: attachment.id, phase: attachment.phase } })
    return created(attachmentView(store, attachment))
  }),
  route('DELETE', '/work-orders/:id/attachments/:attachmentId', { permission: 'WORK_ORDER_EXECUTE' }, ctx => {
    const { store, now } = ctx
    const order = findWorkOrder(ctx)
    const attachmentId = uuidOf(ctx.params.attachmentId, 'attachmentId')
    const attachment = store.workOrderAttachments.find(candidate => candidate.id === attachmentId && candidate.workOrderId === order.id)
    if (!attachment) throw notFound('Attachment not found')
    if (attachment.uploadedById !== ctx.user!.id) throw new MockHttpError(403, 'Only the uploader can remove this photo')
    if (order.status !== 'IN_PROGRESS') throw notInProgress(order)
    if (!attachment.deletedAt) {
      attachment.deletedAt = iso(now)
      order.updatedAt = iso(now)
      recordEvent(store, order, 'ATTACHMENT_REMOVED', ctx.user!.id, now, { before: order.status, details: { attachmentId: attachment.id, phase: attachment.phase } })
    }
    return { status: 204, data: undefined }
  }),
  route('PUT', '/work-orders/:id/checklist', { permission: 'WORK_ORDER_MANAGE' }, ctx => {
    const { store, now } = ctx
    const form = new Form(ctx.body, ['version', 'items'])
    const version = form.integer('version', 0, Number.MAX_SAFE_INTEGER)
    const items = checklistItems(form, ctx.body as Record<string, unknown>)
    form.done()
    const order = findWorkOrder(ctx)
    if (order.status !== 'OPEN' && order.status !== 'ASSIGNED') throw conflict(`INVALID_WORK_ORDER_TRANSITION: cannot change the checklist of a work order that is ${order.status}`)
    checkVersion(order, version)
    store.workOrderChecklist = store.workOrderChecklist.filter(item => item.workOrderId !== order.id)
    for (const item of items) store.workOrderChecklist.push({ id: newId(), workOrderId: order.id, ...item, checked: false, checkedAt: null, checkedById: null, note: null })
    order.version += 1
    order.updatedAt = iso(now)
    recordEvent(store, order, 'UPDATED', ctx.user!.id, now, { before: order.status, details: { checklistItems: items.length } })
    return ok(workOrderView(store, order, now))
  }),
  route('POST', '/work-orders/:id/checklist/:itemId/check', { permission: 'WORK_ORDER_EXECUTE' }, ctx => {
    const { store, now } = ctx
    const form = new Form(ctx.body, ['checked', 'note'])
    const data = ctx.body as Record<string, unknown>
    if (typeof data.checked !== 'boolean') form.reject('checked', 'must not be null')
    const note = form.optionalText('note', 500)
    form.done()
    const order = findExecutable(ctx)
    const itemId = uuidOf(ctx.params.itemId, 'itemId')
    const item = store.workOrderChecklist.find(candidate => candidate.id === itemId && candidate.workOrderId === order.id)
    if (!item) throw notFound('Checklist item not found')
    if (order.status !== 'IN_PROGRESS') throw notInProgress(order)
    const checked = data.checked as boolean
    Object.assign(item, checked ? { checked, checkedAt: iso(now), checkedById: ctx.user!.id, note } : { checked, checkedAt: null, checkedById: null, note })
    order.updatedAt = iso(now)
    recordEvent(store, order, checked ? 'CHECKLIST_CHECKED' : 'CHECKLIST_UNCHECKED', ctx.user!.id, now, { before: order.status, note, details: { itemId: item.id, label: item.label } })
    return ok(workOrderView(store, order, now))
  }),
  route('GET', '/work-orders/:id/review', { permission: 'WORK_ORDER_REVIEW' }, ctx => ok(reviewOf(ctx.store, findWorkOrder(ctx), ctx.now))),
  route('POST', '/work-orders/:id/approve', { permission: 'WORK_ORDER_REVIEW' }, ctx => {
    const { store, now } = ctx
    const form = new Form(ctx.body, ['version', 'note'])
    const version = form.integer('version', 0, Number.MAX_SAFE_INTEGER)
    const note = form.optionalText('note', 1000)
    form.done()
    const order = findPending(ctx, version)
    Object.assign(order, { status: 'DONE', completedAt: iso(now), reviewedAt: iso(now), reviewedById: ctx.user!.id, reviewNote: note })
    order.version += 1
    order.updatedAt = iso(now)
    recordEvent(store, order, 'APPROVED', ctx.user!.id, now, { before: 'PENDING_REVIEW', note, details: { selfApproved: false } })
    applyDone(ctx, order)
    return ok(workOrderView(store, order, now))
  }),
  route('POST', '/work-orders/:id/reject', { permission: 'WORK_ORDER_REVIEW' }, ctx => {
    const { store, now } = ctx
    const form = new Form(ctx.body, ['version', 'reason'])
    const version = form.integer('version', 0, Number.MAX_SAFE_INTEGER)
    const reason = form.text('reason', 1000)
    form.done()
    const order = findPending(ctx, version)
    Object.assign(order, {
      status: 'IN_PROGRESS', reviewedAt: iso(now), reviewedById: ctx.user!.id, reviewNote: reason,
      rejectionCount: (order.rejectionCount ?? 0) + 1, attemptStartedAt: iso(now),
    })
    order.version += 1
    order.updatedAt = iso(now)
    recordEvent(store, order, 'REJECTED', ctx.user!.id, now, { before: 'PENDING_REVIEW', note: reason })
    return ok(workOrderView(store, order, now))
  }),
  route('PUT', '/maintenance-plans/:id/checklist', { permission: 'MAINTENANCE_PLAN_MANAGE' }, ctx => {
    const { store, now } = ctx
    const form = new Form(ctx.body, ['items'])
    const items = checklistItems(form, ctx.body as Record<string, unknown>)
    form.done()
    const planId = uuidOf(ctx.params.id, 'id')
    const plan = store.maintenancePlans.find(candidate => candidate.id === planId)
    if (!plan) throw notFound('Maintenance plan not found')
    store.planChecklist = store.planChecklist.filter(item => item.planId !== plan.id)
    for (const item of items) store.planChecklist.push({ id: newId(), planId: plan.id, ...item })
    plan.updatedAt = iso(now)
    return ok(planView(store, plan, now))
  }),
]

// ---- seed

/** SVG placeholder photo (the mock has no camera roll): a coloured card with a label, as a data:image URL. */
export function placeholderPhoto(label: string, color: string): string {
  const svg = `<svg xmlns="http://www.w3.org/2000/svg" width="640" height="480" viewBox="0 0 640 480"><rect width="640" height="480" fill="${color}"/>`
    + `<text x="320" y="250" font-family="sans-serif" font-size="36" fill="#ffffff" text-anchor="middle">${label}</text></svg>`
  const bytes = new TextEncoder().encode(svg)
  let binary = ''
  for (const byte of bytes) binary += String.fromCharCode(byte)
  return `data:image/svg+xml;base64,${btoa(binary)}`
}

/**
 * Evidence seed (FE #82), added after seedWorkOrders / seedPlans:
 * 8. MAINTENANCE of DEV-MACHINE-02 by staff@freshvend.test, PENDING_REVIEW, with an at-machine, before, after (no capture
 *    time) and checklist photo and a 3-item checklist all ticked.
 * 9. MAINTENANCE of DEV-MACHINE-01 by staff@freshvend.test, rejected once (IN_PROGRESS, rejectionCount 1): its old
 *    at-machine photo no longer counts, its BEFORE photo duplicates the one of work order 8.
 * Plan 1 gets a 3-item checklist template (copied into the work orders it generates).
 */
export function seedEvidence(nowMs: number, store: Pick<MockStore, 'machines' | 'users' | 'workOrders' | 'workOrderEvents' | 'maintenancePlans'>) {
  const at = (offset: number) => iso(nowMs + offset)
  const HOUR = 3_600_000
  const id = (prefix: string, n: number) => `${prefix}-0000-0000-0000-${String(n).padStart(12, '0')}`
  const [m1, m2] = store.machines
  const [admin, staff] = store.users as MockUser[]
  const attachments: MockAttachment[] = []
  const checklist: MockChecklistItem[] = []
  const planChecklist: MockPlanChecklistItem[] = []
  const events: MockWorkOrderEvent[] = []
  const event = (order: MockWorkOrder, type: MockWorkOrderEvent['type'], actorId: string, when: number, before: MockWorkOrder['status'] | null, after: MockWorkOrder['status'], note: string | null = null, details: Record<string, unknown> | null = null) => {
    const user = store.users.find(candidate => candidate.id === actorId)
    events.push({ id: newId(), workOrderId: order.id, type, statusBefore: before, statusAfter: after, actor: user ? { id: user.id, fullName: user.fullName } : undefined, note, details, createdAt: at(when) })
  }
  const order = (n: number, machine: MockStore['machines'][number], fields: Partial<MockWorkOrder> & Pick<MockWorkOrder, 'title' | 'status'>, createdAgo: number): MockWorkOrder => {
    const orderId = id('61000000', n), createdAt = at(createdAgo)
    const row: MockWorkOrder = {
      id: orderId, code: workOrderCode(createdAt, orderId), type: 'MAINTENANCE', source: 'MANUAL', machineId: machine.id!, description: null, priority: 'NORMAL',
      assigneeId: staff.id, createdById: admin.id, dueAt: null, startedAt: null, completedAt: null, completedById: null, resultNote: null, cancelledAt: null,
      cancelledById: null, cancelReason: null, alertIds: [], linkedReports: [], maintenancePlanId: null, scheduledFor: null, version: 0, createdAt, updatedAt: createdAt, ...fields,
    }
    store.workOrders.push(row)
    event(row, 'CREATED', admin.id, createdAgo, null, 'OPEN')
    event(row, 'ASSIGNED', admin.id, createdAgo + 60_000, 'OPEN', 'ASSIGNED')
    return row
  }
  let photoNo = 0
  const photo = (row: MockWorkOrder, phase: EvidencePhase, when: number, label: string, color: string, extra: Partial<MockAttachment> = {}) => {
    const url = placeholderPhoto(label, color)
    const attachment: MockAttachment = {
      id: id('64000000', ++photoNo), workOrderId: row.id, phase, checklistItemId: null, caption: null, uploadedById: staff.id, uploadedAt: at(when), capturedAt: at(when - 60_000),
      contentType: 'image/jpeg', width: 1600, height: 1200, flags: [], duplicateOf: null, hash: `seed-${photoNo}`, url, thumbnailUrl: url, deletedAt: null, ...extra,
    }
    attachments.push(attachment)
    event(row, 'ATTACHMENT_ADDED', staff.id, when, 'IN_PROGRESS', 'IN_PROGRESS', null, { attachmentId: attachment.id, phase })
    return attachment
  }

  // 8: submitted, waiting for review.
  const wo8 = order(8, m2, { title: 'Vệ sinh dàn lạnh · máy DEV-MACHINE-02', description: 'Vệ sinh dàn lạnh, kiểm tra quạt và khay nước ngưng.', status: 'PENDING_REVIEW', priority: 'HIGH' }, -8 * HOUR)
  const started8 = -5 * HOUR, submitted8 = -HOUR
  event(wo8, 'STARTED', staff.id, started8, 'ASSIGNED', 'IN_PROGRESS')
  const items8 = ['Tắt nguồn máy nén trước khi vệ sinh', 'Vệ sinh dàn lạnh', 'Kiểm tra quạt dàn lạnh'].map((label, index): MockChecklistItem => ({
    id: id('65000000', index + 1), workOrderId: wo8.id, position: index + 1, label, required: true, photoRequired: index === 1,
    checked: true, checkedAt: at(started8 + (index + 1) * 30 * 60_000), checkedById: staff.id, note: index === 2 ? 'Quạt chạy êm' : null,
  }))
  checklist.push(...items8)
  const before8 = photo(wo8, 'AT_MACHINE', started8 + 5 * 60_000, 'Ảnh tại máy DEV-MACHINE-02', '#1d4ed8', { caption: 'Mặt trước máy, thấy nhãn mã máy' })
  void before8
  const before = photo(wo8, 'BEFORE', started8 + 10 * 60_000, 'Trước khi làm', '#92400e', { caption: 'Dàn lạnh bám bụi' })
  for (const item of items8) event(wo8, 'CHECKLIST_CHECKED', staff.id, Date.parse(item.checkedAt!) - nowMs, 'IN_PROGRESS', 'IN_PROGRESS', item.note, { itemId: item.id, label: item.label })
  photo(wo8, 'CHECKLIST', started8 + 60 * 60_000, 'Dàn lạnh sau vệ sinh', '#065f46', { checklistItemId: items8[1].id })
  photo(wo8, 'AFTER', submitted8 - 10 * 60_000, 'Sau khi làm', '#166534', { capturedAt: null, flags: ['CAPTURE_TIME_MISSING'], caption: 'Máy chạy lại bình thường' })
  Object.assign(wo8, {
    startedAt: at(started8), submittedAt: at(submitted8), submittedById: staff.id, completedById: staff.id, rejectionCount: 0,
    resultNote: 'Đã vệ sinh dàn lạnh và khay nước ngưng, quạt chạy êm, nhiệt độ về 4 °C sau 20 phút.', version: 3, updatedAt: at(submitted8),
  })
  event(wo8, 'SUBMITTED', staff.id, submitted8, 'IN_PROGRESS', 'PENDING_REVIEW', wo8.resultNote)

  // 9: rejected once, back to IN_PROGRESS; needs a new at-machine photo.
  const wo9 = order(9, m1, { title: 'Thay gioăng cửa · máy DEV-MACHINE-01', status: 'IN_PROGRESS' }, -30 * HOUR)
  const started9 = -26 * HOUR, submitted9 = -22 * HOUR, rejected9 = -20 * HOUR
  event(wo9, 'STARTED', staff.id, started9, 'ASSIGNED', 'IN_PROGRESS')
  photo(wo9, 'AT_MACHINE', started9 + 5 * 60_000, 'Ảnh tại máy (mờ)', '#475569', { caption: 'Ảnh chụp xa' })
  photo(wo9, 'BEFORE', started9 + 10 * 60_000, 'Trước khi làm', '#92400e', { hash: before.hash, flags: ['DUPLICATE_PHOTO'], duplicateOf: { attachmentId: before.id, workOrderId: wo8.id, workOrderCode: wo8.code } })
  photo(wo9, 'AFTER', submitted9 - 10 * 60_000, 'Gioăng mới', '#166534')
  event(wo9, 'SUBMITTED', staff.id, submitted9, 'IN_PROGRESS', 'PENDING_REVIEW', 'Đã thay gioăng cửa mới.')
  const reason = 'Ảnh tại máy không thấy mã máy, chụp lại'
  event(wo9, 'REJECTED', admin.id, rejected9, 'PENDING_REVIEW', 'IN_PROGRESS', reason)
  Object.assign(wo9, {
    startedAt: at(started9), attemptStartedAt: at(rejected9), submittedAt: at(submitted9), submittedById: staff.id, completedById: staff.id,
    resultNote: 'Đã thay gioăng cửa mới.', reviewedAt: at(rejected9), reviewedById: admin.id, reviewNote: reason, rejectionCount: 1, version: 4, updatedAt: at(rejected9),
  })

  const plan1 = store.maintenancePlans.find(plan => plan.id === id('62000000', 1)) as MockPlan | undefined
  if (plan1) {
    ['Lau khay nhả hàng', 'Kiểm tra cảm biến rơi hộp', 'Thử nhả 2 hộp'].forEach((label, index) => {
      planChecklist.push({ id: id('66000000', index + 1), planId: plan1.id, position: index + 1, label, required: true, photoRequired: index === 0 })
    })
  }
  // History oldest first, as GET /events reads it in store order.
  store.workOrderEvents.push(...events.sort((a, b) => a.createdAt.localeCompare(b.createdAt)))
  return { workOrderAttachments: attachments, workOrderChecklist: checklist, planChecklist }
}
