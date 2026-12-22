// "Thực hiện phiếu" (ko 19/12/2026): a MAINTENANCE / INCIDENT work order carried out in the same four steps as a
// restock, made for a phone at the machine: (1) check in with a photo, (2) the six gate buttons of every column with an
// OPEN task, pressed freely, (3) the result of each task and the checklist, (4) compare tasks and results, then check out
// with a note and photos (the machine is back on sale). Route /admin/tickets/:id/work. Rules: ../ticket-work.ts.
// API (api.yaml): POST /work-orders/{id}/check-in, GET /work-orders/{id}/tasks, POST /machines/{machineId}/slots/{slotId}/
// maintenance-commands (under the work order, by its assignee), POST .../tasks/{taskId}/result | done | skip,
// POST /work-orders/{id}/check-out. Nothing is deleted.
import { useEffect, useRef, useState } from 'react'
import { Check } from 'lucide-react'
import { toast } from 'sonner'
import { ApiError } from '../../api/client.ts'
import { workOrderTasksApi, workOrdersApi } from '../../api/resources.ts'
import type { WorkOrder, WorkOrderTask } from '../../api/resources.ts'
import { Button } from '../../components/ui/button.tsx'
import { FormField } from '../../components/ui/form-field.tsx'
import { Textarea } from '../../components/ui/input.tsx'
import { cn } from '../../lib/cn.ts'
import { formatDateTime } from '../../lib/format.ts'
import { alertHeadline } from '../alerts.ts'
import { PhotoPicker } from '../check-photos.tsx'
import { ErrorState, Link, Loading, PageHead } from '../kit.tsx'
import { ALL_PAIRS, anyOpen, gatesOf } from '../slot-control.ts'
import { TicketGatesState, useTicketGates } from '../task-gates-parts.tsx'
import {
  WORK_STEP_KEYS, WORK_STEP_LABELS, checkedInText, checkedOutText, checkoutBlockers, emptyHeadBlockers, resultBlockers, shownWorkStep, taskOutcomeText, usesWorkScreen, workProgress, workStep, workStepState,
} from '../ticket-work.ts'
import type { WorkStep, WorkStepKey } from '../ticket-work.ts'
import { CHECK_OUT_MAX_PHOTOS, TICKET_LIMITS, assigneeText, checkOutErrors, isClosed, mayExecute, ticketActionError, ticketPath } from '../tickets.ts'
import type { TicketViewer } from '../tickets.ts'
import { errorMessage, useApi } from '../useApi.ts'
import { ChecklistPanel } from '../work-order-evidence-parts.tsx'
import { photosOfItem } from '../work-order-evidence.ts'
import { useAttachments, useEvidenceViewer } from '../work-order-evidence-hooks.ts'
import { TicketUnavailable, loadTicket } from '../work-order-load.ts'
import { TASK_TYPE_HELP, isLegacy, taskTypeLabel } from '../work-order-tasks.ts'
import { TasksPanel, mayWorkTasks } from '../work-order-tasks-parts.tsx'

const PANEL = 'min-w-0 rounded-xl border bg-card p-4 shadow-xs sm:p-5'
const ERROR_BOX = 'rounded-lg border border-destructive/30 bg-destructive/8 px-3.5 py-2.5 text-[13px] text-destructive'
const NOTE_BOX = 'rounded-lg border bg-muted/40 px-3.5 py-2.5 text-[13px]'
const CARD = 'grid gap-3 rounded-lg border px-3.5 py-3'
const BIG = 'h-11 w-full sm:w-auto'
const LINK = 'font-medium text-primary underline underline-offset-4 focus-visible:rounded-sm focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring'
const HEADING = 'font-medium focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring'
const CHECK = 'mt-0.5 size-4 shrink-0 accent-primary focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring'
const BACK_LIST = { to: '/admin/tickets', label: 'Danh sách phiếu công việc' }

function TicketWorkPage({ ticketId }: { ticketId: string }) {
  const state = useApi(signal => loadTicket(ticketId, signal), `work|${ticketId}`)
  const ticket = state.data
  if (state.error && !ticket) {
    if (state.error instanceof TicketUnavailable) return <>
      <PageHead title={state.error.kind === 'missing' ? 'Chưa có dữ liệu phiếu công việc' : 'Không tìm thấy phiếu'} back={BACK_LIST} />
      <div role="alert" className="px-4 py-10 text-center text-muted-foreground">
        <p>{state.error.message}</p>
        <p className="mt-3!"><Button asChild variant="outline" className="h-11"><Link to={BACK_LIST.to}>Về danh sách phiếu</Link></Button></p>
      </div>
    </>
    return <><PageHead title="Thực hiện phiếu" back={BACK_LIST} /><ErrorState error={state.error} retry={state.reload} /></>
  }
  if (!ticket) return <><PageHead title="Thực hiện phiếu" back={BACK_LIST} /><Loading label="Đang tải phiếu…" rows={5} /></>
  const back = { to: ticketPath(ticket.id), label: 'Chi tiết phiếu' }
  if (!usesWorkScreen(ticket)) return <>
    <PageHead title={ticket.title ?? 'Phiếu công việc'} back={back} subtitle={`Máy ${ticket.machineCode}`} />
    <div role="status" className={cn(PANEL, 'grid gap-3 text-[14px]')}>
      <p>Phiếu nạp hàng được làm theo từng bước ở màn “Thực hiện nạp hàng”.</p>
      <p><Button asChild variant="outline" className={BIG}><Link to={`${back.to}/restock`}>Mở màn nạp hàng</Link></Button></p>
    </div>
  </>
  return <WorkRun ticket={ticket} reloadTicket={state.reload} back={back} />
}

function WorkRun({ ticket, reloadTicket, back }: { ticket: WorkOrder; reloadTicket: () => void; back: { to: string; label: string } }) {
  const viewer = useEvidenceViewer()
  const ticketId = ticket.id!
  const attachments = useAttachments(ticket)
  const [tick, setTick] = useState(0)
  const refresh = () => { setTick(value => value + 1); reloadTicket() }
  const withTasks = !isLegacy(ticket)
  const tasks = useApi(signal => (withTasks ? workOrderTasksApi.list(ticketId, signal) : Promise.resolve(undefined)), `work-tasks|${ticketId}|${withTasks}|${tick}|${ticket.version}`)
  const working = mayWorkTasks(ticket, viewer)
  const gates = useTicketGates(ticket, tasks.data, working, refresh)
  const emptyHeads = gates.emptyHeads.map(slot => slot.slotCode ?? '?')
  const resultBlocked = [...resultBlockers(withTasks ? tasks.data : [], ticket.checklist, itemId => photosOfItem(attachments.data, itemId).length), ...emptyHeadBlockers(emptyHeads)]
  const openColumns = gates.openSlots.map(slot => slot.slotCode ?? '?')
  const derived = workStep({ status: ticket.status, gatesOpen: openColumns.length, running: !!gates.running, tasks: withTasks ? tasks.data : [] })
  const [chosen, setChosen] = useState<WorkStepKey | null>(null)
  const step = shownWorkStep(derived, chosen, openColumns.length)
  const progress = workProgress(step)
  const executes = mayExecute(ticket, viewer) && !!ticket.assignee?.id

  const headingRef = useRef<HTMLHeadingElement>(null)
  const previous = useRef<WorkStep | null>(null)
  useEffect(() => {
    if (previous.current && previous.current !== step) headingRef.current?.focus()
    previous.current = step
  }, [step])

  return <>
    <PageHead title={ticket.title ?? 'Phiếu công việc'} back={back}
      subtitle={`${ticket.type === 'INCIDENT' ? 'Sự cố' : 'Bảo trì'} · ${ticket.code ?? ''} · máy ${ticket.machineCode}${ticket.machineName ? ` · ${ticket.machineName}` : ''}`} />
    <div className="mx-auto grid max-w-2xl gap-4">
      <StepBar step={step} progress={progress} />
      {!executes && !isClosed(ticket) && <p role="status" className={NOTE_BOX}>
        {ticket.assignee?.id
          ? <>Phiếu này giao cho <strong className="font-medium">{assigneeText(ticket)}</strong>; chỉ người được giao thực hiện các bước. Bạn đang xem tiến độ.</>
          : 'Phiếu chưa có người phụ trách nên chưa thực hiện được. Quản trị viên phân công ở trang chi tiết phiếu.'}
      </p>}
      <section className={PANEL} aria-labelledby="work-step-title">
        <h2 id="work-step-title" ref={headingRef} tabIndex={-1} className={cn('mb-3 text-base font-semibold', HEADING)}>
          {step === 'done' ? (ticket.status === 'CANCELLED' ? 'Phiếu đã hủy' : 'Phiếu đã hoàn tất') : `Bước ${progress.index}/${progress.total}: ${progress.label}`}
        </h2>
        {step === 'start' && <StartStep ticket={ticket} viewer={viewer} executes={executes} started={refresh} />}
        {step === 'operate' && <OperateStep tasks={withTasks ? tasks : undefined} gates={gates} working={working} openColumns={openColumns} next={() => setChosen('result')} />}
        {step === 'result' && <div className="grid gap-3">
          <p className="text-[13px] text-muted-foreground">Ghi kết quả từng việc bên dưới (số hộp đã lấy ra, “Đánh dấu xong” hoặc “Bỏ qua” kèm lý do), đánh dấu danh sách kiểm tra nếu có, rồi bấm “Sang bước tiếp theo” ở cuối trang.</p>
        </div>}
        {step === 'checkout' && <CheckoutStep ticket={ticket} tasks={withTasks ? tasks.data : []} openColumns={openColumns} emptyHeads={emptyHeads} readOnly={!executes}
          back={() => setChosen('result')} completed={() => { setChosen(null); refresh() }} />}
        {step === 'done' && <DoneStep ticket={ticket} tasks={tasks.data} />}
      </section>
      {/* Step 3: the tasks (results, done, skip) and the checklist live in their usual panels. */}
      {step === 'result' && withTasks && <div className="empty:hidden [&>section]:mb-0"><TasksPanel ticket={ticket} viewer={viewer} gatesElsewhere changed={refresh} /></div>}
      {step === 'result' && <div className="empty:hidden [&>section]:mb-0"><ChecklistPanel ticket={ticket} viewer={viewer} attachments={attachments} changed={() => { reloadTicket(); attachments.reload() }} /></div>}
      {/* ko 19/12/2026: the way on sits after the tasks and the checklist, and waits until they are done. */}
      {step === 'result' && working && <section className={PANEL} aria-label="Sang bước đối chiếu">
        {resultBlocked.length > 0 && <ul role="status" className="mb-3 grid gap-1 text-[13px] text-destructive">{resultBlocked.map(text => <li key={text}>{text}</li>)}</ul>}
        <div className="grid gap-2 sm:flex sm:flex-wrap">
          <Button type="button" className={cn(BIG, resultBlocked.length > 0 && 'cursor-not-allowed opacity-50')} aria-disabled={resultBlocked.length > 0 || undefined} onClick={() => { if (!resultBlocked.length) setChosen('checkout') }}>Sang bước tiếp theo</Button>
          {((withTasks && (tasks.data?.length ?? 0) > 0) || emptyHeads.length > 0) && <Button type="button" variant="outline" className={BIG} onClick={() => setChosen('operate')}>Quay lại: Thao tác ngăn</Button>}
        </div>
      </section>}
      <p className="text-[13px] text-muted-foreground">
        Mỗi bước được lưu trên máy chủ: tải lại trang hoặc mở lại phiếu trên máy khác sẽ tiếp tục đúng bước. <Link to={back.to} className={LINK}>Xem chi tiết phiếu</Link>
      </p>
    </div>
  </>
}

function StepBar({ step, progress }: { step: WorkStep; progress: { index: number; total: number; label: string } }) {
  const percent = step === 'done' ? 100 : Math.round(((progress.index - 1) / progress.total) * 100)
  return <div className="grid gap-2">
    <div role="progressbar" aria-label="Tiến độ thực hiện phiếu" aria-valuemin={0} aria-valuemax={progress.total} aria-valuenow={step === 'done' ? progress.total : progress.index - 1}
      aria-valuetext={step === 'done' ? `Đã xong cả ${progress.total} bước` : `Bước ${progress.index}/${progress.total}: ${progress.label}`}
      className="h-2 overflow-hidden rounded-full bg-muted">
      <div className="h-full rounded-full bg-primary transition-[width]" style={{ width: `${percent}%` }} />
    </div>
    <ol className="grid grid-cols-4 gap-1 text-center text-[12px]">
      {WORK_STEP_KEYS.map((key, index) => {
        const state = workStepState(key, step)
        return <li key={key} aria-current={state === 'current' ? 'step' : undefined} className={cn('grid justify-items-center gap-1', state === 'todo' ? 'text-muted-foreground' : 'text-foreground', state === 'current' && 'font-semibold')}>
          <span className={cn('grid size-6 place-items-center rounded-full border text-[12px]', state === 'done' && 'border-primary bg-primary text-primary-foreground', state === 'current' && 'border-primary')}>
            {state === 'done' ? <Check className="size-3.5" aria-hidden="true" /> : index + 1}
          </span>
          {WORK_STEP_LABELS[key]}
        </li>
      })}
    </ol>
  </div>
}

/** Step 1: at the machine, a photo, then check in (a MAINTENANCE work order stops the machine; an INCIDENT one when asked). */
function StartStep({ ticket, viewer, executes, started }: { ticket: WorkOrder; viewer: TicketViewer; executes: boolean; started: () => void }) {
  const incident = ticket.type === 'INCIDENT'
  const [photos, setPhotos] = useState<File[]>([])
  const [stop, setStop] = useState(false)
  const [pending, setPending] = useState(false)
  const [failure, setFailure] = useState('')
  async function start() {
    if (pending || !photos[0]) return
    setPending(true); setFailure('')
    try {
      const checkedIn = await workOrdersApi.checkIn(ticket.id!, { photo: photos[0], version: ticket.version ?? 0, stopMachine: incident && stop })
      toast.success('Đã check-in', { description: checkedInText(ticket.machineCode, checkedIn?.machineStatus, !incident || stop) })
      started()
    } catch (error) {
      setFailure(errorMessage(ticketActionError(error, 'checkIn', 'detail')))
      if (error instanceof ApiError && (error.status === 409 || error.status === 404)) started()
    } finally { setPending(false) }
  }
  return <div className="grid gap-3 text-[14px]">
    <p className="text-muted-foreground">Tới máy <strong className="font-medium text-foreground">{ticket.machineCode}</strong>, chụp ảnh máy rồi check-in. Sau đó làm lần lượt: thao tác 6 nút của từng ngăn, nhập kết quả từng việc, đối chiếu và check-out.</p>
    {ticket.description?.trim() && <p className={cn(NOTE_BOX, 'whitespace-pre-wrap break-words')}>Mô tả: {ticket.description}</p>}
    {ticket.status === 'OPEN' && <p className={NOTE_BOX}>Phiếu chưa có người phụ trách. Quản trị viên phân công ở trang chi tiết phiếu.</p>}
    {ticket.status === 'ASSIGNED' && <p className={NOTE_BOX}>Phiếu chờ {assigneeText(ticket, viewer)} nhận việc. Bấm “Nhận việc” ở <Link to={ticketPath(ticket.id)} className={LINK}>trang chi tiết phiếu</Link> trước khi tới máy.</p>}
    {ticket.status === 'ACCEPTED' && (executes
      ? <>
        <PhotoPicker files={photos} onChange={setPhotos} max={1} label="Ảnh tại máy" />
        {incident
          ? <label className="flex items-start gap-2">
            <input type="checkbox" className={CHECK} checked={stop} onChange={event => setStop(event.target.checked)} />
            <span>Chuyển máy sang Bảo trì (kiosk ngừng bán) trong lúc xử lý. Cần bật nếu phải mở cổng ngăn.</span>
          </label>
          : <p className="text-[13px] text-muted-foreground">Máy chuyển sang Bảo trì, kiosk ngừng bán cho tới khi bạn check-out.</p>}
        {failure && <p role="alert" className={ERROR_BOX}>{failure}</p>}
        <Button type="button" className={BIG} disabled={pending || !photos.length} onClick={() => void start()}>{pending ? 'Đang check-in…' : 'Check-in'}</Button>
      </>
      : <p className="text-[13px] text-muted-foreground">Chờ {assigneeText(ticket, viewer)} check-in tại máy.</p>)}
  </div>
}

/** Step 2: every column with an OPEN task (and any with a gate open) with its six buttons, pressed freely. */
function OperateStep({ tasks, gates, working, openColumns, next }: {
  tasks?: { data?: WorkOrderTask[]; error?: unknown; reload: () => void }; gates: ReturnType<typeof useTicketGates>; working: boolean; openColumns: readonly string[]; next: () => void
}) {
  if (tasks?.error && !tasks.data) return <ErrorState error={tasks.error} retry={tasks.reload} />
  if (tasks && !tasks.data) return <Loading label="Đang tải việc theo cột…" rows={2} />
  const list = tasks?.data ?? []
  const open = list.filter(task => task.status === 'OPEN')
  const columns = [...new Set([...open.map(task => task.slotId ?? ''), ...gates.openSlots.map(slot => slot.id ?? ''), ...gates.emptyHeads.map(slot => slot.id ?? '')])].filter(Boolean)
  const waiting = !!gates.running
  return <div className="grid gap-4 text-[14px]">
    {working && <TicketGatesState gates={gates} />}
    {!columns.length && <p className={NOTE_BOX}>{list.length
      ? 'Mọi việc theo cột đã xong hoặc bỏ qua, không còn cổng nào mở. Sang bước tiếp theo.'
      : 'Phiếu không có việc theo cột: không cần mở cổng. Làm việc tại máy theo mô tả phiếu, rồi sang bước tiếp theo để đánh dấu danh sách kiểm tra.'}</p>}
    {columns.map(slotId => {
      const slot = gates.slotOf(slotId)
      const slotTasks = open.filter(task => task.slotId === slotId)
      return <section key={slotId} aria-labelledby={`work-${slotId}`} className={CARD}>
        <h3 id={`work-${slotId}`} className={HEADING}>Ngăn {slot?.slotCode ?? slotTasks[0]?.slotCode}</h3>
        {slotTasks.map(task => <div key={task.id} className="grid gap-1 text-[13px]">
          <p className="font-medium">{taskTypeLabel(task.type)}</p>
          <p className="text-muted-foreground">{TASK_TYPE_HELP[task.type as keyof typeof TASK_TYPE_HELP] ?? ''}</p>
          {task.instructions && <p className="whitespace-pre-wrap break-words">Hướng dẫn: {task.instructions}</p>}
        </div>)}
        {!slotTasks.length && <p className="text-[13px] text-muted-foreground">{slot && anyOpen(gatesOf(slot)) ? 'Ngăn không còn việc mở: đóng cổng ở đây.' : 'Ngăn chưa có hộp ở vị trí bán: bấm “Đóng tất cả” để check-out được.'}</p>}
        {working && gates.control(slotId, ALL_PAIRS)}
      </section>
    })}
    {working && <div className="grid gap-1">
      <Button type="button" className={BIG} aria-disabled={openColumns.length > 0 || waiting || undefined} onClick={() => { if (!openColumns.length && !waiting) next() }}>Sang bước tiếp theo</Button>
      {openColumns.length > 0 && <p className="text-[13px] text-muted-foreground">Đóng hết cổng của ngăn {openColumns.join(', ')} trước khi sang bước tiếp theo.</p>}
      {!openColumns.length && waiting && <p className="text-[13px] text-muted-foreground">Chờ máy làm xong lệnh đang chạy.</p>}
    </div>}
  </div>
}

/** Step 4: tasks against results, what still blocks, then the result note, photos and check-out. */
function CheckoutStep({ ticket, tasks, openColumns, emptyHeads, readOnly, back, completed }: {
  ticket: WorkOrder; tasks?: readonly WorkOrderTask[]; openColumns: readonly string[]; emptyHeads: readonly string[]; readOnly: boolean; back: () => void; completed: () => void
}) {
  const [note, setNote] = useState('')
  const [photos, setPhotos] = useState<File[]>([])
  const [errors, setErrors] = useState<{ note?: string; photos?: string }>({})
  const [failure, setFailure] = useState('')
  const [pending, setPending] = useState(false)
  const openAlerts = (ticket.linkedAlerts ?? []).filter(alert => alert.status !== 'RESOLVED')
  const [resolve, setResolve] = useState(true)
  const blockers = checkoutBlockers(openColumns, tasks, emptyHeads)
  async function checkOut() {
    if (pending || blockers.length) return
    const problems = checkOutErrors(note, photos.length)
    setErrors(problems)
    if (problems.note || problems.photos) return
    setPending(true); setFailure('')
    try {
      const checkedOut = await workOrdersApi.checkOut(ticket.id!, { photos, version: ticket.version ?? 0, note: note.trim(), resolveLinkedAlerts: resolve })
      toast.success('Đã check-out, phiếu hoàn tất', { description: checkedOutText(ticket.machineCode, checkedOut?.machineStatus) || undefined })
      completed()
    } catch (error) {
      setFailure(errorMessage(ticketActionError(error, 'checkOut', 'detail')))
      if (error instanceof ApiError && (error.status === 409 || error.status === 404)) completed()
    } finally { setPending(false) }
  }
  return <div className="grid gap-4 text-[14px]">
    <TaskOutcomes tasks={tasks} />
    {blockers.length > 0 && <ul role="status" className={cn(ERROR_BOX, 'grid gap-1')}>{blockers.map(text => <li key={text}>{text}</li>)}</ul>}
    {!readOnly && <>
      <FormField label="Kết quả" required error={errors.note || undefined} hint="Ghi ngắn gọn đã làm gì tại máy.">
        <Textarea value={note} maxLength={TICKET_LIMITS.note} rows={3} className="text-base sm:text-sm" onChange={event => { setNote(event.target.value); setErrors(previous => ({ ...previous, note: undefined })) }} />
      </FormField>
      <PhotoPicker files={photos} onChange={next => { setPhotos(next); setErrors(previous => ({ ...previous, photos: undefined })) }} max={CHECK_OUT_MAX_PHOTOS} label="Ảnh kết quả" error={errors.photos} />
      {openAlerts.length > 0 && <label className="flex items-start gap-2">
        <input type="checkbox" className={CHECK} checked={resolve} onChange={event => setResolve(event.target.checked)} />
        <span>Đóng {openAlerts.length} cảnh báo gắn với phiếu ({openAlerts.map(alertHeadline).join('; ')}). Cảnh báo mà điều kiện vẫn còn sẽ tự mở lại ở lần kiểm tra sau.</span>
      </label>}
      {failure && <p role="alert" className={ERROR_BOX}>{failure}</p>}
      <div className="grid gap-2 sm:flex sm:flex-wrap">
        <Button type="button" className={BIG} aria-disabled={blockers.length > 0 || undefined} disabled={pending || !photos.length} onClick={() => void checkOut()}>{pending ? 'Đang gửi…' : 'Check-out'}</Button>
        <Button type="button" variant="outline" className={BIG} disabled={pending} onClick={back}>Quay lại: Nhập kết quả</Button>
      </div>
    </>}
  </div>
}

function TaskOutcomes({ tasks }: { tasks?: readonly WorkOrderTask[] }) {
  if (!tasks?.length) return <p className="text-[13px] text-muted-foreground">Phiếu không có việc theo cột.</p>
  return <table className="w-full text-left text-[13px]">
    <caption className="sr-only">Việc theo cột và kết quả</caption>
    <thead><tr className="border-b text-muted-foreground"><th scope="col" className="py-1.5 pr-2 font-medium">Ngăn</th><th scope="col" className="py-1.5 pr-2 font-medium">Việc</th><th scope="col" className="py-1.5 font-medium">Kết quả</th></tr></thead>
    <tbody>{tasks.map(task => <tr key={task.id} className={cn('border-b last:border-0', task.status === 'OPEN' && 'text-destructive')}>
      <td className="py-1.5 pr-2 font-mono">{task.slotCode}</td>
      <td className="py-1.5 pr-2">{taskTypeLabel(task.type)}</td>
      <td className="py-1.5">{taskOutcomeText(task)}</td>
    </tr>)}</tbody>
  </table>
}

function DoneStep({ ticket, tasks }: { ticket: WorkOrder; tasks?: readonly WorkOrderTask[] }) {
  return <div className="grid gap-3 text-[14px]">
    {ticket.status === 'DONE'
      ? <p>Check-out lúc {formatDateTime(ticket.checkedOutAt ?? ticket.completedAt)}{ticket.completedBy?.fullName ? ` bởi ${ticket.completedBy.fullName}` : ''}. Kết quả: {ticket.resultNote || '—'}</p>
      : <p>Lý do hủy: {ticket.cancelReason || '—'}</p>}
    <TaskOutcomes tasks={tasks} />
  </div>
}

export default TicketWorkPage
