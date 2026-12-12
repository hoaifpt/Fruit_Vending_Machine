// "Việc theo cột" of a work order (backend #93, docs/work-orders.md): which job may be done on which column. The Admin
// (WORK_ORDER_MANAGE) adds a task (column, type, instructions), edits its instructions and takes out one nothing was done
// for, until the work order is sent for review; the STAFF assignee of an IN_PROGRESS work order does the work right here:
// Đợt 4 (ĐX-5) each OPEN task shows the gate buttons it needs (./task-gates-parts.tsx), marks a task done (REMOVE_DAMAGED, GATE_SERVICE, or once its condition holds),
// skips it with a reason the reviewer sees, or reopens one closed by hand. Most tasks complete by themselves when the column
// is in order. A work order started before tasks existed (legacyColumnScope) has none. Rules: ./work-order-tasks.ts.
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
import { HEADING, HINT, PANEL } from './payment-parts.tsx'
import type { TicketViewer } from './tickets.ts'
import { errorMessage, useApi } from './useApi.ts'
import {
  TASK_LIMIT, TASK_TEXT_MAX, TASK_TYPES, TASK_TYPE_HELP, TASK_TYPE_LABELS, blockedText, describeTaskError, duplicateTask, isLegacy, operateWarning,
  taskInputBody, taskProgressText, taskStatusLabel, taskSummaryText, taskTypeLabel,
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
      ? 'Làm từng việc ngay tại đây bằng các nút cổng của ngăn: lấy tô ra thì Mở tất cả → lấy tô → Đóng tất cả; tô kẹt thì Mở ngăn dưới → lấy tô → Đóng ngăn dưới. Khi đóng, ghi lại đã làm gì. Phần lớn việc tự xong khi ngăn đã ổn; việc rút hộp hỏng và kiểm tra cổng thì bấm “Đánh dấu xong”. Check-out cần mọi việc xong hoặc bỏ qua và mọi cổng đã đóng.'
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
          {working && task.status === 'OPEN' && gates.control(task.slotId, pairsOfTask(task.type))}
          <div className="flex flex-wrap gap-1.5 empty:hidden">
            {working && task.status === 'OPEN' && <>
              <Button type="button" size="sm" variant="outline" className={TOUCH} aria-label={`Đánh dấu xong việc ${taskTypeLabel(task.type).toLowerCase()} ngăn ${task.slotCode}`}
                disabled={!!busy} onClick={() => void run(task, 'done')}>{busy === `done|${task.id}` ? 'Đang lưu…' : 'Đánh dấu xong'}</Button>
              <Button type="button" size="sm" variant="outline" className={TOUCH} aria-label={`Bỏ qua việc ${taskTypeLabel(task.type).toLowerCase()} ngăn ${task.slotCode}`}
                onClick={() => setDialog({ kind: 'skip', task })}>Bỏ qua</Button>
            </>}
            {working && (task.status === 'SKIPPED' || (task.status === 'DONE' && task.doneBy?.id)) && <Button type="button" size="sm" variant="outline" className={TOUCH}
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
