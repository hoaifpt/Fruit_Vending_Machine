// Pieces shared by the work order screens (FE 7.1): the next-step buttons, the create / edit / assign / unassign / accept /
// decline / check-in / note / check-out / cancel dialogs, the history and the due time. No delete anywhere: a work order
// only moves forward (OPEN → ASSIGNED → ACCEPTED → IN_PROGRESS → DONE, V33) or is cancelled with a reason; check-in and
// check-out cannot be sent without their photos. Edit, assign, unassign and cancel send the
// version last read; a stale one closes the dialog, reloads and says "Phiếu vừa bị người khác thay đổi, đã tải lại".
import { useState } from 'react'
import { ArrowRight, CircleX, UserMinus, UserPlus } from 'lucide-react'
import { toast } from 'sonner'
import { ApiError } from '../api/client.ts'
import { restockApi, slotsApi, workOrderEvidenceApi, workOrdersApi } from '../api/resources.ts'
import type { Slot, WorkOrder, WorkOrderEvent } from '../api/resources.ts'
import { Button } from '../components/ui/button.tsx'
import { DateTimeFields } from '../components/ui/date-time-input.tsx'
import { FormField } from '../components/ui/form-field.tsx'
import { Input, NativeSelect, Textarea } from '../components/ui/input.tsx'
import { cn } from '../lib/cn.ts'
import { formatDateTime } from '../lib/format.ts'
import { navigate } from '../lib/router.ts'
import { ConfirmDialog, FormSheet, Link, OpenButton, useForm } from './kit.tsx'
import { alertHeadline } from './alerts.ts'
import { optionLabel, useMachineBlock, useMachineOptions, useProductOptions, useStaffOptions } from './options.ts'
import { StaffCombobox } from './staff-combobox.tsx'
import { parseBoxCount } from './inventory-load.ts'
import { LineSupply } from './line-supply.tsx'
import { workPath } from './ticket-work.ts'
import { EMPTY_COLUMN_LABEL, NEW_LINE, manualRestockLines, planConflictText, restockPath, suggestedPlan } from './restock.ts'
import type { LineValues } from './restock.ts'
import { errorMessage, useApi } from './useApi.ts'
import { useSession } from './useSession.ts'
import {
  CREATABLE_TICKET_TYPE_OPTIONS, NEW_TICKET, PRIORITY_OPTIONS, TICKETS_PATH, CHECK_OUT_MAX_PHOTOS, STALE_TEXT, TICKETS_MISSING, TICKET_LIMITS, actionLabel, assigneeText, cancelBody, checkOutErrors, declineError,
  createTicketBody, editValues, errorCode, isStale, nextActions, noteText, priorityLabel, ticketActionError, ticketSteps, ticketTypeLabel,
  ticketsAvailability, updateTicketBody, validateEdit, validateTicket,
} from './tickets.ts'
import type { EditValues, TicketAction, TicketScreen, TicketValues, TicketViewer } from './tickets.ts'
import { PhotoPicker } from './check-photos.tsx'
import { ChecklistEditor } from './checklist-editor.tsx'
import { checklistBody, validateChecklist } from './maintenance-schedules.ts'
import type { ChecklistDraftItem } from './maintenance-schedules.ts'
import { TASK_LIMIT, TASK_TYPE_HELP, taskTypesFor, TASK_TYPE_LABELS, cancelColumnWarning, operateWarning, taskErrorText } from './work-order-tasks.ts'
import type { WorkOrderTaskInput } from '../api/resources.ts'

const summary = (ticket: WorkOrder) => `${ticket.code ?? ticketTypeLabel(ticket.type)} · máy ${ticket.machineCode}`
const TOUCH = 'max-sm:h-11'
const CHECK = 'mt-0.5 size-4 shrink-0 accent-primary focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring'

export interface TicketActionState { action: TicketAction; ticket: WorkOrder }

/** Row colours: red gives the work up, amber changes who does it, green moves it forward. */
const STOPS = new Set<string>(['cancel', 'decline'])
const CHANGES = new Set<string>(['assign', 'unassign'])

/**
 * Only the valid next step(s) for this viewer and status (nextActions); nothing when there is none. The first button's
 * `data-focus-key` names the work order's next step, so after an action focus lands on the new next step.
 */
export function TicketActionButtons({ ticket, viewer, open, where }: {
  ticket: WorkOrder; viewer: TicketViewer; open: (state: TicketActionState) => void; where: TicketScreen
}) {
  const actions = nextActions(ticket, viewer)
  if (!actions.length) return null
  const list = where === 'list'
  const buttons = actions.map((action, index) => {
    const label = actionLabel(action, ticket)
    const Icon = STOPS.has(action) ? CircleX : action === 'unassign' ? UserMinus : action === 'assign' ? UserPlus : ArrowRight
    const primary = index === 0 && action !== 'cancel' && action !== 'decline' && where === 'detail'
    // FE 7.2: a RESTOCK work order is checked in and out on the restock screen (old bowls, loads, gates, variances).
    if (action === 'restock' || action === 'work') return <Button key={index === 0 ? 'next' : action} asChild size={where === 'list' ? 'sm' : 'default'} className={TOUCH} variant={list ? 'confirm' : primary ? 'default' : 'outline'}>
      <Link to={action === 'restock' ? restockPath(ticket.id!) : workPath(ticket.id!)} label={list ? `${label}: ${ticket.title}` : undefined}>{list && <Icon aria-hidden="true" />}{label}</Link>
    </Button>
    // The first button keeps its React key across steps, so the same element (and its focus) becomes the new next step.
    return <Button key={index === 0 ? 'next' : action} type="button" size={where === 'list' ? 'sm' : 'default'} className={TOUCH}
      variant={STOPS.has(action) ? 'destructive-outline' : list ? (CHANGES.has(action) && ticket.assignee?.id ? 'edit' : 'confirm') : primary ? 'default' : 'outline'}
      data-focus-key={index === 0 ? `ticket-next-${ticket.id}` : `ticket-${action}-${ticket.id}`}
      aria-label={list ? `${label}: ${ticket.title}` : undefined}
      onClick={() => open({ action, ticket })}>{list && <Icon aria-hidden="true" />}{label}</Button>
  })
  // In a list the buttons join the row's own stack (RowActionStack), next to "Chi tiết phiếu".
  return list ? <>{buttons}</> : <span className="flex flex-wrap gap-1.5">{buttons}</span>
}

interface ActionProps { ticket: WorkOrder; close: () => void; changed: () => void; screen: TicketScreen }

/**
 * Runs an action. A stale version or another state change (409), or a work order no longer the caller's: retrying cannot
 * help, so the dialog closes, the screen reloads and the explanation is an error toast; focus returns to the opener.
 * The error is still thrown so the dialog does not report success. Other errors stay in the dialog for a retry.
 */
async function act(props: ActionProps, action: TicketAction, call: () => Promise<unknown>, done: () => void = props.changed) {
  try { await call() } catch (error) {
    const shown = ticketActionError(error, action, props.screen)
    if (isStale(error, action)) {
      props.close(); props.changed()
      toast.error(errorCode(error) === 'STALE_VERSION' ? STALE_TEXT : shown instanceof Error ? shown.message : STALE_TEXT, { description: summary(props.ticket) })
    }
    throw shown
  }
  done()
}

function TicketFacts({ ticket }: { ticket: WorkOrder }) {
  return <dl className="mb-4 grid grid-cols-[auto_1fr] gap-x-3 gap-y-1 rounded-lg border bg-muted/40 px-3.5 py-2.5 text-[13px]">
    <dt className="text-muted-foreground">Phiếu</dt><dd className="min-w-0 break-words">{ticket.code ? <span className="font-mono">{ticket.code}</span> : null} {ticket.title}</dd>
    <dt className="text-muted-foreground">Máy</dt><dd className="font-mono">{ticket.machineCode}</dd>
    <dt className="text-muted-foreground">Phụ trách</dt><dd>{assigneeText(ticket)}</dd>
  </dl>
}

function staffHint(canUsers: boolean, staff: ReturnType<typeof useStaffOptions>, empty: string): string {
  if (!canUsers) return 'Tài khoản này không có quyền xem danh sách nhân viên (Xem tài khoản) nên không chọn được người. Nhờ quản trị viên cấp quyền.'
  if (staff.error) return 'Không tải được danh sách nhân viên. Đóng rồi mở lại để thử lại.'
  if (staff.loading) return 'Đang tải danh sách nhân viên…'
  return staff.options.length ? 'Nhân viên và quản trị viên đang hoạt động; chọn chính bạn (Tôi) để tự làm.' : empty
}

/** OPEN/ASSIGNED/IN_PROGRESS → ASSIGNED (IN_PROGRESS keeps its status): pick an active staff account. */
export function AssignSheet(props: ActionProps) {
  const { ticket, close } = props
  const { can, session } = useSession()
  const canUsers = can('USER_READ')
  const staff = useStaffOptions(canUsers)
  const form = useForm({ assigneeId: ticket.assignee?.id ?? '' })
  const reassign = ticket.status !== 'OPEN'
  // U57: picking yourself means you take the job: accept it in the same step instead of a second "Nhận việc".
  const self = !!form.values.assigneeId && form.values.assigneeId === session?.user.id
  return <FormSheet title={reassign ? 'Đổi người phụ trách' : 'Phân công phiếu'} submitLabel={self ? 'Nhận việc' : reassign ? 'Đổi người' : 'Phân công'} close={close} onFieldErrors={form.setErrors}
    successMessage={self ? 'Đã nhận việc' : reassign ? 'Đã đổi người phụ trách' : 'Đã phân công phiếu'}
    successDescription={self ? `${summary(ticket)}. Tới máy thì check-in kèm ảnh.` : summary(ticket)}
    onSubmit={async () => {
      if (!form.values.assigneeId) form.fail({ assigneeId: 'Chọn người phụ trách.' })
      // #93: a work order with column tasks only goes to someone who operates the machine (400 ASSIGNEE_CANNOT_OPERATE).
      if (form.values.assigneeId === ticket.assignee?.id) form.fail({ assigneeId: 'Đây đã là người phụ trách hiện tại. Chọn người khác.' })
      await act(props, 'assign', async () => {
        const assigned = await workOrdersApi.assign(ticket.id!, { assigneeId: form.values.assigneeId, version: ticket.version ?? 0 })
        if (self) await workOrdersApi.accept(ticket.id!, assigned.version ?? (ticket.version ?? 0) + 1)
      })
    }}>
    <TicketFacts ticket={ticket} />
    {(ticket.taskSummary?.open ?? 0) + (ticket.taskSummary?.done ?? 0) + (ticket.taskSummary?.skipped ?? 0) > 0 && <p className="mb-3 rounded-lg border bg-muted/40 px-3.5 py-2.5 text-[13px]">Phiếu có việc theo cột: người nhận phải có quyền thao tác cột máy (nhân viên hoặc quản trị viên).</p>}
    {operateWarning(ticket) && <p role="alert" className="mb-3 rounded-lg border border-status-warning-foreground/30 bg-status-warning px-3.5 py-2.5 text-[13px] text-status-warning-foreground">{operateWarning(ticket)}</p>}
    <FormField label="Người phụ trách" required error={form.errors.assigneeId} className="mb-2"
      hint={staffHint(canUsers, staff, 'Chưa có tài khoản nhân viên đang hoạt động. Tạo ở màn Tài khoản.')}>
      <StaffCombobox value={form.values.assigneeId} enabled={canUsers} empty={null} currentLabel={ticket.assignee?.id ? assigneeText(ticket) : undefined} onChange={form.set('assigneeId')} />
    </FormField>
  </FormSheet>
}

/** ASSIGNED → OPEN, after a confirmation. */
export function UnassignDialog(props: ActionProps) {
  const { ticket, close } = props
  return <ConfirmDialog title="Bỏ phân công phiếu này?" confirmLabel="Bỏ phân công" close={close}
    successMessage="Đã bỏ phân công" successDescription={summary(ticket)}
    message={<p><strong className="font-medium text-foreground">{summary(ticket)}</strong>: phiếu về trạng thái Chưa phân công; {assigneeText(ticket)} không còn thấy phiếu trong danh sách của mình.</p>}
    onConfirm={() => act(props, 'unassign', () => workOrdersApi.unassign(ticket.id!, ticket.version ?? 0))} />
}

/** ASSIGNED → ACCEPTED, the assignee only: "I will do it". */
export function AcceptDialog(props: ActionProps) {
  const { ticket, close } = props
  return <ConfirmDialog title="Nhận làm phiếu này?" confirmLabel="Nhận việc" close={close}
    successMessage="Đã nhận việc" successDescription={summary(ticket)}
    message={<>
      <p><strong className="font-medium text-foreground">{summary(ticket)}</strong>: {ticket.title}</p>
      <p className="mt-2!">Khi tới máy, bấm “Check-in” và chụp ảnh máy để bắt đầu.</p>
    </>}
    onConfirm={() => act(props, 'accept', () => workOrdersApi.accept(ticket.id!, ticket.version ?? 0))} />
}

/** ASSIGNED → OPEN, the assignee only, with a reason so the admin can give it to someone else. */
export function DeclineSheet(props: ActionProps) {
  const { ticket, close } = props
  const form = useForm({ reason: '' })
  const reason = form.values.reason
  return <FormSheet title="Từ chối phiếu này?" submitLabel="Từ chối" danger close={close} onFieldErrors={form.setErrors}
    successMessage="Đã từ chối phiếu" successDescription={summary(ticket)}
    onSubmit={async () => {
      const error = declineError(reason)
      if (error) form.fail({ reason: error })
      // N6: a declined work order is no longer the assignee's, so its detail page would answer "not found": back to the list.
      await act(props, 'decline', () => workOrdersApi.decline(ticket.id!, ticket.version ?? 0, reason.trim()),
        props.screen === 'detail' ? () => { setTimeout(() => navigate(TICKETS_PATH), 0) } : props.changed)
    }}>
    <TicketFacts ticket={ticket} />
    <FormField label="Lý do từ chối" required error={form.errors.reason} className="mb-2">
      <Textarea value={reason} maxLength={TICKET_LIMITS.reason} className="max-sm:text-base" onChange={event => form.set('reason')(event.target.value)} />
    </FormField>
  </FormSheet>
}

/** ACCEPTED → IN_PROGRESS at the machine with a mandatory photo. RESTOCK/MAINTENANCE stop the machine; INCIDENT only when asked. */
export function CheckInSheet(props: ActionProps) {
  const { ticket, close } = props
  const incident = ticket.type === 'INCIDENT'
  const [stop, setStop] = useState(false)
  const [photos, setPhotos] = useState<File[]>([])
  const [photoError, setPhotoError] = useState('')
  return <FormSheet title="Check-in tại máy" submitLabel="Check-in" close={close} submitDisabled={!photos.length}
    successMessage="Đã check-in" successDescription={summary(ticket)}
    onFieldErrors={errors => setPhotoError(errors.photo ?? '')}
    onSubmit={async () => {
      if (!photos.length) { setPhotoError('Chụp 1 ảnh máy tại chỗ (bắt buộc).'); throw new Error('Chưa có ảnh check-in.') }
      await act(props, 'checkIn', () => workOrdersApi.checkIn(ticket.id!, { photo: photos[0], version: ticket.version ?? 0, stopMachine: incident && stop }))
    }}>
    <TicketFacts ticket={ticket} />
    <PhotoPicker files={photos} onChange={next => { setPhotos(next); setPhotoError('') }} max={1} label="Ảnh tại máy" error={photoError} />
    {incident
      ? <label className="flex items-start gap-2 text-[14px]">
        <input type="checkbox" className={CHECK} checked={stop} onChange={event => setStop(event.target.checked)} />
        <span>Chuyển máy sang Bảo trì (kiosk ngừng bán) trong lúc xử lý. Bỏ chọn nếu sự cố chỉ cần hoàn tiền.</span>
      </label>
      : <p className="text-[13px] text-muted-foreground">Máy <strong className="font-medium text-foreground">{ticket.machineCode}</strong> chuyển sang Bảo trì, kiosk ngừng bán cho tới khi bạn check-out. Nếu máy còn đơn đang thanh toán, hãy chờ vài phút rồi thử lại.</p>}
  </FormSheet>
}

/**
 * IN_PROGRESS → DONE (V33, no review): at least one photo of the result and a mandatory result note. The machine is
 * back on sale by itself. Linked alerts are closed unless unticked.
 */
export function CheckOutSheet(props: ActionProps) {
  const { ticket, close } = props
  const form = useForm({ note: '' })
  const [photos, setPhotos] = useState<File[]>([])
  const openAlerts = (ticket.linkedAlerts ?? []).filter(alert => alert.status !== 'RESOLVED')
  const [resolve, setResolve] = useState(true)
  const note = form.values.note
  return <FormSheet title="Check-out, hoàn tất phiếu" submitLabel="Check-out" close={close} onFieldErrors={form.setErrors} submitDisabled={!photos.length}
    successMessage="Đã check-out, phiếu hoàn tất" successDescription={summary(ticket)}
    onSubmit={async () => {
      const errors = checkOutErrors(note, photos.length)
      if (errors.note || errors.photos) form.fail({ ...(errors.note ? { resultNote: errors.note } : {}), ...(errors.photos ? { photos: errors.photos } : {}) })
      await act(props, 'checkOut', () => workOrdersApi.checkOut(ticket.id!, { photos, version: ticket.version ?? 0, note: note.trim(), resolveLinkedAlerts: resolve }))
    }}>
    <TicketFacts ticket={ticket} />
    <PhotoPicker files={photos} onChange={next => { setPhotos(next); form.setErrors({ ...form.errors, photos: '' }) }} max={CHECK_OUT_MAX_PHOTOS} label="Ảnh kết quả" error={form.errors.photos} />
    <FormField label="Kết quả" required error={form.errors.resultNote ?? form.errors.note} className="mb-3">
      <Textarea value={note} maxLength={TICKET_LIMITS.note} className="max-sm:text-base" onChange={event => form.set('note')(event.target.value)} />
    </FormField>
    {openAlerts.length > 0 && <label className="flex items-start gap-2 text-[14px]">
      <input type="checkbox" className={CHECK} checked={resolve} onChange={event => setResolve(event.target.checked)} />
      <span>Đóng {openAlerts.length} cảnh báo gắn với phiếu ({openAlerts.map(alertHeadline).join('; ')}). Cảnh báo mà điều kiện vẫn còn sẽ tự mở lại ở lần kiểm tra sau.</span>
    </label>}
  </FormSheet>
}

/** Any unfinished state → CANCELLED, managers only, with a mandatory reason. Asks first: it cannot be undone. */
export function CancelSheet(props: ActionProps) {
  const { ticket, close } = props
  const form = useForm({ reason: '' })
  const reason = form.values.reason
  return <FormSheet title="Hủy phiếu công việc?" submitLabel="Hủy phiếu" danger close={close} onFieldErrors={form.setErrors}
    successMessage="Đã hủy phiếu" successDescription={summary(ticket)}
    description={<>Phiếu bị hủy không làm tiếp và không mở lại được{ticket.assignee?.id ? `; ${assigneeText(ticket)} sẽ nhận thông báo cùng lý do` : ''}. Trạng thái máy không đổi. Phiếu không bị xóa: hệ thống giữ lại cùng tên bạn, thời điểm và lý do.</>}
    onSubmit={async () => {
      const { body, error } = cancelBody(reason, ticket.version)
      if (!body) form.fail({ reason: error ?? 'Nhập lý do hủy.' })
      await act(props, 'cancel', async () => {
        const cancelled = await workOrdersApi.cancel(ticket.id!, body!)
        // #91: the cancel succeeded but a column of the machine is still open (no one can close it under this ticket now).
        const warning = cancelColumnWarning(cancelled.columnOpen)
        if (warning) toast.warning('Cột của máy vẫn đang mở', { description: warning, duration: 20_000 })
      })
    }}>
    <TicketFacts ticket={ticket} />
    <FormField label="Lý do hủy" required error={form.errors.reason} className="mb-2">
      <Textarea value={reason} maxLength={TICKET_LIMITS.reason} className="max-sm:text-base" onChange={event => form.set('reason')(event.target.value)} />
    </FormField>
  </FormSheet>
}

/** Edit title, description, priority and due time of an unfinished work order (managers). Only changed fields are sent. */
export function EditSheet(props: ActionProps) {
  const { ticket, close } = props
  const form = useForm<EditValues>(editValues(ticket))
  const { values, errors } = form
  const [now] = useState(() => Date.now())
  return <FormSheet title="Sửa phiếu công việc" submitLabel="Lưu thay đổi" close={close} onFieldErrors={form.setErrors}
    successMessage="Đã lưu phiếu" successDescription={summary(ticket)}
    onSubmit={async () => {
      const problems = validateEdit(values, Date.now(), ticket.dueAt)
      if (Object.keys(problems).length) form.fail(problems)
      const body = updateTicketBody(ticket, values)
      if (!body) throw new Error('Chưa có thay đổi nào để lưu. Sửa một ô rồi bấm “Lưu thay đổi”, hoặc bấm Hủy.')
      await act(props, 'edit', () => workOrdersApi.update(ticket.id!, body))
    }}>
    <TicketFacts ticket={ticket} />
    <FormField label="Tiêu đề" required error={errors.title} className="mb-4">
      <Input value={values.title} maxLength={TICKET_LIMITS.title} className="max-sm:h-11 max-sm:text-base" onChange={event => form.set('title')(event.target.value)} />
    </FormField>
    <FormField label="Mô tả" error={errors.description} className="mb-4">
      <Textarea value={values.description} maxLength={TICKET_LIMITS.description} className="max-sm:text-base" onChange={event => form.set('description')(event.target.value)} />
    </FormField>
    <div className="grid grid-cols-2 gap-x-3 max-[480px]:grid-cols-1">
      <FormField label="Mức ưu tiên" error={errors.priority} className="mb-4">
        <NativeSelect value={values.priority} className="max-sm:h-11 max-sm:text-base" onChange={event => form.set('priority')(event.target.value)}>
          {PRIORITY_OPTIONS.map(option => <option key={option.value} value={option.value}>{option.label}</option>)}
        </NativeSelect>
      </FormField>
      <DateTimeFields label="Thời hạn" value={values.dueAt} min={localMinute(now)} error={errors.dueAt} defaultTime="17:00"
        className="col-span-full mb-4" onChange={form.set('dueAt')} />
    </div>
  </FormSheet>
}

/** A note on an unfinished work order (assignee or manager); it goes to the history. */
export function NoteSheet(props: ActionProps) {
  const { ticket, close } = props
  const form = useForm({ note: '' })
  return <FormSheet title="Thêm ghi chú" submitLabel="Lưu ghi chú" close={close} onFieldErrors={form.setErrors}
    successMessage="Đã thêm ghi chú" successDescription={summary(ticket)}
    onSubmit={async () => {
      const { note, error } = noteText(form.values.note)
      if (!note) form.fail({ note: error ?? '' })
      await act(props, 'note', () => workOrdersApi.note(ticket.id!, note!))
    }}>
    <TicketFacts ticket={ticket} />
    <FormField label="Ghi chú" required error={form.errors.note} className="mb-2">
      <Textarea value={form.values.note} maxLength={TICKET_LIMITS.note} className="max-sm:text-base" onChange={event => form.set('note')(event.target.value)} />
    </FormField>
  </FormSheet>
}

/** The dialog of the chosen action, if any. */
export function TicketActionDialog({ state, close, changed, screen }: { state: TicketActionState | null; close: () => void; changed: () => void; screen: TicketScreen }) {
  if (!state) return null
  const props = { ticket: state.ticket, close, changed, screen }
  switch (state.action) {
    case 'assign': return <AssignSheet {...props} />
    case 'unassign': return <UnassignDialog {...props} />
    case 'accept': return <AcceptDialog {...props} />
    case 'decline': return <DeclineSheet {...props} />
    case 'checkIn': return <CheckInSheet {...props} />
    case 'checkOut': return <CheckOutSheet {...props} />
    case 'cancel': return <CancelSheet {...props} />
    case 'edit': return <EditSheet {...props} />
    case 'note': return <NoteSheet {...props} />
  }
}

/** Errors of creating a work order the form explains itself. */
function createError(error: unknown): unknown {
  if (ticketsAvailability(error) === 'missing' && error instanceof ApiError && error.status !== 404) return new ApiError(error.status, TICKETS_MISSING)
  const code = errorCode(error)
  if (code === 'MACHINE_INACTIVE') return new ApiError(409, 'Máy đang Ngừng hoạt động nên không tạo phiếu được. Bật máy (Hoạt động hoặc Bảo trì) trước.')
  if (code === 'ASSIGNEE_CANNOT_OPERATE' || code === 'TASK_DUPLICATE') return new ApiError(error instanceof ApiError ? error.status : 400, taskErrorText(code))
  if (code === 'NOTHING_TO_RESTOCK') return new ApiError(409, 'Máy không có ngăn nào cần nạp theo gợi ý (các ngăn còn đủ hàng hoặc chưa biết sản phẩm). Không có phiếu nào được tạo. Chọn “Tự chọn ngăn và sản phẩm” để lập kế hoạch nạp cho ngăn trống.')
  const planText = planConflictText(code, error instanceof ApiError ? error.params : undefined)
  if (planText) return new ApiError(error instanceof ApiError ? error.status : 409, planText)
  if (error instanceof ApiError && error.status === 400 && !Object.keys(error.fieldErrors).length && /assignee/i.test(error.message)) {
    return new ApiError(400, 'Người được chọn không nhận phiếu được (không hoạt động hoặc thiếu quyền thực hiện phiếu). Chọn người khác.')
  }
  return error
}

/**
 * ko 19/12/2026: "Theo gợi ý của hệ thống" fills the restock lines (and the expired-bowl tasks) of the form from the
 * machine's suggestions, once per machine; the Admin then keeps or changes them like any line typed by hand.
 */
function SuggestionFill({ machineId, fill }: { machineId: string; fill: (plan: { lines: LineValues[]; tasks: WorkOrderTaskInput[] }) => void }) {
  const state = useApi(signal => machineId ? restockApi.suggestions(machineId, signal) : Promise.resolve(undefined), `suggestions|${machineId}`)
  const [filled, setFilled] = useState('')
  if (state.data && machineId && filled !== machineId) { setFilled(machineId); fill(suggestedPlan(state.data.slots ?? [])) }
  if (!machineId) return <p className="mb-4 text-[13px] text-muted-foreground">Chọn máy để hệ thống đề xuất các dòng nạp.</p>
  if (state.error && !state.data) return <p role="alert" className="mb-4 text-[13px] text-destructive">Không tải được gợi ý nạp hàng: {errorMessage(state.error)}. Tự điền các dòng nạp bên dưới.</p>
  if (!state.data) return <p role="status" className="mb-4 text-[13px] text-muted-foreground">Đang tính gợi ý nạp hàng…</p>
  const count = suggestedPlan(state.data.slots ?? []).lines.length
  return <p role="status" className="mb-4 rounded-lg border bg-muted/40 px-3.5 py-2.5 text-[13px]">
    {count
      ? `Hệ thống đã điền sẵn ${count} dòng nạp cho máy ${state.data.machineCode ?? ''}. Kiểm tra lại: sửa ngăn, sản phẩm, số hộp, lô hoặc việc theo cột nếu chưa hợp lý, rồi bấm “Tạo phiếu”.`
      : `Không có ngăn nào cần nạp: các ngăn còn trên ${state.data.lowStockThreshold ?? 2} hộp bán được, đã đầy, hoặc chưa biết sản phẩm (ngăn trống chưa từng nạp). Thêm dòng nạp bên dưới nếu vẫn muốn nạp.`}
  </p>
}

/**
 * Creates a work order (WORK_ORDER_MANAGE). A RESTOCK made by someone who may plan restocks (RESTOCK_PLAN) comes from the
 * machine's suggestions (POST /machines/{id}/restock-work-orders), so it has lines and can be started. Only fields of the
 * contract are sent, optional ones when filled in.
 */
export function CreateTicketSheet({ initial = NEW_TICKET, alertId, close, created }: {
  /** LOW_STOCK alert this job answers: linked to the new work order (best effort, the work order stands either way). */
  initial?: TicketValues; alertId?: string; close: () => void; created: (ticket: WorkOrder) => void
}) {
  const options = useMachineOptions()
  const { can } = useSession()
  const canUsers = can('USER_READ'), canPlan = can('RESTOCK_PLAN')
  const staff = useStaffOptions(canUsers)
  const form = useForm<TicketValues>({ ...initial })
  const { values, errors } = form
  const { machine, block, checking } = useMachineBlock(values.machineId, values.type)
  // A link may name a machine the options leave out (INACTIVE, or past the first 20): it is shown, not an empty box.
  const machines = machine && !options.some(option => option.value === machine.id) ? [...options, { value: machine.id, label: optionLabel(machine) }] : options
  const [now] = useState(() => Date.now())
  // A RESTOCK by someone who plans restocks: from the suggestions, or by hand (an empty slot has no known product, so
  // the suggestions skip it; the lines then go in POST /work-orders).
  const [planMode, setPlanMode] = useState<'suggest' | 'manual'>('suggest')
  const planning = values.type === 'RESTOCK' && canPlan && !block
  const fromSuggestions = planning && planMode === 'suggest'
  const [lines, setLines] = useState<LineValues[]>([])
  const [machineSlots, setMachineSlots] = useState<Slot[]>([])
  // #93: column tasks of the new work order (not for one created from the restock suggestions: those get theirs).
  const [tasks, setTasks] = useState<WorkOrderTaskInput[]>([])
  // ko 19/12/2026: the checklist is written with the work order (PUT .../checklist right after POST /work-orders).
  const [checklist, setChecklist] = useState<ChecklistDraftItem[]>([])
  return <FormSheet title="Tạo phiếu công việc" submitLabel="Tạo phiếu" close={close} onFieldErrors={form.setErrors} submitDisabled={!!block || checking}
    successMessage="Đã tạo phiếu công việc" successDescription={values.title.trim() || null}
    onSubmit={async () => {
      const problems = { ...validateTicket(values, Date.now(), fromSuggestions), ...validateChecklist(checklist) }
      if (Object.keys(problems).length) form.fail(problems)
      const planned = planning ? manualRestockLines(lines, slotId => machineSlots.find(slot => slot.id === slotId)?.capacity) : {}
      if (planned.error) throw new Error(planned.error)
      let ticket: WorkOrder
      try {
        // ko 19/12/2026: the suggestions only fill the form, so both ways send the lines the Admin kept or changed.
        const title = values.title.trim() || (fromSuggestions ? `Nạp hàng máy ${machines.find(option => option.value === values.machineId)?.label ?? ''}`.trim().slice(0, TICKET_LIMITS.title) : '')
        ticket = await workOrdersApi.create(createTicketBody({ ...values, title }, tasks.filter(task => task.slotId && task.type), planned.lines ?? []))
      } catch (error) { throw createError(error) }
      if (alertId && ticket.id) ticket = await workOrdersApi.linkAlert(ticket.id, alertId).catch(() => ticket)
      if (checklist.length && ticket.id) {
        // The work order stands either way; a checklist that failed to save is added again on the work order page.
        ticket = await workOrderEvidenceApi.replaceChecklist(ticket.id, { version: ticket.version ?? 0, ...checklistBody(checklist) })
          .catch(error => { toast.error('Đã tạo phiếu nhưng chưa lưu được danh sách kiểm tra', { description: `${errorMessage(error)} Mở phiếu và bấm “Thêm danh sách kiểm tra”.` }); return ticket })
      }
      created(ticket)
    }}>
    <div className="grid grid-cols-2 gap-x-3 max-[480px]:grid-cols-1">
      <FormField label="Loại phiếu" required error={errors.type} className="mb-4">
        <NativeSelect value={values.type} className="max-sm:h-11 max-sm:text-base" onChange={event => { const type = event.target.value; form.setErrors({}); form.set('type')(type); setTasks(tasks.filter(task => !task.type || taskTypesFor(type).includes(task.type as never))) }}>
          <option value="">Chọn loại…</option>
          {CREATABLE_TICKET_TYPE_OPTIONS.map(option => <option key={option.value} value={option.value}>{option.label}</option>)}
        </NativeSelect>
      </FormField>
      <FormField label="Máy" required error={errors.machineId} className="mb-4" hint={machines.length ? undefined : 'Đang tải danh sách máy…'}>
        <NativeSelect value={values.machineId} className="max-sm:h-11 max-sm:text-base" onChange={event => { form.set('machineId')(event.target.value); setTasks([]); setLines(planMode === 'manual' ? [{ ...NEW_LINE }] : []) }}>
          <option value="">Chọn máy…</option>
          {machines.map(option => <option key={option.value} value={option.value}>{option.label}</option>)}
        </NativeSelect>
      </FormField>
    </div>
    {block && <div role="alert" className="mb-4 grid justify-items-start gap-2 rounded-lg border border-status-warning-foreground/30 bg-status-warning px-3.5 py-2.5 text-[13px] text-status-warning-foreground">
      <p>{block}</p>
      <OpenButton to={`/admin/machines/${values.machineId}`}>Mở trang máy</OpenButton>
    </div>}
    {planning && <fieldset className="mb-4 grid gap-1.5">
      <legend className="mb-1.5 text-[13px] font-medium">Kế hoạch nạp</legend>
      {([['suggest', 'Theo gợi ý của hệ thống', 'Hệ thống điền sẵn một dòng cho mỗi ngăn sắp hết hoặc cần xả (và việc rút hộp hết hạn); bạn giữ nguyên hoặc sửa lại.'],
        ['manual', 'Tự chọn ngăn và sản phẩm', 'Cho ngăn trống chưa từng nạp, hoặc khi muốn đổi sản phẩm của ngăn.']] as const).map(([mode, label, help]) =>
        <label key={mode} className="flex items-start gap-2 text-[14px]">
          <input type="radio" name="plan-mode" value={mode} checked={planMode === mode} className="mt-1" onChange={() => { setPlanMode(mode); if (mode === 'manual' && !lines.length) setLines([{ ...NEW_LINE }]) }} />
          <span><span className="font-medium">{label}</span><span className="block text-[13px] text-muted-foreground">{help}</span></span>
        </label>)}
    </fieldset>}
    {fromSuggestions && <SuggestionFill machineId={values.machineId} fill={plan => { setLines(plan.lines); setTasks(plan.tasks) }} />}
    {planning && (values.machineId
      ? <RestockRows machineId={values.machineId} lines={lines} setLines={setLines} onSlots={setMachineSlots} />
      : <p className="mb-4 text-[13px] text-muted-foreground">Chọn máy để lập các dòng nạp.</p>)}
    {values.type === 'RESTOCK' && !canPlan && !block && <p className="mb-4 rounded-lg border bg-muted/40 px-3.5 py-2.5 text-[13px]">Tài khoản này không lập được kế hoạch nạp (thiếu quyền Lập kế hoạch nạp hàng): phiếu được tạo chưa có dòng nạp và chưa bắt đầu được cho tới khi quản trị viên thêm dòng.</p>}
    <FormField label={fromSuggestions ? 'Tiêu đề (không bắt buộc)' : 'Tiêu đề'} required={!fromSuggestions} error={errors.title} className="mb-4">
      <Input value={values.title} maxLength={TICKET_LIMITS.title} className="max-sm:h-11 max-sm:text-base" onChange={event => form.set('title')(event.target.value)} />
    </FormField>
    <FormField label="Người phụ trách (không bắt buộc)" error={errors.assigneeId} className="mb-4"
      hint={!canUsers ? 'Tài khoản này không có quyền xem danh sách nhân viên; phiếu ở trạng thái Chưa phân công, phân công sau.' : staff.error ? 'Không tải được danh sách nhân viên; có thể phân công sau.' : 'Bấm để chọn hoặc gõ tên, email để tìm. Để trống thì phiếu ở trạng thái Chưa phân công.'}>
      <StaffCombobox value={values.assigneeId} enabled={canUsers} empty="Chưa phân công" onChange={form.set('assigneeId')} />
    </FormField>
    {<FormField label="Mô tả (không bắt buộc)" error={errors.description} className="mb-4">
      <Textarea value={values.description} maxLength={TICKET_LIMITS.description} className="max-sm:text-base" onChange={event => form.set('description')(event.target.value)} />
    </FormField>}
    <div className="grid grid-cols-2 gap-x-3 max-[480px]:grid-cols-1">
      <FormField label="Mức ưu tiên" error={errors.priority} className="mb-4">
        <NativeSelect value={values.priority} className="max-sm:h-11 max-sm:text-base" onChange={event => form.set('priority')(event.target.value)}>
          {PRIORITY_OPTIONS.map(option => <option key={option.value} value={option.value}>{option.label}</option>)}
        </NativeSelect>
      </FormField>
      <DateTimeFields label="Thời hạn (không bắt buộc)" value={values.dueAt} min={localMinute(now)} error={errors.dueAt} defaultTime="17:00"
        className="col-span-full mb-4" onChange={form.set('dueAt')} />
    </div>
    <ChecklistEditor items={checklist} errors={errors as Record<string, string>} legend="Danh sách kiểm tra"
      help="Không bắt buộc. Các mục nhân viên phải làm và đánh dấu tại máy. Mục “Bắt buộc” phải được đánh dấu và mục “Cần ảnh” phải có ảnh trước khi check-out. Để trống nếu không cần."
      onChange={(items, row) => { setChecklist(items); if (row) form.setErrors(previous => ({ ...previous, [row]: '' })) }} />
    {values.machineId && !block && <TaskRows machineId={values.machineId} tasks={tasks} setTasks={setTasks} workOrderType={values.type} />}
  </FormSheet>
}

/** Lines of a RESTOCK planned by hand: slot, product, planned boxes (≤ capacity). */
function RestockRows({ machineId, lines, setLines, onSlots }: { machineId: string; lines: LineValues[]; setLines: (lines: LineValues[]) => void; onSlots: (slots: Slot[]) => void }) {
  const products = useProductOptions(true)
  const slots = useApi(signal => slotsApi.list(machineId, { page: 0, size: 100 }, signal).then(page => { onSlots(page.content); return page }), `${machineId}|restock-plan-slots`)
  const usable = (slots.data?.content ?? []).filter(slot => slot.status !== 'INACTIVE')
  const set = (index: number, patch: Partial<LineValues>) => setLines(lines.map((line, at) => at === index ? { ...line, ...patch } as LineValues : line))
  return <fieldset className="mb-4 grid gap-2 rounded-lg border px-3.5 py-3">
    <legend className="px-1 text-[13px] font-medium">Dòng nạp</legend>
    {slots.error && <p role="alert" className="text-[13px] text-destructive">Không tải được danh sách ngăn: {errorMessage(slots.error)}</p>}
    {!lines.length && <p className="text-[13px] text-muted-foreground">Chưa có dòng nào. Bấm “Thêm dòng nạp” để chọn ngăn và sản phẩm.</p>}
    {lines.map((line, index) => {
      const capacity = usable.find(slot => slot.id === line.slotId)?.capacity
      return <div key={index} className="grid gap-2 sm:grid-cols-[8.5rem_1fr_5.5rem_auto] sm:items-start">
        <NativeSelect aria-label={`Ngăn của dòng nạp ${index + 1}`} value={line.slotId} className="max-sm:h-11 max-sm:text-base" onChange={event => set(index, { slotId: event.target.value })}>
          <option value="">Chọn ngăn</option>
          {usable.map(slot => <option key={slot.id} value={slot.id}>Ngăn {slot.slotCode} ({slot.capacity} hộp)</option>)}
        </NativeSelect>
        <NativeSelect aria-label={`Sản phẩm của dòng nạp ${index + 1}`} value={line.productId} className="max-sm:h-11 max-sm:text-base" onChange={event => set(index, { productId: event.target.value, batchId: '' })}>
          <option value="">Chọn sản phẩm</option>
          {products.map(option => <option key={option.value} value={option.value}>{option.label}</option>)}
        </NativeSelect>
        <Input aria-label={`Số hộp dự kiến của dòng nạp ${index + 1}`} value={line.plannedQuantity} inputMode="numeric" placeholder={capacity ? `≤ ${capacity}` : 'Số hộp'}
          className="max-sm:h-11 max-sm:text-base" onChange={event => set(index, { plannedQuantity: event.target.value })} />
        <Button type="button" variant="outline" size="sm" className="max-sm:h-11" aria-label={`Bỏ dòng nạp ${index + 1}`} onClick={() => setLines(lines.filter((_, at) => at !== index))}>Bỏ</Button>
        <label className="flex min-h-9 cursor-pointer items-center gap-2 text-[13px] sm:col-span-4 max-sm:min-h-11">
          <input type="checkbox" checked={line.emptyColumn === 'true'} className="size-4 shrink-0 cursor-pointer accent-primary"
            onChange={event => set(index, { emptyColumn: event.target.checked ? 'true' : '' })} />
          {EMPTY_COLUMN_LABEL} (nạp được tới sức chứa của ngăn)
        </label>
        <LineSupply productId={line.productId} productName={products.find(option => option.value === line.productId)?.label.replace(/ \([^)]*\)$/, '')} quantity={parseBoxCount(line.plannedQuantity)}
          label={`Lô của dòng nạp ${index + 1}`} batchId={line.batchId} choose={batchId => set(index, { batchId })} reduce={quantity => set(index, { plannedQuantity: String(quantity) })} />
      </div>
    })}
    <Button type="button" variant="outline" size="sm" className="justify-self-start max-sm:h-11" disabled={lines.length >= 50}
      onClick={() => setLines([...lines, { ...NEW_LINE }])}>Thêm dòng nạp</Button>
  </fieldset>
}

/**
 * "Việc theo cột" rows: column + type (at most 20, no column twice with the same type). For a new work order, and as the
 * templates of a maintenance plan (`hint` replaces the help line).
 */
export function TaskRows({ machineId, tasks, setTasks, hint, workOrderType }: { machineId: string; tasks: WorkOrderTaskInput[]; setTasks: (tasks: WorkOrderTaskInput[]) => void; hint?: string; workOrderType?: string }) {
  const slots = useApi(signal => slotsApi.list(machineId, { page: 0, size: 100 }, signal), `${machineId}|create-task-slots`)
  const options = slots.data?.content ?? []
  const set = (index: number, patch: Partial<WorkOrderTaskInput>) => setTasks(tasks.map((task, at) => at === index ? { ...task, ...patch } : task))
  const taken = (index: number, slotId: string, type: string) => tasks.some((task, at) => at !== index && task.slotId === slotId && task.type === type)
  return <fieldset className="mb-4 grid gap-2 rounded-lg border px-3.5 py-3">
    <legend className="px-1 text-[13px] font-medium">Việc theo cột (không bắt buộc)</legend>
    <p className="text-[13px] text-muted-foreground">{hint ?? 'Nhân viên chỉ rút hộp, xả cột, mở cổng nạp được trên ngăn và theo loại việc có ở đây. Phiếu có việc chỉ giao được cho nhân viên thao tác máy. Thêm, sửa việc sau ở trang chi tiết phiếu.'}</p>
    {slots.error && <p role="alert" className="text-[13px] text-destructive">Không tải được danh sách ngăn: {errorMessage(slots.error)}</p>}
    {tasks.map((task, index) => <div key={index} className="grid gap-2 sm:grid-cols-[8.5rem_1fr_auto] sm:items-start">
      <NativeSelect aria-label={`Ngăn của việc ${index + 1}`} value={task.slotId} className="max-sm:h-11 max-sm:text-base" onChange={event => set(index, { slotId: event.target.value })}>
        <option value="">Chọn ngăn</option>
        {options.map(slot => <option key={slot.id} value={slot.id}>Ngăn {slot.slotCode}</option>)}
      </NativeSelect>
      <span className="grid gap-1">
        <NativeSelect aria-label={`Loại việc ${index + 1}`} value={task.type} className="max-sm:h-11 max-sm:text-base" onChange={event => set(index, { type: event.target.value as WorkOrderTaskInput['type'] })}>
          <option value="">Chọn loại việc</option>
          {taskTypesFor(workOrderType).map(type => <option key={type} value={type} disabled={taken(index, task.slotId, type)}>{TASK_TYPE_LABELS[type]}</option>)}
        </NativeSelect>
        {task.type && <span className="text-xs text-muted-foreground">{TASK_TYPE_HELP[task.type]}</span>}
      </span>
      <Button type="button" variant="outline" size="sm" className="max-sm:h-11" aria-label={`Bỏ việc ${index + 1}`} onClick={() => setTasks(tasks.filter((_, at) => at !== index))}>Bỏ</Button>
    </div>)}
    <Button type="button" variant="outline" size="sm" className="justify-self-start max-sm:h-11" disabled={tasks.length >= TASK_LIMIT}
      onClick={() => setTasks([...tasks, { slotId: '', type: '' as WorkOrderTaskInput['type'] }])}>Thêm việc</Button>
  </fieldset>
}

/** `min` of the due time input: now, as Vietnam local `YYYY-MM-DDTHH:mm`. */
function localMinute(ms: number): string {
  return new Date(ms + 7 * 3_600_000).toISOString().slice(0, 16)
}

/** Who did each step and when, with notes, result or cancel reason (shown as text). */
export function TicketHistory({ events, className }: { events: readonly WorkOrderEvent[]; className?: string }) {
  if (!events.length) return <p className="text-[13px] text-muted-foreground">Chưa có sự kiện nào.</p>
  return <ol className={cn('grid gap-3 text-[14px]', className)}>
    {ticketSteps(events).map(step => <li key={step.key} className="grid gap-0.5 border-l-2 border-border pl-3">
      <span><span className="font-medium text-foreground">{step.label}</span> <span className="text-muted-foreground">· {step.at}</span></span>
      <span className="text-[13px] text-muted-foreground">{step.by}</span>
      {step.note && <span className="text-[13px] whitespace-pre-wrap break-words text-foreground">{step.note}</span>}
    </li>)}
  </ol>
}

/** Due time with an "overdue" word (not colour alone), as the server flags it. */
export function DueText({ ticket, overdue }: { ticket: WorkOrder; overdue: boolean }) {
  if (!ticket.dueAt) return <span className="text-muted-foreground">Không đặt hạn</span>
  return <span className="grid gap-0.5">
    <span className="whitespace-nowrap">{formatDateTime(ticket.dueAt)}</span>
    {overdue && <span className="w-fit rounded-full bg-status-danger px-2 py-0.5 text-xs font-medium text-status-danger-foreground">Quá hạn</span>}
  </span>
}

/** Priority in words; URGENT and HIGH stand out (never by colour alone). */
export function PriorityText({ priority }: { priority: WorkOrder['priority'] }) {
  const loud = priority === 'URGENT' || priority === 'HIGH'
  return <span className={cn('w-fit rounded-full px-2 py-0.5 text-xs font-medium whitespace-nowrap', priority === 'URGENT' ? 'bg-status-danger text-status-danger-foreground' : loud ? 'bg-status-warning text-status-warning-foreground' : 'bg-status-neutral text-status-neutral-foreground')}>
    {priorityLabel(priority)}
  </span>
}
