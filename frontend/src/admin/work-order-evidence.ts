// Evidence of a work order (backend #82, docs/work-order-evidence.md): photos and the checklist (tick, note, photo per
// item; managers replace it until the check-in). V33 dropped the review step: the check-in / check-out photos are sent
// with those steps (check-photos.tsx). Pure (no React). Nothing here deletes a work order: a photo is "gỡ" (soft delete
// by its uploader, kept for audit) and a checklist is replaced as a whole before the check-in.
import { ApiError } from '../api/client.ts'
import type {
  ChecklistItemInput, ReplaceChecklistBody, WorkOrder, WorkOrderAttachment,
  WorkOrderAttachmentPhase, WorkOrderChecklistItem, } from '../api/resources.ts'
import { errorCode } from './form-error.ts'
import type { TicketViewer } from './tickets.ts'
import { safeMediaUrl } from '../lib/media-url.ts'

/** Who looks at the evidence (same as the ticket viewer since the review step is gone). */
export type EvidenceViewer = TicketViewer

type Who = Pick<WorkOrder, 'assignee'>
const isMine = (ticket: Who, viewer: Pick<TicketViewer, 'userId'>) => !!viewer.userId && ticket.assignee?.id === viewer.userId
const executes = (ticket: Who, viewer: TicketViewer) => viewer.canExecute && !!ticket.assignee?.id && isMine(ticket, viewer)

// ---- phases and limits

/** The three groups Staff fills on every work order, in the order they are taken on site. */
export const EVIDENCE_PHASES = ['AT_MACHINE', 'BEFORE', 'AFTER'] as const satisfies readonly WorkOrderAttachmentPhase[]
export type EvidencePhase = typeof EVIDENCE_PHASES[number]
export const PHASE_LABELS: Readonly<Record<WorkOrderAttachmentPhase, string>> = {
  AT_MACHINE: 'Ảnh tại máy', BEFORE: 'Trước khi làm', AFTER: 'Sau khi làm', CHECKLIST: 'Ảnh mục kiểm tra', CHECK_IN: 'Ảnh check-in', CHECK_OUT: 'Ảnh check-out',
}
export const PHASE_HINTS: Readonly<Record<EvidencePhase, string>> = {
  AT_MACHINE: 'Chụp mặt trước máy, thấy rõ nhãn mã máy hoặc màn hình. Chụp tại chỗ, sau khi bắt đầu phiếu.',
  BEFORE: 'Tình trạng trước khi sửa, vệ sinh hoặc nạp.',
  AFTER: 'Kết quả sau khi làm xong.',
}
export const phaseLabel = (phase: string | undefined) => PHASE_LABELS[phase as WorkOrderAttachmentPhase] ?? (phase || 'Ảnh')

export const EVIDENCE_MAX = 15
export const CAPTION_MAX = 300
export const PHOTO_MAX_BYTES = 10 * 1024 * 1024
/** `accept` of the file input: what the backend takes (JPEG / PNG by content). */
export const PHOTO_ACCEPT = 'image/jpeg,image/png'
export const CHECKLIST_MAX_ITEMS = 30
export const CHECKLIST_LABEL_MAX = 200
export const CHECK_NOTE_MAX = 500
// ---- who may do what

/** Photos and ticks: only the assignee, while IN_PROGRESS. */
export function mayAddEvidence(ticket: Who & Pick<WorkOrder, 'status'>, viewer: TicketViewer): boolean {
  return ticket.status === 'IN_PROGRESS' && executes(ticket, viewer)
}
/** Only the uploader takes a photo off (soft delete), while IN_PROGRESS. */
export function mayRemovePhoto(attachment: Pick<WorkOrderAttachment, 'uploadedBy'>, ticket: Pick<WorkOrder, 'status'>, viewer: Pick<TicketViewer, 'userId'>): boolean {
  return ticket.status === 'IN_PROGRESS' && !!viewer.userId && attachment.uploadedBy?.id === viewer.userId
}
/** WORK_ORDER_MANAGE replaces the checklist until the check-in (OPEN / ASSIGNED / ACCEPTED). */
export function mayEditChecklist(ticket: Pick<WorkOrder, 'status'>, viewer: Pick<TicketViewer, 'canWrite'>): boolean {
  return viewer.canWrite && (ticket.status === 'OPEN' || ticket.status === 'ASSIGNED' || ticket.status === 'ACCEPTED')
}
// ---- photos

/** Photos by phase, oldest first as the server lists them. */
export function groupPhotos(attachments: readonly WorkOrderAttachment[] | undefined): Record<WorkOrderAttachmentPhase, WorkOrderAttachment[]> {
  const groups: Record<WorkOrderAttachmentPhase, WorkOrderAttachment[]> = { AT_MACHINE: [], BEFORE: [], AFTER: [], CHECKLIST: [], CHECK_IN: [], CHECK_OUT: [] }
  for (const attachment of attachments ?? []) if (attachment.phase && groups[attachment.phase]) groups[attachment.phase].push(attachment)
  return groups
}
export function photosOfItem(attachments: readonly WorkOrderAttachment[] | undefined, itemId: string | undefined): WorkOrderAttachment[] {
  return itemId ? (attachments ?? []).filter(attachment => attachment.phase === 'CHECKLIST' && attachment.checklistItemId === itemId) : []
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
const NOT_IN_PROGRESS = 'Phiếu không còn ở trạng thái Đang thực hiện (có thể đã check-out hoặc bị hủy), nên không thêm, gỡ ảnh hay đánh dấu được nữa. Trang đã được tải lại.'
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
  if (errorCode(error) === 'NOT_ASSIGNEE') return { message: NOT_ASSIGNEE, reload: true }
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

/** Errors of PUT /checklist. */
export function checklistSaveError(error: unknown): ShownError {
  if (!(error instanceof ApiError)) return { message: error instanceof Error ? error.message : 'Không lưu được danh sách kiểm tra.', reload: false }
  const code = errorCode(error)
  if (code === 'STALE_VERSION') return { message: 'Phiếu vừa bị người khác thay đổi, đã tải lại. Mở lại “Sửa danh sách kiểm tra” để sửa trên bản mới nhất.', reload: true }
  if (error.status === 409) return { message: 'Phiếu đã bắt đầu (hoặc đã xong / hủy) nên không sửa danh sách kiểm tra được nữa. Trang đã được tải lại.', reload: true }
  if (error.status === 403) return { message: 'Tài khoản này không có quyền sửa phiếu công việc.', reload: false }
  return { message: error.message, reload: false }
}
