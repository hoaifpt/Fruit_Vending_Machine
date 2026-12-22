// Evidence and review of a work order (backend #82, docs/work-order-evidence.md): photos per phase, checklist, "Gửi duyệt",
// the 409 EVIDENCE_INCOMPLETE list, the rejection banner and the reviewer's approve / reject. Pure (no React), unit-tested
// in tests/work-order-evidence.test.mjs. API: /work-orders/{id}/attachments, /checklist, /checklist/{itemId}/check,
// /review, /approve, /reject of api-contract/api.yaml. Nothing here deletes a work order: a photo is "gỡ" (soft delete
// by its uploader, kept for audit) and a checklist is replaced as a whole while OPEN / ASSIGNED.
import { ApiError } from '../api/client.ts'
import type {
  ApproveWorkOrderBody, ChecklistItemInput, RejectWorkOrderBody, ReplaceChecklistBody, WorkOrder, WorkOrderAttachment,
  WorkOrderAttachmentPhase, WorkOrderChecklistItem, WorkOrderEvent, WorkOrderReview, WorkOrderType,
} from '../api/resources.ts'
import { formatDateTime } from '../lib/format.ts'
import { errorCode } from './form-error.ts'
import { commandLabel, commandStatusLabel } from './maintenance-commands.ts'
import { EVIDENCE_REQUIREMENT_LABELS, evidenceMissingLines } from './tickets.ts'
import type { TicketViewer } from './tickets.ts'
import { safeMediaUrl } from '../lib/media-url.ts'

/** The ticket viewer plus WORK_ORDER_REVIEW (ADMIN): approves / rejects, and their own work goes straight to DONE. */
export interface EvidenceViewer extends TicketViewer { canReview: boolean }

type Who = Pick<WorkOrder, 'assignee'>
const isMine = (ticket: Who, viewer: Pick<TicketViewer, 'userId'>) => !!viewer.userId && ticket.assignee?.id === viewer.userId
const executes = (ticket: Who, viewer: TicketViewer) => viewer.canExecute && !!ticket.assignee?.id && (isMine(ticket, viewer) || viewer.canWrite)

// ---- phases and limits

/** The three groups Staff fills on every work order, in the order they are taken on site. */
export const EVIDENCE_PHASES = ['AT_MACHINE', 'BEFORE', 'AFTER'] as const satisfies readonly WorkOrderAttachmentPhase[]
export type EvidencePhase = typeof EVIDENCE_PHASES[number]
export const PHASE_LABELS: Readonly<Record<WorkOrderAttachmentPhase, string>> = {
  AT_MACHINE: 'Ảnh tại máy', BEFORE: 'Trước khi làm', AFTER: 'Sau khi làm', CHECKLIST: 'Ảnh mục kiểm tra',
}
export const PHASE_HINTS: Readonly<Record<EvidencePhase, string>> = {
  AT_MACHINE: 'Chụp mặt trước máy, thấy rõ nhãn mã máy hoặc màn hình. Chụp tại chỗ, sau khi bắt đầu phiếu.',
  BEFORE: 'Tình trạng trước khi sửa, vệ sinh hoặc nạp.',
  AFTER: 'Kết quả sau khi làm xong.',
}
export const phaseLabel = (phase: string | undefined) => PHASE_LABELS[phase as WorkOrderAttachmentPhase] ?? (phase || 'Ảnh')

/** Defaults of the backend (WO_EVIDENCE_*): photos needed per type before a submission passes. */
export const MIN_PHOTOS: Readonly<Record<WorkOrderType, Readonly<Record<EvidencePhase, number>>>> = {
  RESTOCK: { AT_MACHINE: 1, BEFORE: 0, AFTER: 1 },
  MAINTENANCE: { AT_MACHINE: 1, BEFORE: 1, AFTER: 1 },
  INCIDENT: { AT_MACHINE: 1, BEFORE: 0, AFTER: 1 },
}
export function minPhotos(type: string | undefined, phase: EvidencePhase): number {
  return MIN_PHOTOS[type as WorkOrderType]?.[phase] ?? (phase === 'BEFORE' ? 0 : 1)
}
export const EVIDENCE_MAX = 15
export const CAPTION_MAX = 300
export const PHOTO_MAX_BYTES = 10 * 1024 * 1024
/** `accept` of the file input: what the backend takes (JPEG / PNG by content). */
export const PHOTO_ACCEPT = 'image/jpeg,image/png'
export const CHECKLIST_MAX_ITEMS = 30
export const CHECKLIST_LABEL_MAX = 200
export const CHECK_NOTE_MAX = 500
export const REVIEW_LIMITS = { note: 1000, reason: 1000 } as const

// ---- who may do what

/** Photos and ticks: the assignee (or a manager acting for them) while IN_PROGRESS. */
export function mayAddEvidence(ticket: Who & Pick<WorkOrder, 'status'>, viewer: TicketViewer): boolean {
  return ticket.status === 'IN_PROGRESS' && executes(ticket, viewer)
}
/** Only the uploader takes a photo off (soft delete), while IN_PROGRESS. */
export function mayRemovePhoto(attachment: Pick<WorkOrderAttachment, 'uploadedBy'>, ticket: Pick<WorkOrder, 'status'>, viewer: Pick<TicketViewer, 'userId'>): boolean {
  return ticket.status === 'IN_PROGRESS' && !!viewer.userId && attachment.uploadedBy?.id === viewer.userId
}
/** WORK_ORDER_MANAGE replaces the checklist while OPEN / ASSIGNED. */
export function mayEditChecklist(ticket: Pick<WorkOrder, 'status'>, viewer: Pick<TicketViewer, 'canWrite'>): boolean {
  return viewer.canWrite && (ticket.status === 'OPEN' || ticket.status === 'ASSIGNED')
}
/** WORK_ORDER_REVIEW on a PENDING_REVIEW work order. Staff never gets the review buttons. */
export function mayReview(ticket: Pick<WorkOrder, 'status'>, viewer: Pick<EvidenceViewer, 'canReview'>): boolean {
  return viewer.canReview && ticket.status === 'PENDING_REVIEW'
}
/**
 * POST /complete is "gửi duyệt" (→ PENDING_REVIEW) except for an assignee holding WORK_ORDER_REVIEW (Admin on their own
 * work), which goes straight to DONE. An Admin submitting for Staff still goes to review.
 */
export function submitsForReview(ticket: Who, viewer: Pick<EvidenceViewer, 'userId' | 'canReview'>): boolean {
  return !(viewer.canReview && isMine(ticket, viewer))
}
export function completeLabel(ticket: Who, viewer: Pick<EvidenceViewer, 'userId' | 'canReview'>): string {
  return submitsForReview(ticket, viewer) ? 'Gửi duyệt' : 'Hoàn tất'
}

/**
 * "Bước tiếp theo" where evidence and review change it (undefined: the sentence of tickets.ts stands). IN_PROGRESS for
 * the one doing the work (not RESTOCK, which has its own screen) and PENDING_REVIEW for the reviewer or the submitter.
 */
export function evidenceNextStep(ticket: Pick<WorkOrder, 'status' | 'assignee' | 'type'>, viewer: EvidenceViewer): string | undefined {
  if (ticket.status === 'PENDING_REVIEW') {
    if (viewer.canReview) return 'Xem ảnh, danh sách kiểm tra và hoạt động của máy ở phần “Duyệt phiếu” rồi bấm “Duyệt” hoặc “Trả lại” (kèm lý do).'
    if (isMine(ticket, viewer)) return 'Bạn đã gửi duyệt. Chờ quản trị viên duyệt; nếu bị trả lại, phiếu quay về Đang thực hiện kèm lý do và bạn cần chụp lại ảnh tại máy.'
    return undefined
  }
  if (ticket.status === 'IN_PROGRESS' && ticket.type !== 'RESTOCK' && executes(ticket, viewer)) {
    const label = completeLabel(ticket, viewer)
    return `Chụp ảnh tại máy, trước và sau khi làm ở khối “Bằng chứng”, đánh dấu danh sách kiểm tra; xong thì bấm “${label}” và ghi kết quả (bắt buộc).`
  }
  return undefined
}

// ---- photos

/** Photos by phase, oldest first as the server lists them. */
export function groupPhotos(attachments: readonly WorkOrderAttachment[] | undefined): Record<WorkOrderAttachmentPhase, WorkOrderAttachment[]> {
  const groups: Record<WorkOrderAttachmentPhase, WorkOrderAttachment[]> = { AT_MACHINE: [], BEFORE: [], AFTER: [], CHECKLIST: [] }
  for (const attachment of attachments ?? []) if (attachment.phase && groups[attachment.phase]) groups[attachment.phase].push(attachment)
  return groups
}
export function photosOfItem(attachments: readonly WorkOrderAttachment[] | undefined, itemId: string | undefined): WorkOrderAttachment[] {
  return itemId ? (attachments ?? []).filter(attachment => attachment.phase === 'CHECKLIST' && attachment.checklistItemId === itemId) : []
}

/**
 * When the current attempt began: the start, or the last rejection (the attempt restarts then, so the photo of the
 * machine has to be taken again).
 */
export function attemptStart(ticket: Pick<WorkOrder, 'startedAt' | 'rejectionCount' | 'reviewedAt' | 'status'>): number | undefined {
  const started = Date.parse(ticket.startedAt ?? '')
  const rejected = (ticket.rejectionCount ?? 0) > 0 && ticket.status === 'IN_PROGRESS' ? Date.parse(ticket.reviewedAt ?? '') : NaN
  const times = [started, rejected].filter(Number.isFinite)
  return times.length ? Math.max(...times) : undefined
}

/**
 * Photos of a phase that count for the submission. AT_MACHINE: only the assignee's, uploaded during the current attempt
 * (the backend checks the same: who and when, not what the photo shows).
 */
export function countedPhotos(ticket: Pick<WorkOrder, 'assignee' | 'startedAt' | 'rejectionCount' | 'reviewedAt' | 'status'>, attachments: readonly WorkOrderAttachment[] | undefined, phase: EvidencePhase): number {
  const list = groupPhotos(attachments)[phase]
  if (phase !== 'AT_MACHINE') return list.length
  const since = attemptStart(ticket)
  const assignee = ticket.assignee?.id
  return list.filter(photo => (!assignee || photo.uploadedBy?.id === assignee) && (since === undefined || Date.parse(photo.uploadedAt ?? '') >= since)).length
}

/** AT_MACHINE photos already uploaded that no longer count (someone else's, or from before the start / last rejection). */
export function staleMachinePhotos(ticket: Parameters<typeof countedPhotos>[0], attachments: readonly WorkOrderAttachment[] | undefined): number {
  return groupPhotos(attachments).AT_MACHINE.length - countedPhotos(ticket, attachments, 'AT_MACHINE')
}

// ---- what is missing before "Gửi duyệt"

export const EVIDENCE_CODES = [
  'AT_MACHINE_PHOTO_REQUIRED', 'BEFORE_PHOTO_REQUIRED', 'AFTER_PHOTO_REQUIRED', 'CHECKLIST_INCOMPLETE', 'CHECKLIST_PHOTO_REQUIRED',
] as const
export type EvidenceCode = typeof EVIDENCE_CODES[number]
/** Vietnamese text of each code: the labels of tickets.ts (one wording for the whole app). */
export const EVIDENCE_CODE_TEXT: Readonly<Record<string, string>> = EVIDENCE_REQUIREMENT_LABELS
const PHASE_CODE: Readonly<Record<EvidencePhase, EvidenceCode>> = {
  AT_MACHINE: 'AT_MACHINE_PHOTO_REQUIRED', BEFORE: 'BEFORE_PHOTO_REQUIRED', AFTER: 'AFTER_PHOTO_REQUIRED',
}

export interface MissingItem { code: EvidenceCode; phase?: EvidencePhase; missing: number; text: string }

/**
 * What the backend would still refuse, computed on screen so Staff sees it before pressing "Gửi duyệt" (the server checks
 * again). Per type: RESTOCK at machine ≥ 1 and after ≥ 1; MAINTENANCE at machine, before ≥ 1 and after ≥ 1; INCIDENT at
 * machine and after ≥ 1. Then every required checklist item ticked and every photo-required item with a photo.
 */
export function missingEvidence(ticket: Pick<WorkOrder, 'type' | 'assignee' | 'startedAt' | 'rejectionCount' | 'reviewedAt' | 'status' | 'checklist'>,
  attachments: readonly WorkOrderAttachment[] | undefined): MissingItem[] {
  const items: MissingItem[] = []
  for (const phase of EVIDENCE_PHASES) {
    const missing = minPhotos(ticket.type, phase) - countedPhotos(ticket, attachments, phase)
    if (missing > 0) items.push({ code: PHASE_CODE[phase], phase, missing, text: `${PHASE_LABELS[phase]}: cần thêm ${missing} ảnh.` })
  }
  const checklist = ticket.checklist ?? []
  const unticked = checklist.filter(item => item.required !== false && !item.checked).length
  if (unticked) items.push({ code: 'CHECKLIST_INCOMPLETE', missing: unticked, text: `Còn ${unticked} mục kiểm tra bắt buộc chưa đánh dấu.` })
  const noPhoto = checklist.filter(item => item.photoRequired && itemPhotoCount(item, attachments) === 0).length
  if (noPhoto) items.push({ code: 'CHECKLIST_PHOTO_REQUIRED', missing: noPhoto, text: `Còn ${noPhoto} mục kiểm tra cần ảnh nhưng chưa có ảnh.` })
  return items
}
/** Photos of a checklist item: the listed CHECKLIST photos when loaded, else the item's own count. */
export function itemPhotoCount(item: Pick<WorkOrderChecklistItem, 'id' | 'photoCount'>, attachments: readonly WorkOrderAttachment[] | undefined): number {
  return attachments ? photosOfItem(attachments, item.id).length : (item.photoCount ?? 0)
}

/** 409 EVIDENCE_INCOMPLETE of POST /complete (message and fieldErrors name every missing code). */
export function isEvidenceIncomplete(error: unknown): boolean {
  return error instanceof ApiError && error.status === 409 && (errorCode(error) === 'EVIDENCE_INCOMPLETE' || evidenceCodesOf(error).length > 0)
}
/** Every evidence code named by the error, in rule order: field keys, field messages or the message. */
export function evidenceCodesOf(error: unknown): EvidenceCode[] {
  if (!(error instanceof ApiError)) return []
  const text = [error.message, ...Object.keys(error.fieldErrors), ...Object.values(error.fieldErrors)].join(' ')
  return EVIDENCE_CODES.filter(code => new RegExp(`\\b${code}\\b`).test(text))
}
/**
 * Vietnamese lines of an EVIDENCE_INCOMPLETE answer: fieldErrors keyed by code (evidenceMissingLines of tickets.ts),
 * else codes named in field values or the message, else the raw message without its code.
 */
export function evidenceIncompleteLines(error: unknown): string[] {
  const fields = error instanceof ApiError ? error.fieldErrors : {}
  if (EVIDENCE_CODES.some(code => Object.hasOwn(fields, code))) return evidenceMissingLines(fields)
  const codes = evidenceCodesOf(error)
  if (codes.length) return codes.map(code => EVIDENCE_CODE_TEXT[code])
  const message = error instanceof Error ? error.message.replace(/^[A-Z][A-Z0-9_]{2,}:\s*/, '').trim() : ''
  return [message || 'Chưa đủ bằng chứng để gửi duyệt.']
}

/** The error a submit shows: the evidence list (not a stale reload) when the server says something is missing. */
export class EvidenceIncompleteError extends Error {
  readonly lines: string[]
  constructor(lines: string[]) {
    super(`Chưa đủ bằng chứng để gửi (${lines.length} mục còn thiếu, xem danh sách ở trên).`)
    this.name = 'EvidenceIncompleteError'
    this.lines = lines
  }
}

// ---- rejection

export interface RejectionNotice { reason: string; at: string; by: string; count: number }
/**
 * The work order came back from review (IN_PROGRESS with rejectionCount > 0, or a REJECTED event after the last
 * SUBMITTED): the reason (reviewNote, else the event note), who and when.
 */
export function rejectionNotice(ticket: Pick<WorkOrder, 'status' | 'rejectionCount' | 'reviewNote' | 'reviewedAt' | 'reviewedBy'>, events?: readonly WorkOrderEvent[]): RejectionNotice | null {
  if (ticket.status !== 'IN_PROGRESS') return null
  const list = events ?? []
  const lastRejected = [...list].reverse().find(event => event.type === 'REJECTED')
  const lastSubmitted = [...list].reverse().find(event => event.type === 'SUBMITTED')
  const rejectedByEvent = !!lastRejected && (!lastSubmitted || Date.parse(lastRejected.createdAt ?? '') >= Date.parse(lastSubmitted.createdAt ?? ''))
  const count = ticket.rejectionCount ?? (rejectedByEvent ? list.filter(event => event.type === 'REJECTED').length : 0)
  if (!count && !rejectedByEvent) return null
  return {
    reason: ticket.reviewNote?.trim() || lastRejected?.note?.trim() || 'Người duyệt không ghi lý do.',
    at: formatDateTime(ticket.reviewedAt ?? lastRejected?.createdAt),
    by: ticket.reviewedBy?.fullName?.trim() || lastRejected?.actor?.fullName?.trim() || 'Quản trị viên',
    count: Math.max(count, 1),
  }
}

// ---- photo input

/** Client check of a chosen file (the server checks again: content, 25 MP). */
export function photoFileError(file: { type?: string; size?: number; name?: string } | null | undefined): string | undefined {
  if (!file) return 'Chọn hoặc chụp một ảnh.'
  if (file.type && file.type !== 'image/jpeg' && file.type !== 'image/png') return 'Chỉ nhận ảnh JPEG hoặc PNG. Ảnh HEIC của iPhone: đổi cài đặt Camera sang “Tương thích nhất” rồi chụp lại.'
  if ((file.size ?? 0) > PHOTO_MAX_BYTES) return 'Ảnh lớn hơn 10 MB. Chụp lại với độ phân giải thấp hơn.'
  if (file.size === 0) return 'Tệp ảnh rỗng. Chụp hoặc chọn lại.'
  return undefined
}
export function captionError(caption: string): string | undefined {
  return caption.trim().length > CAPTION_MAX ? `Chú thích tối đa ${CAPTION_MAX} ký tự.` : undefined
}

export interface ShownError { message: string; reload: boolean }
const NOT_IN_PROGRESS = 'Phiếu không còn ở trạng thái Đang thực hiện (có thể đã gửi duyệt hoặc bị hủy), nên không thêm, gỡ ảnh hay đánh dấu được nữa. Trang đã được tải lại.'
const NOT_ASSIGNEE = 'Phiếu này không còn giao cho bạn nên bạn không thao tác được. Hãy hỏi quản trị viên.'

/** Errors of POST /attachments in words, and whether the work order should be read again. */
export function uploadError(error: unknown): ShownError {
  if (!(error instanceof ApiError)) return { message: error instanceof Error ? error.message : 'Không tải được ảnh. Thử lại.', reload: false }
  const code = errorCode(error)
  if (code === 'EVIDENCE_LIMIT_REACHED') return { message: `Phiếu đã có đủ ${EVIDENCE_MAX} ảnh. Gỡ bớt ảnh không cần (ảnh của bạn) rồi tải lại.`, reload: true }
  if (code === 'WORK_ORDER_NOT_IN_PROGRESS') return { message: NOT_IN_PROGRESS, reload: true }
  if (code === 'MEDIA_STORAGE_UNAVAILABLE' || error.status === 503) return { message: 'Kho ảnh tạm thời không dùng được. Ảnh chưa được lưu; thử lại sau ít phút.', reload: false }
  if (error.status === 413) return { message: 'Ảnh quá lớn (tối đa 10 MB). Chụp lại với độ phân giải thấp hơn.', reload: false }
  if (error.status === 429) return { message: `Tải lên quá nhanh (tối đa 30 ảnh mỗi phút). Thử lại sau ${error.retryAfterSeconds ?? 60} giây.`, reload: false }
  if (error.status === 400) return { message: 'Ảnh không hợp lệ: chỉ nhận JPEG hoặc PNG, tối đa 10 MB và 25 megapixel. Chụp hoặc chọn ảnh khác.', reload: false }
  if (error.status === 404 || error.status === 403) return { message: NOT_ASSIGNEE, reload: true }
  return { message: error.message, reload: false }
}
/** Errors of DELETE /attachments/{id}. */
export function removeError(error: unknown): ShownError {
  if (!(error instanceof ApiError)) return { message: error instanceof Error ? error.message : 'Không gỡ được ảnh. Thử lại.', reload: false }
  if (errorCode(error) === 'WORK_ORDER_NOT_IN_PROGRESS') return { message: NOT_IN_PROGRESS, reload: true }
  if (error.status === 403) return { message: 'Chỉ người tải ảnh lên mới gỡ được ảnh đó.', reload: true }
  if (error.status === 404) return { message: 'Ảnh hoặc phiếu không còn. Trang đã được tải lại.', reload: true }
  return { message: error.message, reload: false }
}
/** Errors of POST /checklist/{itemId}/check. */
export function checkError(error: unknown): ShownError {
  if (!(error instanceof ApiError)) return { message: error instanceof Error ? error.message : 'Không lưu được. Thử lại.', reload: false }
  if (errorCode(error) === 'WORK_ORDER_NOT_IN_PROGRESS' || error.status === 409) return { message: NOT_IN_PROGRESS, reload: true }
  if (error.status === 404 || error.status === 403) return { message: 'Mục kiểm tra hoặc phiếu không còn, hoặc phiếu không giao cho bạn. Trang đã được tải lại.', reload: true }
  if (error.status === 400) return { message: `Ghi chú tối đa ${CHECK_NOTE_MAX} ký tự.`, reload: false }
  return { message: error.message, reload: false }
}

/** Signals for the reviewer (never block a submission), in words. */
export function flagTexts(attachment: Pick<WorkOrderAttachment, 'flags' | 'duplicateOf'>): string[] {
  return (attachment.flags ?? []).map(flag => {
    if (flag === 'CAPTURE_TIME_MISSING') return 'Ảnh không có giờ chụp (ảnh chụp màn hình hoặc đã chỉnh sửa?)'
    if (flag === 'CAPTURE_TIME_MISMATCH') return 'Giờ chụp lệch giờ tải lên hơn 30 phút'
    if (flag === 'DUPLICATE_PHOTO') return `Ảnh trùng với ảnh của phiếu ${attachment.duplicateOf?.workOrderCode ?? 'khác'}`
    return flag
  })
}

/** A photo link the page may render (signed https, localhost, data:image of the mock): safeMediaUrl of lib/media-url.ts. */
export const photoSrc = safeMediaUrl

// ---- checklist editing (PUT /checklist)

export interface ChecklistRow { key: string; label: string; required: boolean; photoRequired: boolean }
let rowSeed = 0
export const newChecklistRow = (): ChecklistRow => ({ key: `new-${++rowSeed}`, label: '', required: true, photoRequired: false })
export function checklistRows(items: readonly WorkOrderChecklistItem[] | undefined): ChecklistRow[] {
  return [...(items ?? [])].sort((a, b) => (a.position ?? 0) - (b.position ?? 0)).map((item, index) => ({
    key: item.id ?? `item-${index}`, label: item.label ?? '', required: item.required !== false, photoRequired: !!item.photoRequired,
  }))
}
/** Moves a row up (-1) or down (+1); the same list when it cannot move. */
export function moveRow<T>(rows: readonly T[], index: number, delta: -1 | 1): T[] {
  const target = index + delta
  if (index < 0 || index >= rows.length || target < 0 || target >= rows.length) return [...rows]
  const next = [...rows]
  ;[next[index], next[target]] = [next[target], next[index]]
  return next
}
export const rowField = (key: string) => `label-${key}`
/** Body of PUT /checklist: version and the items in order (label, required, photoRequired only), or the field errors. */
export function checklistBody(rows: readonly ChecklistRow[], version: number | undefined): { body?: ReplaceChecklistBody; errors?: Record<string, string> } {
  const errors: Record<string, string> = {}
  if (rows.length > CHECKLIST_MAX_ITEMS) errors.items = `Tối đa ${CHECKLIST_MAX_ITEMS} mục.`
  for (const row of rows) {
    const label = row.label.trim()
    if (!label) errors[rowField(row.key)] = 'Nhập nội dung mục kiểm tra, hoặc bỏ mục này.'
    else if (label.length > CHECKLIST_LABEL_MAX) errors[rowField(row.key)] = `Tối đa ${CHECKLIST_LABEL_MAX} ký tự.`
  }
  if (Object.keys(errors).length) return { errors }
  const items: ChecklistItemInput[] = rows.map(row => ({ label: row.label.trim(), required: row.required, photoRequired: row.photoRequired }))
  return { body: { version: version ?? 0, items } }
}
/** Field errors of a 400 on PUT /checklist (`items[2].label`) mapped onto the rows. */
export function checklistFieldErrors(error: unknown, rows: readonly ChecklistRow[]): Record<string, string> {
  if (!(error instanceof ApiError) || error.status !== 400) return {}
  const fields: Record<string, string> = {}
  for (const key of Object.keys(error.fieldErrors)) {
    const match = /^items\[(\d+)\]\.label$/.exec(key)
    const row = match ? rows[Number(match[1])] : undefined
    if (row) fields[rowField(row.key)] = `Nội dung không hợp lệ (tối đa ${CHECKLIST_LABEL_MAX} ký tự).`
  }
  return fields
}

// ---- review (GET /review, POST /approve, POST /reject)

export function approveBody(note: string, version: number | undefined): { body?: ApproveWorkOrderBody; error?: string } {
  const text = note.trim()
  if (text.length > REVIEW_LIMITS.note) return { error: `Tối đa ${REVIEW_LIMITS.note} ký tự.` }
  return { body: text ? { version: version ?? 0, note: text } : { version: version ?? 0 } }
}
export function rejectBody(reason: string, version: number | undefined): { body?: RejectWorkOrderBody; error?: string } {
  const text = reason.trim()
  if (!text) return { error: 'Nhập lý do trả lại để nhân viên biết cần làm lại gì (ví dụ “Ảnh tại máy không thấy mã máy”).' }
  if (text.length > REVIEW_LIMITS.reason) return { error: `Tối đa ${REVIEW_LIMITS.reason} ký tự.` }
  return { body: { version: version ?? 0, reason: text } }
}

export const REVIEW_STALE = 'Phiếu vừa thay đổi (đã được người khác duyệt / trả lại, hoặc nhân viên vừa gửi lại). Trang đã được tải lại; xem nội dung mới nhất rồi thao tác lại.'
export const REVIEW_FORBIDDEN = 'Tài khoản này không có quyền duyệt phiếu công việc (Duyệt phiếu công việc). Nhờ quản trị viên cấp quyền rồi đăng nhập lại.'
/** Errors of approve / reject: stale or no longer pending reloads the screen; 403 explains the missing permission. */
export function reviewActionError(error: unknown): ShownError {
  if (!(error instanceof ApiError)) return { message: error instanceof Error ? error.message : 'Không thực hiện được. Thử lại.', reload: false }
  const code = errorCode(error)
  if (code === 'STALE_VERSION') return { message: REVIEW_STALE, reload: true }
  if (error.status === 409) return { message: 'Phiếu không còn ở trạng thái Chờ duyệt (có thể đã được duyệt, trả lại hoặc hủy). Trang đã được tải lại.', reload: true }
  if (error.status === 403) return { message: REVIEW_FORBIDDEN, reload: false }
  if (error.status === 404) return { message: 'Không tìm thấy phiếu này nữa. Mở lại từ danh sách phiếu.', reload: true }
  return { message: error.message, reload: false }
}
/** Errors of PUT /checklist. */
export function checklistSaveError(error: unknown): ShownError {
  if (!(error instanceof ApiError)) return { message: error instanceof Error ? error.message : 'Không lưu được danh sách kiểm tra.', reload: false }
  const code = errorCode(error)
  if (code === 'STALE_VERSION') return { message: 'Phiếu vừa bị người khác thay đổi, đã tải lại. Mở lại “Sửa danh sách kiểm tra” để sửa trên bản mới nhất.', reload: true }
  if (error.status === 409) return { message: 'Phiếu đã bắt đầu (hoặc đã xong / hủy) nên không sửa danh sách kiểm tra được nữa. Trang đã được tải lại.', reload: true }
  if (error.status === 403) return { message: 'Tài khoản này không có quyền sửa phiếu công việc.', reload: false }
  return { message: error.message, reload: false }
}

/** `missingEvidence` of GET /review as Vietnamese lines (evidenceMissingLines of tickets.ts). */
export function reviewMissingLines(missing: WorkOrderReview['missingEvidence']): string[] {
  return evidenceMissingLines(missing)
}

export interface ActivityRow { key: string; at: string; time: number; what: string; detail: string }
/** Maintenance commands and machine events between the first start and the last submission, oldest first. */
export function activityRows(activity: WorkOrderReview['machineActivity']): ActivityRow[] {
  const rows: ActivityRow[] = []
  for (const [index, command] of (activity?.maintenanceCommands ?? []).entries()) {
    const time = Date.parse(command.createdAt ?? '')
    rows.push({
      key: command.id ?? `command-${index}`, at: formatDateTime(command.createdAt), time: Number.isFinite(time) ? time : 0,
      what: `Lệnh ${commandLabel(command.operation)}${command.slotCode ? ` · ngăn ${command.slotCode}` : ''}`,
      detail: [command.status ? commandStatusLabel(command.status) : '', command.removedCount ? `rút ${command.removedCount} hộp` : '', command.commandCode ?? ''].filter(Boolean).join(' · '),
    })
  }
  for (const [index, event] of (activity?.machineEvents ?? []).entries()) {
    const time = Date.parse(event.createdAt ?? '')
    rows.push({ key: `event-${index}`, at: formatDateTime(event.createdAt), time: Number.isFinite(time) ? time : 0, what: 'Sự kiện máy', detail: event.eventType ?? '—' })
  }
  return rows.sort((a, b) => a.time - b.time)
}
