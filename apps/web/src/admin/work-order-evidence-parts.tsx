// Screens of the work order evidence (backend #82, docs/work-order-evidence.md): photos with a large view (also used by
// "Hồ sơ làm việc") and the checklist (tick, note, photo per item; managers edit it until the check-in). The check-in and
// check-out photos are taken in their own dialogs (V33, check-photos.tsx); the review step is gone. Rules live in
// work-order-evidence.ts. Photos are signed links that expire after 5 minutes: the list is read again every
// 4 minutes and whenever a picture fails to load. Nothing here deletes a work order; a photo is only "gỡ" by its uploader.
import { useEffect, useId, useMemo, useRef, useState } from 'react'
import type { ReactNode } from 'react'
import { ArrowDown, ArrowUp, Camera, ChevronLeft, ChevronRight, ImageOff, ListChecks, Plus, TriangleAlert, X } from 'lucide-react'
import { toast } from 'sonner'
import { workOrderEvidenceApi } from '../api/resources.ts'
import type { WorkOrder, WorkOrderAttachment, WorkOrderAttachmentPhase, WorkOrderChecklistItem } from '../api/resources.ts'
import { Button } from '../components/ui/button.tsx'
import { Dialog, DialogContent, DialogDescription, DialogTitle } from '../components/ui/dialog.tsx'
import { FormField } from '../components/ui/form-field.tsx'
import { Input } from '../components/ui/input.tsx'
import { cn } from '../lib/cn.ts'
import { formatDateTime } from '../lib/format.ts'
import { FormSheet, useForm } from './kit.tsx'
import { HEADING, HINT, PANEL } from './payment-parts.tsx'
import type { TicketViewer } from './tickets.ts'
import type { AttachmentsState } from './work-order-evidence-hooks.ts'
import {
  CAPTION_MAX, CHECKLIST_LABEL_MAX, CHECKLIST_MAX_ITEMS, CHECK_NOTE_MAX, PHOTO_ACCEPT, captionError, checkError, checklistBody, checklistFieldErrors, checklistRows, checklistSaveError, flagTexts, mayAddEvidence, mayEditChecklist, moveRow, newChecklistRow, photoFileError,
  photoSrc, photosOfItem, rowField, uploadError,
} from './work-order-evidence.ts'
import type { ChecklistRow } from './work-order-evidence.ts'

const ERROR_BOX = 'rounded-lg border border-destructive/30 bg-destructive/8 px-3.5 py-2.5 text-[13px] text-destructive'
const CHECK = 'mt-0.5 size-5 shrink-0 accent-primary focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring'
const TOUCH = 'max-sm:h-11'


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

/** A grid of photos with the large view (also the check-in / check-out photos of "Hồ sơ làm việc"). */
export function PhotoGrid({ photos, title, empty, refresh, removable }: {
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
