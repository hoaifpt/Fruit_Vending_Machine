// Screens of the work order evidence (backend #82, docs/work-order-evidence.md): the "Bằng chứng" block (photos at the
// machine, before, after, from the phone camera), the checklist (tick, note, photo per item; managers edit it while
// OPEN / ASSIGNED), the rejection banner and the reviewer's panel (photos by group with a large view, checklist with its
// photos, what is still missing, what the machine reported, earlier rejections, "Duyệt" / "Trả lại" with the version).
// Rules live in work-order-evidence.ts. Photos are signed links that expire after 5 minutes: the list is read again every
// 4 minutes and whenever a picture fails to load. Nothing here deletes a work order; a photo is only "gỡ" by its uploader.
import { useEffect, useId, useMemo, useRef, useState } from 'react'
import type { ReactNode } from 'react'
import { ArrowDown, ArrowUp, Camera, ChevronLeft, ChevronRight, CircleCheck, ImageOff, ListChecks, Plus, TriangleAlert, X } from 'lucide-react'
import { toast } from 'sonner'
import { ApiError } from '../api/client.ts'
import { workOrderEvidenceApi } from '../api/resources.ts'
import type { WorkOrder, WorkOrderAttachment, WorkOrderAttachmentPhase, WorkOrderChecklistItem, WorkOrderEvent, WorkOrderReview } from '../api/resources.ts'
import { Button } from '../components/ui/button.tsx'
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '../components/ui/dialog.tsx'
import { FormField } from '../components/ui/form-field.tsx'
import { Input, Textarea } from '../components/ui/input.tsx'
import { cn } from '../lib/cn.ts'
import { formatDateTime } from '../lib/format.ts'
import { ErrorState, FormSheet, Loading, ValidationError, useForm } from './kit.tsx'
import { HEADING, HINT, PANEL } from './payment-parts.tsx'
import type { TicketViewer } from './tickets.ts'
import { useApi } from './useApi.ts'
import { URL_REFRESH_MS, hasEvidence } from './work-order-evidence-hooks.ts'
import type { AttachmentsState } from './work-order-evidence-hooks.ts'
import {
  CAPTION_MAX, CHECKLIST_LABEL_MAX, CHECKLIST_MAX_ITEMS, CHECK_NOTE_MAX, EVIDENCE_MAX, EVIDENCE_PHASES, PHASE_HINTS, PHASE_LABELS, PHOTO_ACCEPT, REVIEW_FORBIDDEN,
  REVIEW_LIMITS, activityRows, approveBody, captionError, checkError, checklistBody, checklistFieldErrors, checklistRows, checklistSaveError, countedPhotos,
  flagTexts, groupPhotos, mayAddEvidence, mayEditChecklist, mayRemovePhoto, minPhotos, missingEvidence, moveRow, newChecklistRow, phaseLabel, photoFileError,
  photoSrc, photosOfItem, rejectBody, rejectionNotice, removeError, reviewActionError, reviewMissingLines, rowField, staleMachinePhotos, uploadError,
} from './work-order-evidence.ts'
import type { ChecklistRow, EvidencePhase } from './work-order-evidence.ts'

const ERROR_BOX = 'rounded-lg border border-destructive/30 bg-destructive/8 px-3.5 py-2.5 text-[13px] text-destructive'
const WARN_BOX = 'rounded-lg border border-status-warning-foreground/30 bg-status-warning px-3.5 py-2.5 text-[13px] text-status-warning-foreground'
const OK_BOX = 'rounded-lg border border-status-success-foreground/30 bg-status-success px-3.5 py-2.5 text-[13px] text-status-success-foreground'
const CHECK = 'mt-0.5 size-5 shrink-0 accent-primary focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring'
const TOUCH = 'max-sm:h-11'

const unavailable = (error: unknown) => error instanceof ApiError && (error.status === 404 || error.status === 405 || error.status === 501)

// ---- rejection banner

/** The work came back from review: the reason, who and when, and that a new photo at the machine is needed. */
export function RejectionBanner({ ticket, events }: { ticket: WorkOrder; events?: readonly WorkOrderEvent[] }) {
  const notice = rejectionNotice(ticket, events)
  if (!notice) return null
  return <section role="status" aria-labelledby="ticket-rejected" className={cn(WARN_BOX, 'mb-5 grid gap-1.5 text-[14px]')}>
    <h2 id="ticket-rejected" className="flex items-center gap-2 font-semibold"><TriangleAlert className="size-4" aria-hidden="true" />Phiếu bị trả lại{notice.count > 1 ? ` (lần ${notice.count})` : ''}</h2>
    <p className="whitespace-pre-wrap break-words"><span className="font-medium">Lý do: </span>{notice.reason}</p>
    <p className="text-[13px]">{notice.by} · {notice.at}</p>
    <p className="text-[13px]">Làm lại theo lý do trên. Lần làm mới cần <strong>ảnh tại máy mới</strong> (ảnh tại máy cũ không còn được tính), rồi bấm “Gửi duyệt” lần nữa.</p>
  </section>
}

// ---- photos

/** One photo: thumbnail (opens the large view), caption, warnings for the reviewer, "Gỡ ảnh" for its uploader. */
function PhotoThumb({ photo, label, open, remove, refresh }: {
  photo: WorkOrderAttachment; label: string; open: () => void; remove?: () => void; refresh: () => void
}) {
  const src = photoSrc(photo.thumbnailUrl) ?? photoSrc(photo.url)
  // A new signed link (after a refresh) is tried again.
  const [brokenSrc, setBrokenSrc] = useState<string | null>(null)
  const broken = !!src && brokenSrc === src
  const flags = flagTexts(photo)
  return <figure className="grid content-start gap-1.5">
    {src && !broken
      ? <button type="button" onClick={open} aria-label={`${label}, xem ảnh lớn`}
        className="block overflow-hidden rounded-lg border bg-muted focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring">
        <img src={src} alt="" loading="lazy" className="aspect-4/3 w-full object-cover" onError={() => setBrokenSrc(src)} />
      </button>
      : <div className="grid aspect-4/3 place-items-center gap-1.5 rounded-lg border bg-muted/40 p-2 text-center text-xs text-muted-foreground">
        <ImageOff className="size-5" aria-hidden="true" />
        <span>Liên kết ảnh đã hết hạn hoặc không tải được.</span>
        <Button type="button" size="sm" variant="outline" onClick={() => { setBrokenSrc(null); refresh() }}>Tải lại ảnh</Button>
      </div>}
    <figcaption className="grid gap-1 text-xs text-muted-foreground">
      {photo.caption && <span className="break-words text-foreground">{photo.caption}</span>}
      <span>{photo.uploadedBy?.fullName ?? 'Không rõ người tải'} · {formatDateTime(photo.uploadedAt)}</span>
      {flags.map(flag => <span key={flag} className="flex w-fit items-start gap-1 rounded-md bg-status-warning px-1.5 py-0.5 text-status-warning-foreground">
        <TriangleAlert className="mt-px size-3.5 shrink-0" aria-hidden="true" />{flag}
      </span>)}
      {remove && <Button type="button" size="sm" variant="ghost" className={cn('w-fit px-2', TOUCH)} onClick={remove} aria-label={`Gỡ ảnh: ${label}`}>
        <X aria-hidden="true" />Gỡ ảnh
      </Button>}
    </figcaption>
  </figure>
}

/** Large view of the photos of a group, one at a time, with previous / next (buttons and arrow keys). */
function PhotoViewer({ photos, index, setIndex, close, title }: {
  photos: readonly WorkOrderAttachment[]; index: number; setIndex: (index: number) => void; close: () => void; title: string
}) {
  const photo = photos[index]
  const src = photoSrc(photo?.url) ?? photoSrc(photo?.thumbnailUrl)
  const flags = photo ? flagTexts(photo) : []
  const go = (delta: number) => setIndex((index + delta + photos.length) % photos.length)
  return <Dialog open onOpenChange={value => { if (!value) close() }}>
    <DialogContent className="top-1/2 max-h-[calc(100dvh-24px)] max-w-3xl -translate-y-1/2 overflow-y-auto"
      onKeyDown={event => { if (photos.length > 1 && event.key === 'ArrowRight') go(1); if (photos.length > 1 && event.key === 'ArrowLeft') go(-1) }}>
      <div className="flex items-center justify-between gap-3 border-b px-4 py-3">
        <DialogTitle className="text-base font-semibold">{title} · ảnh {index + 1}/{photos.length}</DialogTitle>
        <Button type="button" variant="ghost" size="icon-sm" aria-label="Đóng" onClick={close}><X aria-hidden="true" /></Button>
      </div>
      <div className="grid gap-3 p-4">
        {src ? <img src={src} alt={`${title}, ảnh ${index + 1}${photo?.caption ? `: ${photo.caption}` : ''}`} className="max-h-[65dvh] w-full rounded-md bg-muted object-contain" />
          : <p className="text-muted-foreground">Không hiển thị được ảnh này.</p>}
        <DialogDescription asChild><div className="grid gap-1 text-[13px] text-muted-foreground">
          {photo?.caption && <p className="break-words text-foreground">{photo.caption}</p>}
          <p>Tải lên: {photo?.uploadedBy?.fullName ?? 'Không rõ'} · {formatDateTime(photo?.uploadedAt)}</p>
          <p>Giờ chụp trong ảnh: {photo?.capturedAt ? formatDateTime(photo.capturedAt) : 'không có'}</p>
          {flags.map(flag => <p key={flag} className="flex items-start gap-1 text-status-warning-foreground"><TriangleAlert className="mt-0.5 size-3.5 shrink-0" aria-hidden="true" />{flag}</p>)}
        </div></DialogDescription>
        {photos.length > 1 && <div className="flex justify-between gap-2">
          <Button type="button" variant="outline" className={TOUCH} onClick={() => go(-1)}><ChevronLeft aria-hidden="true" />Ảnh trước</Button>
          <Button type="button" variant="outline" className={TOUCH} onClick={() => go(1)}>Ảnh sau<ChevronRight aria-hidden="true" /></Button>
        </div>}
      </div>
    </DialogContent>
  </Dialog>
}

/** A grid of photos with the large view. */
function PhotoGrid({ photos, title, empty, refresh, removable }: {
  photos: readonly WorkOrderAttachment[]; title: string; empty: ReactNode; refresh: () => void
  removable?: (photo: WorkOrderAttachment) => (() => void) | undefined
}) {
  const [shown, setShown] = useState<number | null>(null)
  if (!photos.length) return <p className="text-[13px] text-muted-foreground">{empty}</p>
  return <>
    <ul className="grid grid-cols-2 gap-3 sm:grid-cols-3 lg:grid-cols-4">
      {photos.map((photo, index) => <li key={photo.id ?? index}>
        <PhotoThumb photo={photo} label={`${title} ${index + 1}`} open={() => setShown(index)} remove={removable?.(photo)} refresh={refresh} />
      </li>)}
    </ul>
    {shown !== null && photos[shown] && <PhotoViewer photos={photos} index={shown} setIndex={setShown} close={() => setShown(null)} title={title} />}
  </>
}

/**
 * Pick or take a photo (phone camera via `capture="environment"`), see it, add an optional caption, upload. Errors are
 * announced (role="alert"); the chosen file is kept for a retry.
 */
export function PhotoUploader({ ticketId, phase, checklistItemId, label, uploaded, disabled }: {
  ticketId: string; phase: WorkOrderAttachmentPhase; checklistItemId?: string; label: string; uploaded: (reload: boolean) => void; disabled?: boolean
}) {
  const inputRef = useRef<HTMLInputElement>(null)
  const pickRef = useRef<HTMLButtonElement>(null)
  const [file, setFile] = useState<File | null>(null)
  const [caption, setCaption] = useState('')
  const [failure, setFailure] = useState('')
  const [pending, setPending] = useState(false)
  const captionId = useId()
  const preview = useMemo(() => (file ? URL.createObjectURL(file) : null), [file])
  useEffect(() => () => { if (preview) URL.revokeObjectURL(preview) }, [preview])
  function choose(next: File | undefined) {
    setFailure('')
    const problem = photoFileError(next)
    if (problem) { setFile(null); setFailure(problem); return }
    setFile(next ?? null)
  }
  function reset() { setFile(null); setCaption(''); setFailure(''); if (inputRef.current) inputRef.current.value = ''; requestAnimationFrame(() => pickRef.current?.focus()) }
  async function upload() {
    if (!file || pending) return
    const problem = captionError(caption)
    if (problem) { setFailure(problem); return }
    setPending(true); setFailure('')
    try {
      await workOrderEvidenceApi.uploadAttachment(ticketId, { file, phase, checklistItemId, caption: caption.trim() || undefined })
      toast.success('Đã tải ảnh lên', { description: label })
      reset(); uploaded(phase === 'CHECKLIST')
    } catch (error) {
      const shown = uploadError(error)
      setFailure(shown.message)
      if (shown.reload) uploaded(true)
    } finally { setPending(false) }
  }
  return <div className="grid gap-2">
    <input ref={inputRef} type="file" accept={PHOTO_ACCEPT} capture="environment" className="sr-only" tabIndex={-1} aria-hidden="true"
      onChange={event => choose(event.target.files?.[0])} />
    {!file && <Button ref={pickRef} type="button" variant="outline" className={cn('w-fit', TOUCH)} disabled={disabled || pending} onClick={() => inputRef.current?.click()}>
      <Camera aria-hidden="true" />Chụp hoặc chọn ảnh<span className="sr-only">: {label}</span>
    </Button>}
    {file && <div className="grid gap-2 rounded-lg border bg-muted/30 p-3 sm:grid-cols-[160px_1fr]">
      {preview && <img src={preview} alt={`Ảnh vừa chọn cho ${label.toLowerCase()}`} className="aspect-4/3 w-full rounded-md object-cover" />}
      <div className="grid content-start gap-2">
        <label htmlFor={captionId} className="text-[13px] font-medium">Chú thích (không bắt buộc)</label>
        <Input id={captionId} value={caption} maxLength={CAPTION_MAX} className="max-sm:h-11 max-sm:text-base" aria-describedby={`${captionId}-hint`}
          onChange={event => setCaption(event.target.value)} />
        <small id={`${captionId}-hint`} className="text-xs text-muted-foreground">{caption.trim().length}/{CAPTION_MAX} ký tự.</small>
        <div className="flex flex-wrap gap-2">
          <Button type="button" className={TOUCH} disabled={pending} onClick={upload}>{pending ? 'Đang tải lên…' : 'Tải ảnh lên'}</Button>
          <Button type="button" variant="outline" className={TOUCH} disabled={pending} onClick={reset}>Bỏ ảnh này</Button>
        </div>
      </div>
    </div>}
    {failure && <p role="alert" className={ERROR_BOX}>{failure}</p>}
  </div>
}

// ---- "Bằng chứng" (Staff while IN_PROGRESS; read-only afterwards)

/**
 * Photos at the machine, before and after, with what each type needs, the 15-photo limit and what is still missing
 * before "Gửi duyệt". Only the assignee (or a manager acting for them) adds photos, only the uploader takes one off.
 */
export function EvidencePanel({ ticket, viewer, attachments, changed }: {
  ticket: WorkOrder; viewer: TicketViewer; attachments: AttachmentsState; changed: () => void
}) {
  const [busy, setBusy] = useState(false)
  const [failure, setFailure] = useState('')
  if (!hasEvidence(ticket)) return null
  const editable = mayAddEvidence(ticket, viewer)
  const list = attachments.data
  const groups = groupPhotos(list)
  const total = list?.length ?? 0
  const full = total >= EVIDENCE_MAX
  const missing = list ? missingEvidence(ticket, list) : []
  const photoMissing = missing.filter(item => item.phase)
  const stale = list ? staleMachinePhotos(ticket, list) : 0
  const refresh = () => attachments.reload()
  async function remove(photo: WorkOrderAttachment) {
    if (busy || !photo.id) return
    setBusy(true); setFailure('')
    try {
      await workOrderEvidenceApi.removeAttachment(ticket.id!, photo.id)
      toast.success('Đã gỡ ảnh', { description: `${phaseLabel(photo.phase)}. Ảnh vẫn được lưu để đối chiếu nhưng không còn tính vào phiếu.` })
      refresh(); if (photo.phase === 'CHECKLIST') changed()
    } catch (error) {
      const shown = removeError(error)
      setFailure(shown.message)
      if (shown.reload) { refresh(); changed() }
    } finally { setBusy(false) }
  }
  const removable = (photo: WorkOrderAttachment) => mayRemovePhoto(photo, ticket, viewer) ? () => { void remove(photo) } : undefined
  return <section className={PANEL} aria-labelledby="ticket-evidence">
    <h2 id="ticket-evidence" className={cn(HEADING, 'flex flex-wrap items-baseline justify-between gap-2')}>
      <span>Bằng chứng</span>
      {list && <span className="text-[13px] font-normal text-muted-foreground">{total}/{EVIDENCE_MAX} ảnh</span>}
    </h2>
    {editable && <p className={HINT}>Chụp ảnh bằng camera điện thoại tại máy. Mỗi phiếu tối đa {EVIDENCE_MAX} ảnh, JPEG hoặc PNG, tối đa 10 MB. Ảnh chỉ quản trị viên và người làm phiếu xem được.</p>}
    {attachments.error && !list
      ? unavailable(attachments.error)
        ? <p role="status" className="text-[13px] text-muted-foreground">Máy chủ chưa hỗ trợ ảnh bằng chứng cho phiếu này.</p>
        : <ErrorState error={attachments.error} retry={attachments.reload} />
      : !list ? <Loading label="Đang tải ảnh bằng chứng…" rows={2} />
      : <div className="grid gap-5">
        {editable && (photoMissing.length
          ? <div role="status" className={WARN_BOX}>
            <p className="font-medium">Còn thiếu trước khi gửi duyệt:</p>
            <ul className="mt-1 list-disc pl-5">{photoMissing.map(item => <li key={item.code}>{item.text}</li>)}</ul>
          </div>
          : <p role="status" className={cn(OK_BOX, 'flex items-center gap-2')}><CircleCheck className="size-4 shrink-0" aria-hidden="true" />Đã đủ ảnh theo loại phiếu.</p>)}
        {full && editable && <p role="status" className={WARN_BOX}>Phiếu đã có đủ {EVIDENCE_MAX} ảnh. Gỡ bớt ảnh không cần (chỉ ảnh do bạn tải) nếu muốn thêm ảnh khác.</p>}
        {EVIDENCE_PHASES.map(phase => <PhaseGroup key={phase} phase={phase} ticket={ticket} photos={groups[phase]} editable={editable && !full}
          counted={countedPhotos(ticket, list, phase)} stale={phase === 'AT_MACHINE' ? stale : 0} refresh={refresh} removable={editable ? removable : undefined}
          uploaded={reload => { refresh(); if (reload) changed() }} />)}
        {failure && <p role="alert" className={ERROR_BOX}>{failure}</p>}
      </div>}
  </section>
}

function PhaseGroup({ phase, ticket, photos, editable, counted, stale, refresh, removable, uploaded }: {
  phase: EvidencePhase; ticket: WorkOrder; photos: readonly WorkOrderAttachment[]; editable: boolean; counted: number; stale: number
  refresh: () => void; removable?: (photo: WorkOrderAttachment) => (() => void) | undefined; uploaded: (reload: boolean) => void
}) {
  const need = minPhotos(ticket.type, phase)
  const id = `evidence-${phase}`
  return <div role="group" aria-labelledby={id} className="grid gap-2 border-t pt-4 first:border-t-0 first:pt-0">
    <h3 id={id} className="flex flex-wrap items-baseline gap-x-2 text-[14px] font-semibold">
      {PHASE_LABELS[phase]}
      <span className="text-[13px] font-normal text-muted-foreground">{need ? `cần ít nhất ${need} · đã có ${counted}` : `không bắt buộc · đã có ${photos.length}`}</span>
    </h3>
    <p className="text-[13px] text-muted-foreground">{PHASE_HINTS[phase]}</p>
    {stale > 0 && <p className="text-[13px] text-status-warning-foreground">{stale} ảnh tại máy được tải trước lần làm này hoặc không phải của người được giao nên không được tính.</p>}
    <PhotoGrid photos={photos} title={PHASE_LABELS[phase]} empty="Chưa có ảnh." refresh={refresh} removable={removable} />
    {editable && <PhotoUploader ticketId={ticket.id!} phase={phase} label={PHASE_LABELS[phase]} uploaded={uploaded} />}
  </div>
}

// ---- checklist

/**
 * The checklist of the work order: tick / untick with a note while IN_PROGRESS (assignee), a photo for items that need
 * one; managers edit the list while OPEN / ASSIGNED. Hidden when there is no checklist and nobody may add one.
 */
export function ChecklistPanel({ ticket, viewer, attachments, changed }: {
  ticket: WorkOrder; viewer: TicketViewer; attachments: AttachmentsState; changed: () => void
}) {
  const [editing, setEditing] = useState(false)
  const items = [...(ticket.checklist ?? [])].sort((a, b) => (a.position ?? 0) - (b.position ?? 0))
  const editable = mayEditChecklist(ticket, viewer)
  if (!items.length && !editable) return null
  const executes = mayAddEvidence(ticket, viewer)
  const done = items.filter(item => item.checked).length
  return <section className={PANEL} aria-labelledby="ticket-checklist">
    <h2 id="ticket-checklist" className={cn(HEADING, 'flex flex-wrap items-center justify-between gap-2')}>
      <span className="flex items-center gap-2"><ListChecks className="size-4" aria-hidden="true" />Danh sách kiểm tra</span>
      {items.length > 0 && <span className="text-[13px] font-normal text-muted-foreground">{done}/{items.length} mục đã đánh dấu</span>}
    </h2>
    {editable && <div className="mb-3 flex flex-wrap items-center gap-2">
      <p className="text-[13px] text-muted-foreground">Sửa được tới khi nhân viên bắt đầu phiếu.</p>
      <Button type="button" variant="outline" size="sm" className={TOUCH} data-focus-key={`ticket-checklist-${ticket.id}`} onClick={() => setEditing(true)}>
        {items.length ? 'Sửa danh sách kiểm tra' : 'Thêm danh sách kiểm tra'}
      </Button>
    </div>}
    {!items.length
      ? <p className="text-[13px] text-muted-foreground">Phiếu chưa có danh sách kiểm tra. Thêm các mục nhân viên phải làm và đánh dấu tại máy (mục nào cần ảnh thì chọn “Cần ảnh”).</p>
      : <ol className="grid gap-3">
        {items.map(item => <ChecklistItemRow key={item.id} ticket={ticket} item={item} executes={executes} attachments={attachments} changed={changed} />)}
      </ol>}
    {!executes && ticket.status === 'ASSIGNED' && items.length > 0 && <p className={cn(HINT, 'mt-3!')}>Đánh dấu được sau khi bắt đầu phiếu.</p>}
    {editing && <ChecklistEditorSheet ticket={ticket} close={() => setEditing(false)} changed={changed} />}
  </section>
}

function ChecklistItemRow({ ticket, item, executes, attachments, changed }: {
  ticket: WorkOrder; item: WorkOrderChecklistItem; executes: boolean; attachments: AttachmentsState; changed: () => void
}) {
  const [note, setNote] = useState(item.note ?? '')
  // The saved note changed on the server (after a save or a reload): show it.
  const [savedNote, setSavedNote] = useState(item.note)
  if (savedNote !== item.note) { setSavedNote(item.note); setNote(item.note ?? '') }
  const [pending, setPending] = useState(false)
  const [failure, setFailure] = useState('')
  const noteId = useId()
  const photos = photosOfItem(attachments.data, item.id)
  const photoCount = attachments.data ? photos.length : (item.photoCount ?? 0)
  async function save(checked: boolean) {
    if (pending || !item.id) return
    const text = note.trim()
    if (text.length > CHECK_NOTE_MAX) { setFailure(`Ghi chú tối đa ${CHECK_NOTE_MAX} ký tự.`); return }
    setPending(true); setFailure('')
    try {
      await workOrderEvidenceApi.checkItem(ticket.id!, item.id, text ? { checked, note: text } : { checked })
      changed()
    } catch (error) {
      const shown = checkError(error)
      setFailure(shown.message)
      if (shown.reload) changed()
    } finally { setPending(false) }
  }
  const required = item.required !== false
  return <li className="grid gap-2 rounded-lg border px-3.5 py-3">
    <label className="flex items-start gap-2.5 text-[14px]">
      <input type="checkbox" className={CHECK} checked={!!item.checked} disabled={!executes || pending} onChange={event => { void save(event.target.checked) }} />
      <span className="grid gap-0.5">
        <span className={cn('break-words', item.checked && 'text-muted-foreground')}>{item.position ? `${item.position}. ` : ''}{item.label}</span>
        <span className="text-xs text-muted-foreground">
          {required ? 'Bắt buộc' : 'Không bắt buộc'}{item.photoRequired ? ` · cần ảnh (đã có ${photoCount})` : ''}
          {item.checked && item.checkedAt ? ` · đã đánh dấu bởi ${item.checkedBy?.fullName ?? 'không rõ'} lúc ${formatDateTime(item.checkedAt)}` : ''}
        </span>
      </span>
    </label>
    {!executes && item.note && <p className="text-[13px] whitespace-pre-wrap break-words"><span className="text-muted-foreground">Ghi chú: </span>{item.note}</p>}
    {executes && <div className="grid gap-1.5 sm:grid-cols-[1fr_auto] sm:items-end">
      <div className="grid gap-1">
        <label htmlFor={noteId} className="text-[13px] font-medium">Ghi chú cho mục này (không bắt buộc)</label>
        <Input id={noteId} value={note} maxLength={CHECK_NOTE_MAX} className="max-sm:h-11 max-sm:text-base" onChange={event => setNote(event.target.value)} />
      </div>
      <Button type="button" variant="outline" className={TOUCH} disabled={pending || note.trim() === (item.note ?? '').trim()} onClick={() => { void save(!!item.checked) }}>Lưu ghi chú</Button>
    </div>}
    {(item.photoRequired || photos.length > 0) && <PhotoGrid photos={photos} title={`Ảnh mục “${item.label ?? ''}”`} empty={item.photoRequired ? 'Mục này cần ít nhất 1 ảnh.' : 'Chưa có ảnh.'}
      refresh={attachments.reload} />}
    {executes && item.photoRequired && <PhotoUploader ticketId={ticket.id!} phase="CHECKLIST" checklistItemId={item.id} label={`Ảnh mục “${item.label ?? ''}”`}
      uploaded={() => { attachments.reload(); changed() }} />}
    {failure && <p role="alert" className={ERROR_BOX}>{failure}</p>}
  </li>
}

/**
 * Managers replace the whole checklist (0..30 items) while OPEN / ASSIGNED, with the version: add, take out, reorder,
 * label, required, needs a photo. A stale version closes the sheet and reloads.
 */
function ChecklistEditorSheet({ ticket, close, changed }: { ticket: WorkOrder; close: () => void; changed: () => void }) {
  const [rows, setRows] = useState<ChecklistRow[]>(() => checklistRows(ticket.checklist))
  const form = useForm<Record<string, string>>({})
  const listRef = useRef<HTMLOListElement>(null)
  const update = (key: string, patch: Partial<ChecklistRow>) => {
    setRows(previous => previous.map(row => (row.key === key ? { ...row, ...patch } : row)))
    if (patch.label !== undefined) form.setErrors(previous => ({ ...previous, [rowField(key)]: '' }))
  }
  const add = () => {
    const row = newChecklistRow()
    setRows(previous => [...previous, row])
    requestAnimationFrame(() => listRef.current?.querySelector<HTMLInputElement>(`[data-row="${row.key}"]`)?.focus())
  }
  const move = (index: number, delta: -1 | 1, key: string, direction: string) => {
    setRows(previous => moveRow(previous, index, delta))
    requestAnimationFrame(() => listRef.current?.querySelector<HTMLButtonElement>(`[data-move="${key}-${direction}"]:not(:disabled)`)?.focus())
  }
  return <FormSheet title={ticket.checklist?.length ? 'Sửa danh sách kiểm tra' : 'Thêm danh sách kiểm tra'} submitLabel="Lưu danh sách" close={close}
    successMessage="Đã lưu danh sách kiểm tra" successDescription={`${ticket.code ?? ''} · ${rows.length} mục`}
    description={`Nhân viên đánh dấu từng mục tại máy; mục bắt buộc phải đánh dấu, mục cần ảnh phải có ảnh trước khi gửi duyệt. Tối đa ${CHECKLIST_MAX_ITEMS} mục. Lưu sẽ thay toàn bộ danh sách cũ.`}
    onSubmit={async () => {
      const { body, errors } = checklistBody(rows, ticket.version)
      if (!body) form.fail(errors ?? {})
      try { await workOrderEvidenceApi.replaceChecklist(ticket.id!, body!) } catch (error) {
        const fields = checklistFieldErrors(error, rows)
        if (Object.keys(fields).length) form.fail(fields)
        const shown = checklistSaveError(error)
        if (shown.reload) { close(); changed(); toast.error(shown.message, { description: ticket.code ?? undefined }) }
        throw new Error(shown.message)
      }
      changed()
    }}>
    {form.errors.items && <p role="alert" className={cn(ERROR_BOX, 'mb-3')}>{form.errors.items}</p>}
    {rows.length === 0 && <p className="mb-3 text-[13px] text-muted-foreground">Chưa có mục nào. Lưu danh sách rỗng nghĩa là phiếu không có danh sách kiểm tra.</p>}
    <ol ref={listRef} className="mb-4 grid gap-3">
      {rows.map((row, index) => <li key={row.key} className="grid gap-2 rounded-lg border px-3 py-2.5">
        <FormField label={`Mục ${index + 1}`} required error={form.errors[rowField(row.key)] || undefined} hint={`${row.label.trim().length}/${CHECKLIST_LABEL_MAX} ký tự.`}>
          <Input data-row={row.key} value={row.label} maxLength={CHECKLIST_LABEL_MAX} className="max-sm:h-11 max-sm:text-base" onChange={event => update(row.key, { label: event.target.value })} />
        </FormField>
        <div className="flex flex-wrap items-center gap-x-4 gap-y-2 text-[13px]">
          <label className="flex items-center gap-2"><input type="checkbox" className={CHECK} checked={row.required} onChange={event => update(row.key, { required: event.target.checked })} />Bắt buộc</label>
          <label className="flex items-center gap-2"><input type="checkbox" className={CHECK} checked={row.photoRequired} onChange={event => update(row.key, { photoRequired: event.target.checked })} />Cần ảnh</label>
          <span className="ml-auto flex gap-1">
            <Button type="button" size="icon-sm" variant="outline" className="max-sm:size-11" data-move={`${row.key}-up`} disabled={index === 0} aria-label={`Đưa mục ${index + 1} lên trên`} onClick={() => move(index, -1, row.key, 'up')}><ArrowUp aria-hidden="true" /></Button>
            <Button type="button" size="icon-sm" variant="outline" className="max-sm:size-11" data-move={`${row.key}-down`} disabled={index === rows.length - 1} aria-label={`Đưa mục ${index + 1} xuống dưới`} onClick={() => move(index, 1, row.key, 'down')}><ArrowDown aria-hidden="true" /></Button>
            <Button type="button" size="sm" variant="ghost" className={TOUCH} aria-label={`Bỏ mục ${index + 1} khỏi danh sách`} onClick={() => setRows(previous => previous.filter(item => item.key !== row.key))}><X aria-hidden="true" />Bỏ mục</Button>
          </span>
        </div>
      </li>)}
    </ol>
    <Button type="button" variant="outline" className={TOUCH} disabled={rows.length >= CHECKLIST_MAX_ITEMS} onClick={add}><Plus aria-hidden="true" />Thêm mục</Button>
  </FormSheet>
}

// ---- review (WORK_ORDER_REVIEW, PENDING_REVIEW)

/**
 * What a reviewer needs (GET /review): result, what is still missing now, photos by group, checklist with its photos,
 * the machine's activity during the work, earlier rejections; then "Duyệt" (optional note) or "Trả lại" (reason).
 */
export function ReviewPanel({ ticket, changed }: { ticket: WorkOrder; changed: () => void }) {
  const state = useApi(signal => workOrderEvidenceApi.review(ticket.id!, signal), `${ticket.id}|review|${ticket.version ?? ''}`, { pollMs: URL_REFRESH_MS })
  const [decision, setDecision] = useState<'approve' | 'reject' | null>(null)
  const review = state.data
  if (state.error && !review) {
    const forbidden = state.error instanceof ApiError && state.error.status === 403
    return <section className={PANEL} aria-labelledby="ticket-review">
      <h2 id="ticket-review" className={HEADING}>Duyệt phiếu</h2>
      {forbidden ? <p role="alert" className={WARN_BOX}>{REVIEW_FORBIDDEN}</p>
        : unavailable(state.error) ? <p role="status" className="text-[13px] text-muted-foreground">Máy chủ chưa cung cấp màn duyệt cho phiếu này. Tải lại trang sau.</p>
        : <ErrorState error={state.error} retry={state.reload} />}
    </section>
  }
  if (!review) return <section className={PANEL} aria-labelledby="ticket-review"><h2 id="ticket-review" className={HEADING}>Duyệt phiếu</h2><Loading label="Đang tải nội dung cần duyệt…" rows={4} /></section>
  const order = review.workOrder ?? ticket
  const missing = reviewMissingLines(review.missingEvidence)
  const groups = review.attachments ?? {}
  const rows = activityRows(review.machineActivity)
  const rejections = review.previousRejections ?? []
  const version = order.version ?? ticket.version
  return <section className={PANEL} aria-labelledby="ticket-review">
    <h2 id="ticket-review" className={HEADING}>Duyệt phiếu</h2>
    <p className={HINT}>Nộp bởi {order.submittedBy?.fullName ?? order.completedBy?.fullName ?? 'nhân viên'} lúc {formatDateTime(order.submittedAt)}. Xem ảnh (ảnh tại máy phải thấy nhãn mã máy hoặc màn hình), danh sách kiểm tra và hoạt động của máy rồi quyết định.</p>
    <div className="grid gap-5">
      <div className="grid gap-1 text-[14px]">
        <h3 className="text-[14px] font-semibold">Kết quả nhân viên ghi</h3>
        <p className="whitespace-pre-wrap break-words">{order.resultNote || '—'}</p>
      </div>
      {missing.length
        ? <div role="status" className={WARN_BOX}><p className="font-medium">Bằng chứng chưa đạt theo quy tắc hiện tại:</p>
          <ul className="mt-1 list-disc pl-5">{missing.map(line => <li key={line}>{line}</li>)}</ul></div>
        : <p className={cn(OK_BOX, 'flex items-center gap-2')}><CircleCheck className="size-4 shrink-0" aria-hidden="true" />Đủ bằng chứng theo quy tắc.</p>}
      {(['atMachine', 'before', 'after'] as const).map(key => {
        const phase = key === 'atMachine' ? 'AT_MACHINE' : key === 'before' ? 'BEFORE' : 'AFTER'
        return <div key={key} role="group" aria-labelledby={`review-${key}`} className="grid gap-2 border-t pt-4">
          <h3 id={`review-${key}`} className="text-[14px] font-semibold">{PHASE_LABELS[phase]} <span className="font-normal text-muted-foreground">· {groups[key]?.length ?? 0} ảnh</span></h3>
          <PhotoGrid photos={groups[key] ?? []} title={PHASE_LABELS[phase]} empty="Không có ảnh." refresh={state.reload} />
        </div>
      })}
      <ReviewChecklist review={review} refresh={state.reload} />
      <div role="group" aria-labelledby="review-activity" className="grid gap-2 border-t pt-4">
        <h3 id="review-activity" className="text-[14px] font-semibold">Hoạt động của máy trong lúc làm</h3>
        <p className="text-[13px] text-muted-foreground">Từ {formatDateTime(review.machineActivity?.from)} đến {review.machineActivity?.to ? formatDateTime(review.machineActivity.to) : 'nay'}.</p>
        {rows.length
          // Scrolls sideways on a phone: focusable so the keyboard can scroll it (axe scrollable-region-focusable).
          ? <div className="overflow-x-auto rounded-md focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring" tabIndex={0} role="region"
            aria-label="Bảng hoạt động của máy, cuộn ngang"><table className="w-full min-w-[480px] text-left text-[13px]">
            <caption className="sr-only">Lệnh bảo trì và sự kiện máy trong lúc làm phiếu</caption>
            <thead className="text-muted-foreground"><tr><th scope="col" className="py-1.5 pr-3 font-medium">Thời điểm</th><th scope="col" className="py-1.5 pr-3 font-medium">Hoạt động</th><th scope="col" className="py-1.5 font-medium">Chi tiết</th></tr></thead>
            <tbody>{rows.map(row => <tr key={row.key} className="border-t"><td className="py-1.5 pr-3 whitespace-nowrap">{row.at}</td><td className="py-1.5 pr-3">{row.what}</td><td className="py-1.5 break-words font-mono text-xs">{row.detail}</td></tr>)}</tbody>
          </table></div>
          : <p className="text-[13px] text-muted-foreground">Máy không ghi nhận lệnh bảo trì hay sự kiện nào trong khoảng này.</p>}
      </div>
      {rejections.length > 0 && <div role="group" aria-labelledby="review-rejections" className="grid gap-2 border-t pt-4">
        <h3 id="review-rejections" className="text-[14px] font-semibold">Các lần trả lại trước</h3>
        <ol className="grid gap-2 text-[13px]">{rejections.map((rejection, index) => <li key={index} className="border-l-2 pl-3">
          <span className="text-muted-foreground">{rejection.reviewer?.fullName ?? 'Quản trị viên'} · {formatDateTime(rejection.rejectedAt)}</span>
          <p className="whitespace-pre-wrap break-words">{rejection.reason}</p>
        </li>)}</ol>
      </div>}
      <div className="flex flex-wrap gap-2 border-t pt-4">
        <Button type="button" className={TOUCH} data-focus-key={`ticket-approve-${ticket.id}`} onClick={() => setDecision('approve')}>Duyệt</Button>
        <Button type="button" variant="outline" className={TOUCH} data-focus-key={`ticket-reject-${ticket.id}`} onClick={() => setDecision('reject')}>Trả lại</Button>
      </div>
    </div>
    {decision && <DecisionSheet kind={decision} ticket={order} version={version} close={() => setDecision(null)} changed={() => { state.reload(); changed() }} />}
  </section>
}

function ReviewChecklist({ review, refresh }: { review: WorkOrderReview; refresh: () => void }) {
  const items = review.checklist ?? []
  if (!items.length) return null
  return <div role="group" aria-labelledby="review-checklist" className="grid gap-2 border-t pt-4">
    <h3 id="review-checklist" className="text-[14px] font-semibold">Danh sách kiểm tra</h3>
    <ol className="grid gap-3">{items.map((entry, index) => {
      const item = entry.item ?? {}
      return <li key={item.id ?? index} className="grid gap-1.5 rounded-lg border px-3.5 py-3 text-[14px]">
        <p className="flex items-start gap-2">
          <span aria-hidden="true" className={cn('mt-0.5 grid size-5 shrink-0 place-items-center rounded border text-xs', item.checked ? 'bg-primary text-primary-foreground' : 'bg-card')}>{item.checked ? '✓' : ''}</span>
          <span className="break-words">{item.position ? `${item.position}. ` : ''}{item.label}<span className="sr-only">{item.checked ? ': đã đánh dấu' : ': chưa đánh dấu'}</span></span>
        </p>
        <p className="text-xs text-muted-foreground">{item.required !== false ? 'Bắt buộc' : 'Không bắt buộc'}{item.photoRequired ? ' · cần ảnh' : ''}{item.checked && item.checkedAt ? ` · ${item.checkedBy?.fullName ?? ''} lúc ${formatDateTime(item.checkedAt)}` : item.checked ? '' : ' · chưa đánh dấu'}</p>
        {item.note && <p className="text-[13px] whitespace-pre-wrap break-words"><span className="text-muted-foreground">Ghi chú: </span>{item.note}</p>}
        {((entry.photos?.length ?? 0) > 0 || item.photoRequired) && <PhotoGrid photos={entry.photos ?? []} title={`Ảnh mục “${item.label ?? ''}”`} empty="Không có ảnh." refresh={refresh} />}
      </li>
    })}</ol>
  </div>
}

/** "Duyệt" (note optional) or "Trả lại" (reason required), with the version the reviewer looked at. */
function DecisionSheet({ kind, ticket, version, close, changed }: { kind: 'approve' | 'reject'; ticket: WorkOrder; version: number | undefined; close: () => void; changed: () => void }) {
  const form = useForm({ text: '' })
  const text = form.values.text
  const approve = kind === 'approve'
  const limit = approve ? REVIEW_LIMITS.note : REVIEW_LIMITS.reason
  return <FormSheet title={approve ? 'Duyệt phiếu' : 'Trả lại phiếu'} submitLabel={approve ? 'Duyệt' : 'Trả lại'} close={close} onFieldErrors={form.setErrors}
    successMessage={approve ? 'Đã duyệt phiếu' : 'Đã trả lại phiếu'} successDescription={`${ticket.code ?? ''} · máy ${ticket.machineCode ?? ''}`}
    description={approve
      ? 'Phiếu chuyển sang Hoàn tất: cảnh báo liên kết được đóng, lịch bảo trì tính hạn kế tiếp, người làm nhận thông báo. Máy vẫn ở Bảo trì cho tới khi quản trị viên bật lại.'
      : 'Phiếu quay về Đang thực hiện; người được giao nhận thông báo kèm lý do và phải chụp ảnh tại máy mới trước khi gửi duyệt lại.'}
    onSubmit={async () => {
      const result = approve ? approveBody(text, version) : rejectBody(text, version)
      if (!result.body) form.fail({ text: result.error ?? '' })
      try {
        if (approve) await workOrderEvidenceApi.approve(ticket.id!, result.body as Parameters<typeof workOrderEvidenceApi.approve>[1])
        else await workOrderEvidenceApi.reject(ticket.id!, result.body as Parameters<typeof workOrderEvidenceApi.reject>[1])
      } catch (error) {
        if (error instanceof ApiError && error.status === 400 && Object.keys(error.fieldErrors).length) {
          throw new ValidationError({ text: approve ? `Ghi chú tối đa ${limit} ký tự.` : 'Lý do trả lại không hợp lệ (bắt buộc, tối đa 1000 ký tự).' })
        }
        const shown = reviewActionError(error)
        if (shown.reload) { close(); changed(); toast.error(shown.message, { description: ticket.code ?? undefined }) }
        throw new Error(shown.message)
      }
      changed()
    }}>
    <FormField label={approve ? 'Ghi chú duyệt (không bắt buộc)' : 'Lý do trả lại'} required={!approve} error={form.errors.text}
      hint={`${approve ? 'Ví dụ “Ảnh rõ, đúng máy”.' : 'Nói rõ cần làm lại gì, ví dụ “Ảnh tại máy không thấy mã máy, chụp lại”.'} ${text.trim().length}/${limit} ký tự.`}>
      <Textarea value={text} maxLength={limit} className="max-sm:text-base" onChange={event => form.set('text')(event.target.value)} />
    </FormField>
  </FormSheet>
}
