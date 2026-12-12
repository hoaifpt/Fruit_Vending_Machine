// "Việc theo cột" of a work order (backend #93, docs/work-orders.md): which job may be done on which column. The Admin
// (WORK_ORDER_MANAGE) adds a task (column, type, instructions), edits its instructions and takes out one nothing was done
// for, until the work order is sent for review; the STAFF assignee of an IN_PROGRESS work order does the work right here:
// Đợt 4 (luồng staff) every column with an OPEN task shows all six gate buttons (./task-gates-parts.tsx), pressed freely
// and closed without any form. Taking bowls out (expired, damaged, empty the column): a damaged-bowls task first asks how
// many bowls must go, then the gates, then "Sang bước tiếp theo" (every gate of the column closed) asks how many came
// out, compares it with the system and finishes the task. A stuck bowl still asks who got it at "Đóng ngăn dưới"; a gate
// check is marked done. Any task can be skipped with a reason the reviewer sees. Rules: ./work-order-tasks.ts.
import { useState } from 'react'
import { Columns3 } from 'lucide-react'
import { toast } from 'sonner'
import { slotsApi, workOrderTasksApi } from '../api/resources.ts'
import type { WorkOrder, WorkOrderTask } from '../api/resources.ts'
import { Button } from '../components/ui/button.tsx'
import { FormField } from '../components/ui/form-field.tsx'
import { NativeSelect, Textarea } from '../components/ui/input.tsx'
import { cn } from '../lib/cn.ts'
import { formatDateTime } from '../lib/format.ts'
import { ConfirmDialog, ErrorState, FormSheet, Loading, useForm } from './kit.tsx'
import { TicketGatesState, pairsOfTask, useTicketGates } from './task-gates-parts.tsx'
import type { TicketGates } from './task-gates-parts.tsx'
import { anyOpen, gatesOf } from './slot-control.ts'
import { Input } from '../components/ui/input.tsx'
import { HEADING, HINT, PANEL } from './payment-parts.tsx'
import type { TicketViewer } from './tickets.ts'
import { errorMessage, useApi } from './useApi.ts'
import {
  TASK_LIMIT, TASK_TEXT_MAX, TASK_TYPES, TASK_TYPE_HELP, TASK_TYPE_LABELS, blockedText, describeTaskError, duplicateTask, inspectionBody, isLegacy,
  needsInspection, needsResult, operateWarning, resultBody, resultCompareText, taskInputBody, taskProgressText, taskStatusLabel, taskSummaryText, taskTypeLabel,
} from './work-order-tasks.ts'

const TOUCH = 'max-sm:h-11'
const WARN_BOX = 'mb-3 rounded-lg border border-status-warning-foreground/30 bg-status-warning px-3.5 py-2.5 text-[13px] text-status-warning-foreground'
const STATUS_TONE: Record<string, string> = { OPEN: 'bg-status-warning text-status-warning-foreground', DONE: 'bg-primary/10 text-primary', SKIPPED: 'bg-muted text-muted-foreground' }

/** Who may change the task list: a manager, while the work order is not sent for review, done or cancelled. */
export const mayPlanTasks = (ticket: Pick<WorkOrder, 'status'>, viewer: Pick<TicketViewer, 'canWrite'>) =>
  viewer.canWrite && (ticket.status === 'OPEN' || ticket.status === 'ASSIGNED' || ticket.status === 'IN_PROGRESS')
/** Who works the tasks: the assignee of an IN_PROGRESS work order (the backend allows nobody else). */
export const mayWorkTasks = (ticket: Pick<WorkOrder, 'status' | 'assignee'>, viewer: Pick<TicketViewer, 'userId' | 'canExecute'>) =>
  viewer.canExecute && ticket.status === 'IN_PROGRESS' && !!viewer.userId && ticket.assignee?.id === viewer.userId

type Dialog = { kind: 'add' } | { kind: 'edit'; task: WorkOrderTask } | { kind: 'remove'; task: WorkOrderTask } | { kind: 'skip'; task: WorkOrderTask }

export function TasksPanel({ ticket, viewer, changed }: { ticket: WorkOrder; viewer: TicketViewer; changed: () => void }) {
  const legacy = isLegacy(ticket)
  const [tick, setTick] = useState(0)
  const tasks = useApi(signal => (legacy ? Promise.resolve(undefined) : workOrderTasksApi.list(ticket.id!, signal)), `${ticket.id}|tasks|${legacy}|${ticket.version}|${ticket.updatedAt}|${tick}`)
  const [dialog, setDialog] = useState<Dialog | null>(null)
  const [busy, setBusy] = useState('')
  const [failure, setFailure] = useState('')
  const planning = mayPlanTasks(ticket, viewer)
  const working = mayWorkTasks(ticket, viewer)
  const warning = operateWarning(ticket)
  const refresh = () => { setTick(value => value + 1); changed() }
  const gates = useTicketGates(ticket, tasks.data, working && !legacy, refresh)
  if (legacy) return null
  const list = tasks.data ?? []
  if (!planning && !list.length && !warning && tasks.data) return null
  // A column whose gate is still open, with no OPEN task showing its buttons: its close stays reachable.
  const taskSlots = new Set(list.filter(task => task.status === 'OPEN').map(task => task.slotId))
  const strayOpen = working ? gates.openSlots.filter(slot => !taskSlots.has(slot.id)) : []

  async function run(task: WorkOrderTask, what: 'done' | 'reopen') {
    if (busy) return
    setBusy(`${what}|${task.id}`); setFailure('')
    try {
      await (what === 'done' ? workOrderTasksApi.done(ticket.id!, task.id!) : workOrderTasksApi.reopen(ticket.id!, task.id!))
      refresh()
    } catch (error) {
      setFailure(errorMessage(describeTaskError(error)))
      refresh()
    } finally { setBusy('') }
  }

  const summary = taskSummaryText(ticket.taskSummary)
  return <section className={PANEL} aria-labelledby="ticket-tasks">
    <h2 id="ticket-tasks" className={cn(HEADING, 'flex flex-wrap items-center justify-between gap-2')}>
      <span className="flex items-center gap-2"><Columns3 className="size-4" aria-hidden="true" />Việc theo cột</span>
      {summary && <span className="text-[13px] font-normal text-muted-foreground">{summary}</span>}
    </h2>
    {warning && <p role="alert" className={WARN_BOX}>{warning}</p>}
    <p className={HINT}>{working
      ? 'Mỗi ngăn có đủ 6 nút: mở/đóng ngăn trên, mở/đóng ngăn dưới, mở/đóng tất cả, bấm bao nhiêu lần cũng được. Làm xong và đóng hết cổng thì bấm “Sang bước tiếp theo”, nhập số tô đã lấy ra và đối chiếu. Việc rút tô hỏng cần kiểm tra cả ngăn và ghi số tô cần bỏ trước. Check-out cần mọi việc xong hoặc bỏ qua và mọi cổng đã đóng.'
      : 'Mỗi việc nói rõ nhân viên được làm gì trên ngăn nào (rút hộp hết hạn / kẹt / hỏng, xả cả cột, kiểm tra cổng nạp). Ngoài các việc này nhân viên chỉ được đóng cột và đóng cổng nạp.'}</p>
    {planning && <div className="mb-3 flex flex-wrap items-center gap-2">
      <Button type="button" variant="outline" size="sm" className={TOUCH} data-focus-key={`ticket-task-add-${ticket.id}`}
        disabled={list.length >= TASK_LIMIT} onClick={() => setDialog({ kind: 'add' })}>Thêm việc</Button>
      {list.length >= TASK_LIMIT && <span className="text-[13px] text-muted-foreground">Đã đủ {TASK_LIMIT} việc.</span>}
    </div>}
    {working && <TicketGatesState gates={gates} />}
    {strayOpen.length > 0 && <div className="mb-3 grid gap-2 rounded-lg border border-destructive/30 px-3.5 py-3">
      <p className="text-[13px] font-medium text-destructive">Cổng còn mở: ngăn {strayOpen.map(slot => slot.slotCode).join(', ')}. Đóng lại trước khi check-out.</p>
      {strayOpen.map(slot => <div key={slot.id}>{gates.control(slot.id, [])}</div>)}
    </div>}
    {failure && <p role="alert" className="mb-3 rounded-lg border border-destructive/30 bg-destructive/8 px-3.5 py-2.5 text-[13px] text-destructive">{failure}</p>}
    {tasks.error && !tasks.data ? <ErrorState error={tasks.error} retry={tasks.reload} />
      : !tasks.data ? <Loading label="Đang tải việc theo cột…" rows={2} />
      : !list.length ? <p className="text-[13px] text-muted-foreground">Phiếu chưa có việc theo cột: nhân viên chưa rút hộp hay xả cột được theo phiếu này. Bấm “Thêm việc” nếu cần.</p>
      : <ol className="grid gap-2.5">
        {list.map(task => <li key={task.id} className="grid gap-1.5 rounded-lg border px-3.5 py-3 text-[14px]">
          <div className="flex flex-wrap items-center gap-2">
            <span className="font-mono font-medium">Ngăn {task.slotCode}</span>
            <span className="font-medium">{taskTypeLabel(task.type)}</span>
            <span className={cn('rounded-full px-2 py-0.5 text-xs font-medium', STATUS_TONE[task.status ?? ''] ?? 'bg-muted')}>{taskStatusLabel(task.status)}</span>
          </div>
          {task.instructions && <p className="text-[13px] whitespace-pre-wrap break-words">Hướng dẫn: {task.instructions}</p>}
          {taskProgressText(task) && <p className="text-[13px] text-muted-foreground">{taskProgressText(task)}{task.commands?.length ? ` · ${task.commands.length} lệnh` : ''}</p>}
          {task.status === 'OPEN' && working && task.blockedReason && <p className="text-[13px] text-muted-foreground">Chưa thao tác được: {blockedText(task.blockedReason)}</p>}
          {task.status === 'SKIPPED' && <p className="text-[13px]">Lý do bỏ qua: {task.skipReason || '—'}</p>}
          {task.status === 'DONE' && <p className="text-xs text-muted-foreground">{task.doneBy?.fullName ? `Xong bởi ${task.doneBy.fullName}` : 'Hệ thống tự đánh dấu xong khi ngăn đã ổn'} · {formatDateTime(task.doneAt)}</p>}
          {working && task.status === 'OPEN' && <TaskWork ticket={ticket} task={task} gates={gates} showGates={firstOfColumn(list, task)} changed={refresh} />}
          <div className="flex flex-wrap gap-1.5 empty:hidden">
            {working && task.status === 'OPEN' && <>
              {!needsResult(task) && <Button type="button" size="sm" variant="outline" className={TOUCH} aria-label={`Đánh dấu xong việc ${taskTypeLabel(task.type).toLowerCase()} ngăn ${task.slotCode}`}
                disabled={!!busy} onClick={() => void run(task, 'done')}>{busy === `done|${task.id}` ? 'Đang lưu…' : 'Đánh dấu xong'}</Button>}
              <Button type="button" size="sm" variant="outline" className={TOUCH} aria-label={`Bỏ qua việc ${taskTypeLabel(task.type).toLowerCase()} ngăn ${task.slotCode}`}
                onClick={() => setDialog({ kind: 'skip', task })}>Bỏ qua</Button>
            </>}
            {working && (task.status === 'SKIPPED' || (task.status === 'DONE' && task.doneBy?.id && typeof task.reportedCount !== 'number')) && <Button type="button" size="sm" variant="outline" className={TOUCH}
              disabled={!!busy} onClick={() => void run(task, 'reopen')}>{busy === `reopen|${task.id}` ? 'Đang mở lại…' : 'Mở lại'}</Button>}
            {planning && <Button type="button" size="sm" variant="outline" className={TOUCH} aria-label={`Sửa hướng dẫn việc ngăn ${task.slotCode}`}
              onClick={() => setDialog({ kind: 'edit', task })}>Sửa hướng dẫn</Button>}
            {planning && !task.removedCount && !task.commands?.length && <Button type="button" size="sm" variant="outline" className={TOUCH} aria-label={`Bỏ việc ${taskTypeLabel(task.type).toLowerCase()} ngăn ${task.slotCode}`}
              onClick={() => setDialog({ kind: 'remove', task })}>Bỏ việc</Button>}
          </div>
        </li>)}
      </ol>}
    {dialog?.kind === 'add' && <AddTaskSheet ticket={ticket} tasks={list} close={() => setDialog(null)} changed={refresh} />}
    {dialog?.kind === 'edit' && <EditTaskSheet ticket={ticket} task={dialog.task} close={() => setDialog(null)} changed={refresh} />}
    {dialog?.kind === 'skip' && <SkipTaskSheet ticket={ticket} task={dialog.task} close={() => setDialog(null)} changed={refresh} />}
    {dialog?.kind === 'remove' && <ConfirmDialog title={`Bỏ việc ngăn ${dialog.task.slotCode}?`} confirmLabel="Bỏ việc" danger close={() => setDialog(null)}
      successMessage="Đã bỏ việc" successDescription={`${taskTypeLabel(dialog.task.type)} · ngăn ${dialog.task.slotCode}`}
      message={<p>Việc “{taskTypeLabel(dialog.task.type)}” của ngăn {dialog.task.slotCode} được bỏ khỏi phiếu (ghi vào lịch sử phiếu). Chỉ bỏ được khi chưa có hộp nào được rút hay lệnh nào được gửi cho việc này.</p>}
      onConfirm={async () => {
        try { await workOrderTasksApi.remove(ticket.id!, dialog.task.id!) } catch (error) { refresh(); throw describeTaskError(error) }
        refresh()
      }} />}
  </section>
}

/** The six buttons of a column are shown once, under its first OPEN task that is past its inspection. */
const firstOfColumn = (list: readonly WorkOrderTask[], task: WorkOrderTask) =>
  list.find(candidate => candidate.slotId === task.slotId && candidate.status === 'OPEN' && !needsInspection(candidate))?.id === task.id

/**
 * The work of one OPEN task at the machine: the inspection of a damaged-bowls task, the six buttons, then "Sang bước tiếp
 * theo" (every gate of the column closed, no command running) and the count taken out, compared with the system.
 */
function TaskWork({ ticket, task, gates, showGates, changed }: { ticket: WorkOrder; task: WorkOrderTask; gates: TicketGates; showGates: boolean; changed: () => void }) {
  const [step, setStep] = useState<'gates' | 'result'>('gates')
  if (needsInspection(task)) return <InspectForm ticket={ticket} task={task} changed={changed} />
  const slot = gates.slotOf(task.slotId)
  const open = slot ? anyOpen(gatesOf(slot)) : false
  if (step === 'result' && needsResult(task)) return <ResultForm ticket={ticket} task={task} present={gates.summaryOf(task.slotId)?.occupiedCount}
    back={() => setStep('gates')} changed={changed} />
  return <div className="grid gap-2">
    {showGates && gates.control(task.slotId, pairsOfTask(task.type))}
    {needsResult(task) && <div className="grid gap-1">
      <Button type="button" className={cn(TOUCH, 'w-fit')} aria-disabled={open || !!gates.running || undefined}
        onClick={() => { if (!open && !gates.running) setStep('result') }}>Sang bước tiếp theo</Button>
      {open && <span className="text-[13px] text-muted-foreground">Đóng hết cổng của ngăn {task.slotCode} trước khi sang bước tiếp theo.</span>}
      {!open && gates.running && <span className="text-[13px] text-muted-foreground">Chờ máy làm xong lệnh đang chạy.</span>}
    </div>}
  </div>
}

/** REMOVE_DAMAGED, before the gates: check every bowl of the column and say how many must go and what is wrong. */
function InspectForm({ ticket, task, changed }: { ticket: WorkOrder; task: WorkOrderTask; changed: () => void }) {
  const [values, setValues] = useState({ count: '', note: '' })
  const [errors, setErrors] = useState<Record<string, string>>({})
  const [failure, setFailure] = useState('')
  const [pending, setPending] = useState(false)
  async function save() {
    if (pending) return
    const { body, errors: problems } = inspectionBody(values)
    if (!body) { setErrors(problems ?? {}); return }
    setPending(true); setFailure(''); setErrors({})
    try {
      await workOrderTasksApi.inspect(ticket.id!, task.id!, body)
      toast.success('Đã ghi kết quả kiểm tra', { description: `Ngăn ${task.slotCode}: ${body.count} tô hỏng cần bỏ.` })
      changed()
    } catch (error) {
      setFailure(errorMessage(describeTaskError(error)))
      changed()
    } finally { setPending(false) }
  }
  return <div className="grid gap-3 rounded-lg border border-dashed px-3 py-3">
    <p className="text-[13px] font-medium">Bước 1: kiểm tra toàn bộ tô trong ngăn {task.slotCode}</p>
    <FormField label="Số tô hỏng cần bỏ" required error={errors.count || undefined} hint="Nhập 0 nếu không có tô nào hỏng.">
      <Input value={values.count} inputMode="numeric" className="h-11 text-base sm:w-32 sm:text-sm" onChange={event => { const count = event.target.value; setValues(previous => ({ ...previous, count })); setErrors(previous => ({ ...previous, count: '' })) }} />
    </FormField>
    <FormField label="Tô hỏng thế nào" required error={errors.note || undefined} hint={`Ví dụ “móp nắp, rỉ nước”. ${values.note.trim().length}/${TASK_TEXT_MAX} ký tự.`}>
      <Textarea value={values.note} maxLength={TASK_TEXT_MAX} className="max-sm:text-base" onChange={event => { const note = event.target.value; setValues(previous => ({ ...previous, note })); setErrors(previous => ({ ...previous, note: '' })) }} />
    </FormField>
    {failure && <p role="alert" className="text-[13px] text-destructive">{failure}</p>}
    <Button type="button" className={cn(TOUCH, 'w-fit')} disabled={pending} onClick={save}>{pending ? 'Đang lưu…' : 'Lưu và mở cổng'}</Button>
  </div>
}

/** After the gates: how many bowls came out, compared with what the system expects; a difference needs a reason. */
function ResultForm({ ticket, task, present, back, changed }: { ticket: WorkOrder; task: WorkOrderTask; present?: number; back: () => void; changed: () => void }) {
  const [values, setValues] = useState({ count: '', note: '' })
  const [errors, setErrors] = useState<Record<string, string>>({})
  const [failure, setFailure] = useState('')
  const [pending, setPending] = useState(false)
  const expected = task.expectedCount
  const typed = /^\d{1,3}$/.test(values.count.trim()) ? Number(values.count.trim()) : null
  const compare = typed === null ? '' : resultCompareText(typed, expected)
  const differs = typed !== null && typeof expected === 'number' && typed !== expected
  async function save() {
    if (pending) return
    const { body, errors: problems } = resultBody(values, expected, present)
    if (!body) { setErrors(problems ?? {}); return }
    setPending(true); setFailure(''); setErrors({})
    try {
      await workOrderTasksApi.result(ticket.id!, task.id!, body)
      toast.success('Đã đối chiếu, việc đã xong', { description: `Ngăn ${task.slotCode}: lấy ra ${body.count} tô.` })
      changed()
    } catch (error) {
      setFailure(errorMessage(describeTaskError(error)))
      changed()
    } finally { setPending(false) }
  }
  const what = task.type === 'REMOVE_EXPIRED' ? 'tô hết hạn' : task.type === 'REMOVE_DAMAGED' ? 'tô hỏng cần bỏ (theo lúc kiểm tra)' : 'tô trong ngăn'
  return <div className="grid gap-3 rounded-lg border border-dashed px-3 py-3">
    <p className="text-[13px] font-medium">Nhập số tô đã lấy ra và đối chiếu</p>
    {typeof expected === 'number' && <p className="text-[13px]">Hệ thống ghi nhận <strong className="font-semibold">{expected}</strong> {what}.</p>}
    <FormField label="Số tô đã lấy ra" required error={errors.count || undefined} hint={compare || 'Nhập 0 nếu không lấy tô nào.'}>
      <Input value={values.count} inputMode="numeric" className="h-11 text-base sm:w-32 sm:text-sm" onChange={event => { const count = event.target.value; setValues(previous => ({ ...previous, count })); setErrors(previous => ({ ...previous, count: '' })) }} />
    </FormField>
    {differs && <FormField label="Lý do lệch" required error={errors.note || undefined} hint={`${values.note.trim().length}/${TASK_TEXT_MAX} ký tự.`}>
      <Textarea value={values.note} maxLength={TASK_TEXT_MAX} className="max-sm:text-base" onChange={event => { const note = event.target.value; setValues(previous => ({ ...previous, note })); setErrors(previous => ({ ...previous, note: '' })) }} />
    </FormField>}
    {failure && <p role="alert" className="text-[13px] text-destructive">{failure}</p>}
    <div className="flex flex-wrap gap-2">
      <Button type="button" className={TOUCH} disabled={pending} onClick={save}>{pending ? 'Đang lưu…' : 'Xác nhận đối chiếu'}</Button>
      <Button type="button" variant="outline" className={TOUCH} disabled={pending} onClick={back}>Quay lại thao tác cổng</Button>
    </div>
  </div>
}

/** Column, type (with what it allows) and instructions; a column that already has that type is refused before sending. */
function AddTaskSheet({ ticket, tasks, close, changed }: { ticket: WorkOrder; tasks: readonly WorkOrderTask[]; close: () => void; changed: () => void }) {
  const form = useForm({ slotId: '', type: '', instructions: '' })
  const { values, errors } = form
  const slots = useApi(signal => slotsApi.list(ticket.machineId!, { page: 0, size: 100 }, signal), `${ticket.machineId}|task-slots`)
  return <FormSheet title="Thêm việc theo cột" submitLabel="Thêm việc" close={close} onFieldErrors={form.setErrors}
    successMessage="Đã thêm việc" successDescription={`Phiếu ${ticket.code ?? ''}`}
    description={ticket.status === 'IN_PROGRESS' ? 'Phiếu đang được thực hiện: người phụ trách nhận thông báo về việc mới.' : 'Nhân viên chỉ thao tác được trên ngăn và theo loại việc có trong phiếu.'}
    onSubmit={async () => {
      const { body, errors: problems } = taskInputBody(values)
      if (!body) form.fail(problems ?? {})
      if (duplicateTask(tasks, values.slotId, values.type)) form.fail({ type: 'Ngăn này đã có việc cùng loại.' })
      let added
      try { added = await workOrderTasksApi.add(ticket.id!, body!) } catch (error) { throw describeTaskError(error) }
      changed()
      if (added?.requiresEmptyColumn) toast.warning('Có hộp cần rút nằm sau hộp tốt', { description: 'Lệnh rút hộp đáy không tới được các hộp đó: thêm việc “Xả cả cột” cho ngăn này nếu cần.', duration: 15_000 })
    }}>
    <FormField label="Ngăn" required error={errors.slotId} className="mb-3">
      <NativeSelect value={values.slotId} className="max-sm:h-11 max-sm:text-base" onChange={event => form.set('slotId')(event.target.value)}>
        <option value="">{slots.data ? 'Chọn ngăn' : 'Đang tải ngăn…'}</option>
        {(slots.data?.content ?? []).map(slot => <option key={slot.id} value={slot.id}>Ngăn {slot.slotCode}</option>)}
      </NativeSelect>
    </FormField>
    {slots.error && <p role="alert" className="mb-3 text-[13px] text-destructive">Không tải được danh sách ngăn: {errorMessage(slots.error)}</p>}
    <FormField label="Loại việc" required error={errors.type} hint={values.type ? TASK_TYPE_HELP[values.type as keyof typeof TASK_TYPE_HELP] : undefined} className="mb-3">
      <NativeSelect value={values.type} className="max-sm:h-11 max-sm:text-base" onChange={event => form.set('type')(event.target.value)}>
        <option value="">Chọn loại việc</option>
        {TASK_TYPES.map(type => <option key={type} value={type} disabled={duplicateTask(tasks, values.slotId, type)}>{TASK_TYPE_LABELS[type]}</option>)}
      </NativeSelect>
    </FormField>
    <FormField label="Hướng dẫn (không bắt buộc)" error={errors.instructions} hint={`${values.instructions.trim().length}/${TASK_TEXT_MAX} ký tự.`}>
      <Textarea value={values.instructions} maxLength={TASK_TEXT_MAX} className="max-sm:text-base" onChange={event => form.set('instructions')(event.target.value)} />
    </FormField>
  </FormSheet>
}

function EditTaskSheet({ ticket, task, close, changed }: { ticket: WorkOrder; task: WorkOrderTask; close: () => void; changed: () => void }) {
  const form = useForm({ instructions: task.instructions ?? '' })
  const text = form.values.instructions
  return <FormSheet title={`Sửa hướng dẫn · ngăn ${task.slotCode}`} submitLabel="Lưu" close={close} onFieldErrors={form.setErrors}
    successMessage="Đã lưu hướng dẫn" successDescription={`${taskTypeLabel(task.type)} · ngăn ${task.slotCode}`}
    description="Chỉ đổi được hướng dẫn; muốn đổi ngăn hay loại việc thì bỏ việc này và thêm việc mới."
    onSubmit={async () => {
      if (text.trim().length > TASK_TEXT_MAX) form.fail({ instructions: `Tối đa ${TASK_TEXT_MAX} ký tự.` })
      try { await workOrderTasksApi.update(ticket.id!, task.id!, { instructions: text.trim() || undefined, version: task.version ?? 0 }) } catch (error) { changed(); throw describeTaskError(error) }
      changed()
    }}>
    <FormField label="Hướng dẫn" error={form.errors.instructions} hint={`${text.trim().length}/${TASK_TEXT_MAX} ký tự.`}>
      <Textarea value={text} maxLength={TASK_TEXT_MAX} className="max-sm:text-base" onChange={event => form.set('instructions')(event.target.value)} />
    </FormField>
  </FormSheet>
}

function SkipTaskSheet({ ticket, task, close, changed }: { ticket: WorkOrder; task: WorkOrderTask; close: () => void; changed: () => void }) {
  const form = useForm({ reason: '' })
  const reason = form.values.reason
  return <FormSheet title={`Bỏ qua việc ngăn ${task.slotCode}?`} submitLabel="Bỏ qua việc" close={close} onFieldErrors={form.setErrors}
    successMessage="Đã bỏ qua việc" successDescription={`${taskTypeLabel(task.type)} · ngăn ${task.slotCode}`}
    description="Người duyệt sẽ thấy lý do. Có thể mở lại việc trước khi gửi duyệt."
    onSubmit={async () => {
      const text = reason.trim()
      if (!text) form.fail({ reason: 'Nhập lý do bỏ qua.' })
      if (text.length > TASK_TEXT_MAX) form.fail({ reason: `Tối đa ${TASK_TEXT_MAX} ký tự.` })
      try { await workOrderTasksApi.skip(ticket.id!, task.id!, text) } catch (error) { changed(); throw describeTaskError(error) }
      changed()
    }}>
    <FormField label="Lý do bỏ qua" required error={form.errors.reason} hint={`Ví dụ “Ngăn đã được xả ở phiếu khác”. ${reason.trim().length}/${TASK_TEXT_MAX} ký tự.`}>
      <Textarea value={reason} maxLength={TASK_TEXT_MAX} className="max-sm:text-base" onChange={event => form.set('reason')(event.target.value)} />
    </FormField>
  </FormSheet>
}
