// O4 Thực hiện phiếu nạp hàng (FE 7.2), made for a phone at the machine (390 px): one step per block with a progress bar.
// Đợt 4 (luồng staff): (1) check in with a photo of the machine (the machine goes MAINTENANCE), (2) the six buttons of every
// planned column, pressed freely, nothing asked at a close, (3) "Sang bước tiếp theo" once every gate is closed: the bowls
// loaded per line, from the batch the Admin set on the line, (4) compare plan and result, a reason for every line loaded ≠
// planned, and check out with photos (V33; the machine is back on sale). Route /admin/tickets/:id/restock.
// API (api-contract/api.yaml, backend #64/#66/#68): GET /work-orders/{id}/restock (lines, loads, linked commands, bowls
// removed by reason), POST .../restock-lines/{lineId}/loads (RESTOCK_EXECUTE, IN_PROGRESS, the assignee or an Admin),
// POST /machines/{machineId}/slots/{slotId}/maintenance-commands with workOrderId and an Idempotency-Key, POST /check-out
// with photos and lineVariances. RESTOCK_PLAN (Admin) also plans the lines here (add, change, take out while nothing was loaded).
// The step always follows server data (work order, lines, the machine's slots and running command: restock.ts), so a
// reload lands on the right step. Nothing is deleted: bowls taken out stay in the history as REMOVED.
// Backend #89/#93: commands go under this work order by its assignee; a work order with tasks allows only the
// operations of its OPEN tasks, with the task's reason (a legacy one keeps the reason picker).
// Old bowls (expired, damaged) are taken out under their own work order (Việc theo cột of the ticket page).
// V33 (ĐX-3): accepting happens on the detail page; check-in needs a photo of the machine and check-out at least one photo
// of the result. No review step; the checklist (if any) sits under the steps while IN_PROGRESS.
import { useEffect, useId, useRef, useState } from 'react'
import type { Ref } from 'react'
import { Check, Lock as LockIcon } from 'lucide-react'
import { toast } from 'sonner'
import { ApiError } from '../../api/client.ts'
import { machinesApi, maintenanceCommandsApi, restockApi, slotsApi, workOrderTasksApi, workOrdersApi } from '../../api/resources.ts'
import type { GateOperation, InventorySummary, LinkedMaintenanceCommand, Machine, MaintenanceCommand, RestockLine, RestockView, Slot, WorkOrder } from '../../api/resources.ts'
import { Button } from '../../components/ui/button.tsx'
import { FormField } from '../../components/ui/form-field.tsx'
import { Input, NativeSelect, Textarea } from '../../components/ui/input.tsx'
import { cn } from '../../lib/cn.ts'
import { formatDateTime } from '../../lib/format.ts'
import { alertHeadline, alertPath, machinePath } from '../alerts.ts'
import { CONNECTION_POLL_MS } from '../connection.ts'
import { CHECK_FIELDS, INVALID_REQUEST, ValidationError } from '../form-error.ts'
import { ConfirmDialog, ErrorState, Link, Loading, PageHead, useForm } from '../kit.tsx'
import {
  MAINTENANCE_IDLE_POLL_MS, MAINTENANCE_POLL_MS, commandLabel, commandStatusLabel, commandStatusText, createAttempts,
  isMaintenanceMissing, machineLock, needsRefresh, runningCommand,
} from '../maintenance-commands.ts'
import type { Attempts, Lock } from '../maintenance-commands.ts'
import { ALL_PAIRS, anyOpen, gateStateText, gatesOf, headEmptySlots, openGatesText } from '../slot-control.ts'
import type { Gate } from '../slot-control.ts'
import { SlotControl } from '../slot-control-parts.tsx'
import type { CommandScope } from '../work-order-tasks.ts'
import { commandScope, isLegacy } from '../work-order-tasks.ts'
import { TasksPanel } from '../work-order-tasks-parts.tsx'
import { ReconcileDialog } from '../maintenance-parts.tsx'
import { ChecklistPanel } from '../work-order-evidence-parts.tsx'
import { useAttachments, useEvidenceViewer } from '../work-order-evidence-hooks.ts'
import { PhotoPicker } from '../check-photos.tsx'
import { useBatchOptions, useProductOptions } from '../options.ts'
import {
  NEW_LINE, RESTOCK_STEPS, STEP_LABELS, bowls, describeCompleteError, describeLineLoadError, describePlanError, freeSpaceOf, loadOverFreeText, planLimitOf, planLimitText,
  removalRequiredText, removalTaskText, LOAD_REQUIRED, blankLoadAllowed,
  differenceText, leftToLoad, lineBatchText, lineInputBody, linkedAttention, reconcile, removedText, restockCompleteBody, typedLoad,
  restockStep, shownStep, stepProgress, stepState, updateLineBody, validateLine, varianceField, EMPTY_COLUMN_HINT, EMPTY_COLUMN_LABEL,
} from '../restock.ts'
import type { LineValues, RestockStep, RestockStepKey } from '../restock.ts'
import { checkedOutText } from '../ticket-work.ts'
import { CHECK_OUT_MAX_PHOTOS, TICKET_LIMITS, assigneeText, isClosed, mayExecute, ticketActionError, ticketPath } from '../tickets.ts'
import type { TicketViewer } from '../tickets.ts'
import { errorMessage, useApi } from '../useApi.ts'
import type { ApiState } from '../useApi.ts'
import { useConnection } from '../useConnection.ts'
import { useSession } from '../useSession.ts'
import { TicketUnavailable, loadTicket } from '../work-order-load.ts'

const PANEL = 'min-w-0 rounded-xl border bg-card p-4 shadow-xs sm:p-5'
const ERROR_BOX = 'rounded-lg border border-destructive/30 bg-destructive/8 px-3.5 py-2.5 text-[13px] text-destructive'
const NOTE_BOX = 'rounded-lg border bg-muted/40 px-3.5 py-2.5 text-[13px]'
const CARD = 'grid gap-3 rounded-lg border px-3.5 py-3'
/** Touch targets of at least 44 px; full width on a phone. */
const BIG = 'h-11 w-full sm:w-auto'
const LINK = 'font-medium text-primary underline underline-offset-4 focus-visible:rounded-sm focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring'
const HEADING = 'font-medium focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring'
const MACHINE_POLL_MS = 10_000
/** Read in event handlers only (render stays pure). */
/** Focus fell back to the page (the focused control was removed from the screen). */
const lostFocus = () => !document.activeElement || document.activeElement === document.body

/** Free places and old bowls of every line's slot. */
async function loadSummaries(machineId: string, slotIds: readonly string[], signal: AbortSignal): Promise<Record<string, InventorySummary>> {
  const entries = await Promise.all(slotIds.map(async slotId => [slotId, await slotsApi.summary(machineId, slotId, signal)] as const))
  return Object.fromEntries(entries)
}
const unique = <T,>(values: T[]) => [...new Set(values)]

const BACK_LIST = { to: '/admin/tickets', label: 'Danh sách phiếu công việc' }

function TicketRestockPage({ ticketId }: { ticketId: string }) {
  const state = useApi(signal => loadTicket(ticketId, signal), `restock|${ticketId}`)
  const ticket = state.data
  if (state.error && !ticket) {
    if (state.error instanceof TicketUnavailable) return <>
      <PageHead title={state.error.kind === 'missing' ? 'Chưa có dữ liệu phiếu công việc' : 'Không tìm thấy phiếu'} back={BACK_LIST} />
      <div role="alert" className="px-4 py-10 text-center text-muted-foreground">
        <p>{state.error.message}</p>
        <p className="mt-3!"><Button asChild variant="outline" className="h-11"><Link to={BACK_LIST.to}>Về danh sách phiếu</Link></Button></p>
      </div>
    </>
    return <><PageHead title="Thực hiện nạp hàng" back={BACK_LIST} /><ErrorState error={state.error} retry={state.reload} /></>
  }
  if (!ticket) return <><PageHead title="Thực hiện nạp hàng" back={BACK_LIST} /><Loading label="Đang tải phiếu nạp hàng…" rows={5} /></>
  const back = { to: ticketPath(ticket.id), label: 'Chi tiết phiếu' }
  if (ticket.type !== 'RESTOCK') return <>
    <PageHead title={ticket.title ?? 'Phiếu công việc'} back={back} subtitle={`Máy ${ticket.machineCode}`} />
    <div role="status" className={cn(PANEL, 'grid gap-3 text-[14px]')}>
      <p>Đây không phải phiếu nạp hàng nên không làm theo từng bước ở đây.</p>
      <p><Button asChild variant="outline" className={BIG}><Link to={back.to}>Về chi tiết phiếu</Link></Button></p>
    </div>
  </>
  return <RestockRun ticket={ticket} reloadTicket={state.reload} back={back} />
}

function RestockRun({ ticket, reloadTicket, back }: { ticket: WorkOrder; reloadTicket: () => void; back: { to: string; label: string } }) {
  const viewer = useEvidenceViewer()
  const { can } = useSession()
  const ticketId = ticket.id!, machineId = ticket.machineId!
  const attachments = useAttachments(ticket)
  // Bumped after every change at the machine: everything below reads again.
  const [tick, setTick] = useState(0)
  const refresh = () => setTick(value => value + 1)
  const view = useApi(signal => restockApi.view(ticketId, signal), `restock-view|${ticketId}|${ticket.version}|${ticket.updatedAt}|${tick}`)
  const lines = view.data?.lines ?? []
  const lineKey = lines.map(line => `${line.id}:${line.loadedQuantity}:${line.plannedQuantity}:${line.productId}`).join(',')

  // The machine's newest maintenance command: every 2 s while one runs, else every 30 s.
  const [fast, setFast] = useState(false)
  const commands = useApi(signal => maintenanceCommandsApi.list({ machineId, page: 0, size: 1 }, signal), `restock-commands|${machineId}`,
    { pollMs: fast ? MAINTENANCE_POLL_MS : MAINTENANCE_IDLE_POLL_MS, stopOn: isMaintenanceMissing })
  const [sent, setSent] = useState<MaintenanceCommand | null>(null)
  const listed = !!sent && !!commands.data?.content.some(command => command.id === sent.id || (command.createdAt ?? '') > (sent.createdAt ?? ''))
  const running = runningCommand(commands.data?.content) ?? (sent && !listed ? sent : undefined)
  if (commands.data && fast !== !!running) setFast(!!running)
  const missing = isMaintenanceMissing(commands.error) && !commands.data

  const machine = useApi(signal => machinesApi.get(machineId, signal), `restock-machine|${machineId}|${tick}`, { pollMs: Math.min(MACHINE_POLL_MS, CONNECTION_POLL_MS) })
  const shown = useConnection(machine.data?.lastSeenAt, machine, machine.data?.connectivity)
  const slots = useApi(signal => slotsApi.list(machineId, { page: 0, size: 20 }, signal), `restock-slots|${machineId}|${tick}`)
  const slotIds = unique(lines.map(line => line.slotId ?? '')).filter(Boolean)
  const summaries = useApi(signal => loadSummaries(machineId, slotIds, signal), `restock-summaries|${slotIds.join(',')}|${lineKey}|${tick}`)

  // A command that just ended may have changed the gates or the bowls: read everything again, and put focus back on the
  // step heading when the block that had it ("Đang chờ máy…") went away. The control that has focus may also go away a
  // moment later, when the figures read again remove it (a column emptied loses its command buttons): until those
  // figures are back, focus that falls to the page goes to the step heading too.
  const lastRunning = useRef<string | undefined>(undefined)
  const headingRef = useRef<HTMLHeadingElement>(null)
  const recoverSince = useRef<number | null>(null)
  useEffect(() => {
    if (recoverSince.current === null) return
    if (lostFocus()) { recoverSince.current = null; headingRef.current?.focus() }
    else if ((summaries.updatedAt ?? 0) > recoverSince.current && !summaries.loading) recoverSince.current = null
  })
  useEffect(() => {
    if (lastRunning.current && !running) {
      setTick(value => value + 1)
      recoverSince.current = Date.now()
      if (lostFocus()) headingRef.current?.focus()
    }
    lastRunning.current = running?.id
  }, [running])

  // #93: the tasks of the work order (none for a legacy one), read again with everything else.
  const withTasks = !isLegacy(ticket)
  const tasks = useApi(signal => (withTasks ? workOrderTasksApi.list(ticketId, signal) : Promise.resolve(undefined)), `restock-tasks|${ticketId}|${withTasks}|${tick}|${ticket.version}`)
  const gates = (slots.data?.content ?? []).filter(slot => anyOpen(gatesOf(slot)))
  const columnsOpen = gates.map(slot => slot.slotCode ?? '?')
  const derived = restockStep({ status: ticket.status, lines, gatesOpen: gates.length, running })
  const [chosen, setChosen] = useState<RestockStepKey | null>(null)
  const step = shownStep(derived, chosen, gates.length)
  const executes = mayExecute(ticket, viewer) && !!ticket.assignee?.id
  const canLoad = executes && can('RESTOCK_EXECUTE')
  const canPlan = can('RESTOCK_PLAN') && !isClosed(ticket)
  const lock = machineLock({
    canMaintain: can('MAINTENANCE_COMMAND_EXECUTE'), canChangeStatus: can('MACHINE_WRITE'), machineStatus: machine.data?.status ?? 'ACTIVE',
    connection: shown.shown, neverConnected: shown.never, running, missing,
  })
  const lockRef = useRef<HTMLDivElement>(null)
  const waitRef = useRef<HTMLParagraphElement>(null)
  const [attempts] = useState(createAttempts)
  const [busy, setBusy] = useState<string | null>(null)
  const [failureOf, setFailureOf] = useState<{ step: RestockStep; text: string } | null>(null)
  const [reconciling, setReconciling] = useState<LinkedMaintenanceCommand | null>(null)

  // Focus the step heading when the step changes (not on first render), so keyboard and screen reader users follow.
  const previous = useRef<RestockStep | null>(null)
  useEffect(() => {
    if (previous.current && previous.current !== step) headingRef.current?.focus()
    previous.current = step
  }, [step])
  const focusWait = useRef(false)
  useEffect(() => { if (focusWait.current && waitRef.current) { focusWait.current = false; waitRef.current.focus() } })
  // A failure belongs to the step it happened on: moving to another step hides it.
  const failure = failureOf?.step === step ? failureOf.text : ''
  const setFailure = (text: string) => setFailureOf(text ? { step, text } : null)

  async function start(photo: File) {
    if (busy) return
    setBusy('start'); setFailure('')
    try {
      await workOrdersApi.checkIn(ticketId, { photo, version: ticket.version ?? 0 })
      toast.success('Đã check-in', { description: `Máy ${ticket.machineCode} chuyển sang Bảo trì.` })
      reloadTicket(); refresh()
    } catch (error) {
      setFailure(errorMessage(ticketActionError(error, 'checkIn', 'detail')))
      if (error instanceof ApiError && (error.status === 409 || error.status === 404)) reloadTicket()
    } finally { setBusy(null) }
  }
  const go = (next: RestockStepKey) => setChosen(next)
  const progress = stepProgress(step)
  const attention = linkedAttention(view.data?.maintenanceCommands)
  const commandBlock = { lock, lockRef, reloadMachine: machine.reload, running, waitRef, attention, reconcile: setReconciling, columnsOpen }
  const control: Control = {
    machineId, workOrderId: ticketId, attempts, lock: lock ?? (running ? RUNNING_LOCK : null), onLocked: () => lockRef.current?.focus(),
    scopeOf: slotId => operation => commandScope(ticket, withTasks ? tasks.data : undefined, slotId, operation, slotIds.includes(slotId ?? '')),
    sent: command => {
      setFailure(''); focusWait.current = true; setSent(command); commands.reload()
      toast.success(`Đã gửi lệnh “${commandLabel(command.operation)}”`, { description: `Ngăn ${command.slotCode ?? ''}. Chờ máy báo xong.` })
    },
    failed: error => {
      setFailure(errorMessage(error))
      if (needsRefresh(error)) { machine.reload(); commands.reload(); refresh(); reloadTicket() }
    },
  }

  const readOnly = !executes
  return <>
    <PageHead title={ticket.title ?? 'Phiếu nạp hàng'} back={back} subtitle={`Nạp hàng · ${ticket.code ?? ''} · máy ${ticket.machineCode}${ticket.machineName ? ` · ${ticket.machineName}` : ''}`} />
    <div className="mx-auto grid max-w-2xl gap-4">
      <StepBar step={step} progress={progress} />
      {readOnly && !isClosed(ticket) && <p role="status" className={NOTE_BOX}>
        {ticket.assignee?.id
          ? <>Phiếu này giao cho <strong className="font-medium">{assigneeText(ticket)}</strong>; chỉ người được giao (hoặc quản trị viên) thực hiện các bước. Bạn đang xem tiến độ.</>
          : 'Phiếu chưa có người phụ trách nên chưa thực hiện được. Quản trị viên phân công ở trang chi tiết phiếu.'}
      </p>}
      {canPlan && view.data && <PlanPanel ticket={ticket} machineId={machineId} lines={lines} slots={slots.data?.content} changed={() => { refresh(); reloadTicket() }} />}
      {view.error && !view.data ? <section className={PANEL} aria-labelledby="restock-view-error">
        <h2 id="restock-view-error" ref={headingRef} tabIndex={-1} className={cn('mb-1 text-base font-semibold', HEADING)}>Chưa đọc được kế hoạch nạp</h2>
        <ErrorState error={view.error} retry={view.reload} />
      </section>
        : !view.data || (!slots.data && !slots.error) ? <Loading label="Đang đọc kế hoạch nạp và các ngăn của máy…" rows={3} />
        : <section className={PANEL} aria-labelledby="restock-step-title">
          <h2 id="restock-step-title" ref={headingRef} tabIndex={-1} className={cn('mb-1 text-base font-semibold', HEADING)}>
            {step === 'done' ? (ticket.status === 'CANCELLED' ? 'Phiếu đã hủy' : 'Phiếu đã hoàn tất') : `Bước ${progress.index}/${progress.total}: ${progress.label}`}
          </h2>
          {failure && <p role="alert" className={cn(ERROR_BOX, 'my-3')}>{failure}</p>}
          {step === 'start' && <StartStep ticket={ticket} viewer={viewer} lines={lines} executes={executes} busy={busy} start={start} />}
          {step === 'operate' && <OperateStep lines={lines} slots={slots.data?.content} summaries={summaries} readOnly={readOnly}
            block={commandBlock} control={control} next={() => go('count')} />}
          {step === 'count' && <CountStep ticketId={ticketId} lines={lines} readOnly={!canLoad} back={() => go('operate')}
            saved={() => { go('reconcile'); refresh(); reloadTicket() }} reload={() => { refresh(); reloadTicket() }} />}
          {step === 'reconcile' && <ReconcileStep ticket={ticket} lines={lines} readOnly={readOnly} back={() => go('operate')}
            completed={() => { reloadTicket(); refresh() }} stale={() => { setChosen(null); reloadTicket(); refresh() }} />}
          {step === 'done' && <DoneStep ticket={ticket} lines={lines} view={view.data} machine={machine.data} />}
        </section>}
      {ticket.status === 'IN_PROGRESS' && withTasks && <div className="empty:hidden [&>section]:mb-0">
        <TasksPanel ticket={ticket} viewer={viewer} gatesElsewhere changed={() => { refresh(); reloadTicket() }} />
      </div>}
      {ticket.status === 'IN_PROGRESS' && <div className="empty:hidden [&>section]:mb-0"><ChecklistPanel ticket={ticket} viewer={viewer} attachments={attachments} changed={() => { reloadTicket(); attachments.reload() }} /></div>}
      <p className="text-[13px] text-muted-foreground">
        Mỗi bước được lưu trên máy chủ: tải lại trang hoặc mở lại phiếu trên máy khác sẽ tiếp tục đúng bước. <Link to={back.to} className={LINK}>Xem chi tiết phiếu</Link>
      </p>
    </div>
    {reconciling && <ReconcileDialog command={reconciling} close={() => setReconciling(null)} done={() => { commands.reload(); refresh() }} />}
  </>
}

/** The numbered steps with the current one marked (aria-current) and named in words, plus a bar. */
function StepBar({ step, progress }: { step: RestockStep; progress: { index: number; total: number; label: string } }) {
  const percent = step === 'done' ? 100 : Math.round(((progress.index - 1) / progress.total) * 100)
  return <div role="group" aria-label="Tiến độ nạp hàng" className="grid gap-2">
    <div role="progressbar" aria-label="Tiến độ nạp hàng" aria-valuemin={0} aria-valuemax={progress.total} aria-valuenow={step === 'done' ? progress.total : progress.index - 1}
      aria-valuetext={step === 'done' ? `Đã xong cả ${progress.total} bước` : `Bước ${progress.index}/${progress.total}: ${progress.label}`}
      className="h-2 overflow-hidden rounded-full bg-muted">
      <div className="h-full rounded-full bg-primary motion-safe:transition-[width]" style={{ width: `${percent}%` }} />
    </div>
    <ol className="grid grid-cols-4 gap-1 text-center text-[11px] leading-tight sm:text-xs">
      {RESTOCK_STEPS.map((key, index) => {
        const state = stepState(key, step)
        return <li key={key} aria-current={state === 'current' ? 'step' : undefined} className={cn('grid justify-items-center gap-1', state === 'todo' ? 'text-muted-foreground' : 'text-foreground', state === 'current' && 'font-semibold')}>
          <span aria-hidden="true" className={cn('grid size-7 place-items-center rounded-full border text-xs',
            state === 'done' && 'border-primary bg-primary text-primary-foreground', state === 'current' && 'border-primary text-primary ring-2 ring-primary/30')}>
            {state === 'done' ? <Check className="size-3.5" /> : index + 1}
          </span>
          <span>{STEP_LABELS[key]}<span className="sr-only">{state === 'done' ? ' (đã xong)' : state === 'current' ? ' (bước hiện tại)' : ''}</span></span>
        </li>
      })}
    </ol>
  </div>
}

interface CommandBlock {
  lock: Lock | null; lockRef: Ref<HTMLDivElement>; reloadMachine: () => void; running?: Pick<MaintenanceCommand, 'operation' | 'status' | 'slotCode'>
  waitRef: Ref<HTMLParagraphElement>; attention?: LinkedMaintenanceCommand; reconcile: (command: LinkedMaintenanceCommand) => void
  /** #91: codes of the machine's columns open for emptying. */
  columnsOpen: readonly string[]
}
/** What every column's six buttons share on this page (ĐX-5). */
interface Control {
  machineId: string; workOrderId: string; attempts: Attempts; lock: Lock | null; onLocked: () => void
  scopeOf: (slotId: string | undefined) => (operation: GateOperation) => CommandScope
  sent: (command: MaintenanceCommand) => void; failed: (error: unknown) => void
}
const RUNNING_LOCK: Lock = { code: 'running', reason: 'Máy đang chạy một lệnh.', next: 'Chờ lệnh xong; trang tự cập nhật.' }
function ColumnControl({ control, slot, summary, readOnly, pairs }: {
  control: Control; slot?: Slot; summary?: InventorySummary; readOnly: boolean; pairs: readonly Gate[]
}) {
  if (!slot || readOnly) return null
  return <SlotControl machineId={control.machineId} slot={slot} summary={summary} workOrderId={control.workOrderId} scopeOf={control.scopeOf(slot.id)}
    lock={control.lock} onLocked={control.onLocked} attempts={control.attempts} pairs={pairs} freeClose sent={control.sent} failed={control.failed} />
}

/** What blocks the commands now (lock with the next step), the command the machine is running, and a linked one in trouble. */
function CommandState({ block, readOnly }: { block: CommandBlock; readOnly: boolean }) {
  const { lock, lockRef, reloadMachine, running, waitRef, attention, reconcile } = block
  return <>
    {running && <p ref={waitRef} tabIndex={-1} role="status" className={cn(NOTE_BOX, 'focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring')}>
      <strong className="font-medium">Đang chờ máy: “{commandLabel(running.operation)}”{running.slotCode ? ` ngăn ${running.slotCode}` : ''}</strong> ({commandStatusLabel(running.status).toLowerCase()}). {commandStatusText(running.status)} Trang tự cập nhật mỗi 2 giây.
    </p>}
    {!running && attention && <div role="alert" className={cn(ERROR_BOX, 'grid gap-2')}>
      <p>Lệnh “{commandLabel(attention.operation)}”{attention.slotCode ? ` ngăn ${attention.slotCode}` : ''} gửi lúc {formatDateTime(attention.createdAt)}: {commandStatusLabel(attention.status).toLowerCase()}.{' '}
        {attention.status === 'NEEDS_RECONCILIATION' ? 'Máy đã nhận lệnh nhưng không báo kết quả: kiểm tra tại máy rồi đối soát trước khi tiếp tục.' : 'Không có gì thay đổi; kiểm tra tại máy rồi gửi lại.'}</p>
      {attention.status === 'NEEDS_RECONCILIATION' && !readOnly && <p><Button type="button" variant="outline" className="h-11" onClick={() => reconcile(attention)}>Đối soát lệnh này</Button></p>}
    </div>}
    {!running && !readOnly && lock && <div ref={lockRef} tabIndex={-1} data-lock={lock.code}
      className="flex gap-3 rounded-xl border border-status-warning-foreground/30 bg-status-warning px-4 py-3.5 text-[13px] text-status-warning-foreground focus-visible:ring-3 focus-visible:ring-ring/40 focus-visible:outline-none">
      <LockIcon aria-hidden="true" className="mt-0.5 size-4 shrink-0" />
      <div className="grid min-w-0 gap-1">
        <p className="font-semibold">Chưa gửi lệnh được</p>
        <p>{lock.reason}</p>
        <p><strong className="font-semibold">Việc cần làm:</strong> {lock.next}</p>
        {(lock.code === 'status' || lock.code === 'offline') && <p className="mt-1!"><Button type="button" variant="outline" className="h-11" onClick={reloadMachine}>Kiểm tra lại trạng thái máy</Button></p>}
      </div>
    </div>}
  </>
}
function StartStep({ ticket, viewer, lines, executes, busy, start }: { ticket: WorkOrder; viewer: TicketViewer; lines: readonly RestockLine[]; executes: boolean; busy: string | null; start: (photo: File) => void }) {
  const [photos, setPhotos] = useState<File[]>([])
  return <div className="grid gap-3 text-[14px]">
    <p className="text-muted-foreground">Tới máy <strong className="font-medium text-foreground">{ticket.machineCode}</strong>, chụp ảnh máy rồi check-in: máy chuyển sang Bảo trì để kiosk không bán trong lúc rút và nạp hộp.</p>
    {lines.length > 0 && <ul className="grid gap-1.5 text-[13px]" aria-label="Kế hoạch nạp">
      {lines.map(line => <li key={line.id} className="rounded-md bg-muted/40 px-3 py-2">Ngăn {line.slotCode} · {line.productName}: nạp {bowls(line.plannedQuantity ?? 0)}</li>)}
    </ul>}
    {!lines.length && <p className={NOTE_BOX}>Phiếu chưa có dòng nạp (ngăn, sản phẩm, số hộp) nên chưa check-in được. Quản trị viên lập kế hoạch ở khối “Kế hoạch nạp” phía trên.</p>}
    {ticket.status === 'OPEN' && <p className={NOTE_BOX}>Phiếu chưa có người phụ trách. Quản trị viên phân công ở trang chi tiết phiếu.</p>}
    {ticket.status === 'ASSIGNED' && <p className={NOTE_BOX}>Phiếu chờ {assigneeText(ticket, viewer)} nhận việc. Bấm “Nhận việc” ở <Link to={ticketPath(ticket.id)} className={LINK}>trang chi tiết phiếu</Link> trước khi tới máy.</p>}
    {ticket.status === 'ACCEPTED' && (executes
      ? <>
        <PhotoPicker files={photos} onChange={setPhotos} max={1} label="Ảnh tại máy" />
        <Button type="button" className={BIG} disabled={!!busy || !lines.length || !photos.length} onClick={() => photos[0] && start(photos[0])}>{busy === 'start' ? 'Đang check-in…' : 'Check-in'}</Button>
      </>
      : <p className="text-[13px] text-muted-foreground">Chờ {assigneeText(ticket, viewer)} check-in tại máy.</p>)}
  </div>
}

/** Step 2: every planned column (and any with a gate open) with its six buttons, pressed freely; then the counts. */
function OperateStep({ lines, slots, summaries, readOnly, block, control, next }: {
  lines: readonly RestockLine[]; slots?: readonly Slot[]; summaries: ApiState<Record<string, InventorySummary>>
  readOnly: boolean; block: CommandBlock; control: Control; next: () => void
}) {
  const columns = unique([...lines.map(line => line.slotId ?? ''), ...(slots ?? []).filter(slot => anyOpen(gatesOf(slot))).map(slot => slot.id ?? ''), ...headEmptySlots(slots).map(slot => slot.id ?? '')]).filter(Boolean)
  const open = block.columnsOpen
  const waiting = !!block.running
  return <div className="grid gap-4 text-[14px]">
    <CommandState block={block} readOnly={readOnly} />
    {open.length > 0 && <p role="status" className="rounded-lg border border-destructive/30 bg-destructive/8 px-3.5 py-2.5 text-[13px] font-medium text-destructive">{openGatesText(open)}</p>}
    {(summaries.error && !summaries.data) ? <ErrorState error={summaries.error} retry={summaries.reload} />
      : columns.map(slotId => {
        const slotLines = lines.filter(line => line.slotId === slotId)
        const slot = slots?.find(candidate => candidate.id === slotId)
        const summary = summaries.data?.[slotId]
        return <section key={slotId} aria-labelledby={`operate-${slotId}`} className={CARD}>
          <h3 id={`operate-${slotId}`} tabIndex={-1} className={HEADING}>Ngăn {slot?.slotCode ?? slotLines[0]?.slotCode}</h3>
          {slotLines.map(line => <LineFigures key={line.id} line={line} summary={summary} />)}
          {readOnly && slot && <p className="text-[13px] text-muted-foreground">{gateStateText(gatesOf(slot))}</p>}
          <ColumnControl control={control} slot={slot} summary={summary} readOnly={readOnly} pairs={ALL_PAIRS} />
        </section>
      })}
    {!readOnly && <div className="grid gap-1">
      <Button type="button" className={BIG} aria-disabled={open.length > 0 || waiting || undefined} onClick={() => { if (!open.length && !waiting) next() }}>Sang bước tiếp theo</Button>
      {open.length > 0 && <p className="text-[13px] text-muted-foreground">Đóng hết cổng của ngăn {open.join(', ')} trước khi sang bước tiếp theo.</p>}
      {!open.length && waiting && <p className="text-[13px] text-muted-foreground">Chờ máy làm xong lệnh đang chạy.</p>}
    </div>}
  </div>
}

/**
 * Step 3: the bowls put in each line, from the line's batch (set by the Admin); saved as one load per line. Every line
 * is tried; a line the server refuses keeps its count and its reason, and the step stays until every line is saved.
 */
function CountStep({ ticketId, lines, readOnly, back, saved, reload }: { ticketId: string; lines: readonly RestockLine[]; readOnly: boolean; back: () => void; saved: () => void; reload: () => void }) {
  const [values, setValues] = useState<Record<string, string>>({})
  const [errors, setErrors] = useState<Record<string, string>>({})
  const [failure, setFailure] = useState('')
  const [pending, setPending] = useState(false)
  // Lines saved here: blank again, before the reload brings their recorded count.
  const [recorded, setRecorded] = useState<readonly string[]>([])
  const mayStayBlank = (line: RestockLine) => blankLoadAllowed(line) || recorded.includes(line.id ?? '')
  async function save() {
    if (pending) return
    const problems: Record<string, string> = {}
    const counts = lines.map(line => {
      const count = typedLoad(values[line.id ?? ''] ?? '')
      const free = freeSpaceOf(line)
      if (count === null) problems[line.id ?? ''] = 'Nhập số nguyên từ 0 đến 1000.'
      else if (!(values[line.id ?? ''] ?? '').trim() && !mayStayBlank(line)) problems[line.id ?? ''] = LOAD_REQUIRED
      else if (count > 0 && removalTaskText(line)?.open) problems[line.id ?? ''] = removalRequiredText(line.slotCode ?? undefined)
      else if (count > 0 && !line.batchId) problems[line.id ?? ''] = 'Dòng này chưa có lô: nhờ quản trị viên chọn lô trước.'
      else if (free !== undefined && count > free) problems[line.id ?? ''] = loadOverFreeText(line.slotCode ?? undefined, free)
      return { line, count: count ?? 0 }
    })
    if (Object.keys(problems).length) { setErrors(problems); setFailure(''); return }
    setPending(true); setFailure(''); setErrors({})
    const refused: Record<string, string> = {}
    let savedLines = 0, savedBowls = 0, stale = false
    for (const { line, count } of counts) {
      if (!count) continue
      try {
        await restockApi.load(ticketId, line.id!, { batchId: line.batchId!, quantity: count, acknowledgeExpiryInversion: true })
        savedLines += 1; savedBowls += count
        setRecorded(previous => [...previous, line.id ?? ''])
        setValues(previous => ({ ...previous, [line.id ?? '']: '' }))
      } catch (error) {
        const shown = describeLineLoadError(error, count, { slotCode: line.slotCode ?? undefined, batchCode: line.batchCode ?? undefined })
        refused[line.id ?? ''] = shown.error instanceof ValidationError ? Object.values(shown.error.fieldErrors).join(' ') : errorMessage(shown.error)
        if (shown.stale) { stale = true; break }
      }
    }
    setPending(false)
    if (!Object.keys(refused).length) {
      toast.success('Đã ghi số hộp đã nạp', { description: `${savedBowls} hộp cho ${savedLines} dòng.` })
      saved()
      return
    }
    setErrors(refused)
    const left = lines.filter(line => refused[line.id ?? '']).map(line => line.slotCode).join(', ')
    setFailure(savedLines
      ? `Đã ghi ${savedLines} dòng (${savedBowls} hộp); ngăn ${left} chưa ghi được. Sửa số ở ngăn đó rồi bấm lưu lại (dòng đã ghi để trống).`
      : `Chưa ghi được số hộp nào: ngăn ${left} bị từ chối. Sửa theo hướng dẫn dưới từng ngăn rồi bấm lưu lại.`)
    reload()
    if (stale) saved()
  }
  return <div className="grid gap-4 text-[14px]">
    {lines.map(line => <FormField key={line.id} label={`Ngăn ${line.slotCode} · ${line.productName}`} required={!mayStayBlank(line)} error={errors[line.id ?? ''] || undefined}
      hint={countHint(line)}>
      <Input value={values[line.id ?? ''] ?? ''} inputMode="numeric" disabled={readOnly || !!removalTaskText(line)?.open} className="h-11 text-base sm:w-32 sm:text-sm"
        onChange={event => { const value = event.target.value; setValues(previous => ({ ...previous, [line.id ?? '']: value })); setErrors(previous => ({ ...previous, [line.id ?? '']: '' })) }} />
    </FormField>)}
    {failure && <p role="alert" className={ERROR_BOX}>{failure}</p>}
    {!readOnly && <div className="grid gap-2 sm:flex sm:flex-wrap">
      <Button type="button" className={BIG} disabled={pending} onClick={save}>{pending ? 'Đang ghi…' : 'Lưu và đối chiếu'}</Button>
      <Button type="button" variant="outline" className={BIG} disabled={pending} onClick={back}>Quay lại: Thao tác ngăn</Button>
    </div>}
  </div>
}

/** Hint of a count: batch, plan, what was recorded, the free space and the removal task still to finish (#130). */
function countHint(line: RestockLine): string {
  const removal = removalTaskText(line)
  if (removal?.open) return removal.text
  const free = freeSpaceOf(line)
  return `${lineBatchText(line)} · kế hoạch ${bowls(line.plannedQuantity ?? 0)}${(line.loadedQuantity ?? 0) > 0 ? `, đã ghi ${bowls(line.loadedQuantity ?? 0)} (nhập phần nạp thêm)` : ''}${free !== undefined ? ` · ngăn còn ${bowls(free)} chỗ trống` : ''}.`
}

function LineFigures({ line, summary }: { line: RestockLine; summary?: InventorySummary }) {
  const full = (line.loadedQuantity ?? 0) >= (line.plannedQuantity ?? 0)
  const removal = removalTaskText(line)
  const stock = line.slotStock
  return <div className="grid gap-2">
    <div className="flex flex-wrap items-baseline justify-between gap-x-3 gap-y-1">
      <span className="font-medium">{line.productName}</span>
      <span className={cn('text-[13px]', full ? 'font-medium text-foreground' : 'text-muted-foreground')}>
        {full ? <><Check aria-hidden="true" className="mr-1 inline size-4 text-primary" />Đã nạp đủ</> : `Cần nạp ${bowls(leftToLoad(line))}`}
      </span>
    </div>
    <p className={cn('text-[13px]', line.batchShort ? 'font-medium text-amber-700 dark:text-amber-300' : 'text-muted-foreground')}>{lineBatchText(line)}</p>
    {removal && <p className={cn('text-[13px]', removal.open ? 'rounded-md border border-amber-300 bg-amber-50 px-2.5 py-1.5 text-amber-900 dark:border-amber-700 dark:bg-amber-950/40 dark:text-amber-200' : 'text-muted-foreground')}>{removal.text}</p>}
    <dl className="grid grid-cols-3 gap-2 text-center text-[13px]">
      <div className="rounded-md bg-muted/40 px-2 py-1.5"><dt className="text-muted-foreground">Kế hoạch</dt><dd className="font-semibold">{bowls(line.plannedQuantity ?? 0)}</dd></div>
      <div className="rounded-md bg-muted/40 px-2 py-1.5"><dt className="text-muted-foreground">Đã nạp</dt><dd className="font-semibold">{bowls(line.loadedQuantity ?? 0)}</dd></div>
      <div className="rounded-md bg-muted/40 px-2 py-1.5"><dt className="text-muted-foreground">Chỗ trống</dt><dd className="font-semibold">{stock ? `${stock.freeSpace}/${stock.capacity}` : summary ? `${summary.remainingCapacity ?? '—'}/${summary.capacity ?? '—'}` : '…'}</dd></div>
    </dl>
  </div>
}

function ReconcileTable({ lines, reasons }: { lines: readonly RestockLine[]; reasons?: boolean }) {
  const result = reconcile(lines)
  return <table className="w-full table-fixed border-collapse text-[13px]">
    <caption className="sr-only">Đối chiếu kế hoạch và thực tế theo ngăn</caption>
    <thead><tr className="border-b text-left text-muted-foreground">
      <th scope="col" className="py-2 pr-2 font-medium">Ngăn</th>
      <th scope="col" className="py-2 pr-2 text-right font-medium">Kế hoạch</th>
      <th scope="col" className="py-2 pr-2 text-right font-medium">Đã nạp</th>
      <th scope="col" className="py-2 text-right font-medium">Chênh lệch</th>
    </tr></thead>
    <tbody>
      {result.rows.map(row => <tr key={row.lineId} className="border-b align-top">
        <th scope="row" className="py-2 pr-2 text-left font-medium">{row.slotCode}<span className="block text-xs font-normal text-muted-foreground">{row.productName}</span>
          {reasons && row.savedReason && <span className="block text-xs font-normal break-words whitespace-pre-wrap">Lý do: {row.savedReason}</span>}</th>
        <td className="py-2 pr-2 text-right tabular-nums">{row.planned}</td>
        <td className="py-2 pr-2 text-right tabular-nums">{row.loaded}</td>
        <td className={cn('py-2 text-right', row.difference !== 0 && 'font-semibold')}>{row.text}</td>
      </tr>)}
    </tbody>
    <tfoot><tr>
      <th scope="row" className="py-2 pr-2 text-left">Tổng</th>
      <td className="py-2 pr-2 text-right font-semibold tabular-nums">{result.planned}</td>
      <td className="py-2 pr-2 text-right font-semibold tabular-nums">{result.loaded}</td>
      <td className="py-2 text-right font-semibold">{result.varianceLines && result.difference === 0 ? 'Lệch theo ngăn' : result.difference === 0 ? 'Khớp' : differenceText(result.difference)}</td>
    </tr></tfoot>
  </table>
}

/** Step 5: plan against result, a reason for every line loaded ≠ planned, the result note, then complete. */
function ReconcileStep({ ticket, lines, readOnly, back, completed, stale }: {
  ticket: WorkOrder; lines: readonly RestockLine[]; readOnly: boolean; back: () => void; completed: () => void; stale: () => void
}) {
  const result = reconcile(lines)
  const [note, setNote] = useState('')
  const [reasons, setReasons] = useState<Record<string, string>>({})
  const [errors, setErrors] = useState<Record<string, string>>({})
  const [failure, setFailure] = useState('')
  const [pending, setPending] = useState(false)
  const formRef = useRef<HTMLDivElement>(null)
  const [photos, setPhotos] = useState<File[]>([])
  const focusFirst = () => requestAnimationFrame(() => formRef.current?.querySelector<HTMLElement>('[aria-invalid="true"]')?.focus())
  async function complete() {
    if (pending) return
    setFailure('')
    const { body, errors: problems } = restockCompleteBody(note, result.rows, reasons)
    const noPhoto = photos.length ? undefined : 'Chụp ít nhất 1 ảnh sau khi nạp (bắt buộc).'
    if (!body || noPhoto) { setErrors({ ...(problems ?? {}), ...(noPhoto ? { photos: noPhoto } : {}) }); focusFirst(); return }
    setPending(true); setErrors({})
    try {
      const checkedOut = await workOrdersApi.checkOut(ticket.id!, { photos, version: ticket.version ?? 0, note: body.resultNote, lineVariances: body.lineVariances })
      toast.success('Đã check-out, phiếu nạp hàng hoàn tất', { description: `${checkedOutText(ticket.machineCode, checkedOut?.machineStatus)} Cảnh báo liên kết đã được đóng; cảnh báo tồn kho của ngăn đã nạp tự đóng khi đủ hàng.`.trim() })
      completed()
    } catch (error) {
      const shown = describeCompleteError(error, result.rows, body.lineVariances)
      if (shown.error instanceof ValidationError) { setErrors(shown.error.fieldErrors); focusFirst() } else setFailure(errorMessage(shown.error))
      if (shown.stale) stale()
      setPending(false)
    }
  }
  const differing = result.rows.filter(row => row.difference !== 0)
  return <div ref={formRef} className="grid gap-4 text-[14px]">
    <ReconcileTable lines={lines} reasons />
    {!readOnly && <>
      {differing.map(row => <FormField key={row.lineId} label={`Lý do lệch ngăn ${row.slotCode} (${row.text.toLowerCase()})`} required={!row.savedReason}
        error={errors[varianceField(row.lineId)] || undefined} hint={row.savedReason ? `Đã có lý do: “${row.savedReason}”. Nhập để thay.` : 'Bắt buộc vì số hộp đã nạp khác kế hoạch. Tối đa 500 ký tự.'}>
        <Input value={reasons[row.lineId] ?? ''} maxLength={500} className="h-11 text-base sm:text-sm"
          onChange={event => { const value = event.target.value; setReasons(previous => ({ ...previous, [row.lineId]: value })); setErrors(previous => ({ ...previous, [varianceField(row.lineId)]: '' })) }} />
      </FormField>)}
      <FormField label="Kết quả nạp hàng" required error={errors.resultNote || undefined}>
        <Textarea value={note} maxLength={TICKET_LIMITS.note} rows={3} className="text-base sm:text-sm" onChange={event => { setNote(event.target.value); setErrors(previous => ({ ...previous, resultNote: '' })) }} />
      </FormField>
      <PhotoPicker files={photos} onChange={next => { setPhotos(next); setErrors(previous => ({ ...previous, photos: '' })) }} max={CHECK_OUT_MAX_PHOTOS} label="Ảnh sau khi nạp" error={errors.photos || undefined} />
      {failure && <p role="alert" className={ERROR_BOX}>{failure}</p>}
      <div className="grid gap-2 sm:flex sm:flex-wrap">
        <Button type="button" className={BIG} disabled={pending || !photos.length} onClick={complete}>{pending ? 'Đang gửi…' : 'Check-out'}</Button>
        <Button type="button" variant="outline" className={BIG} disabled={pending} onClick={back}>Quay lại: Thao tác ngăn</Button>
      </div>
    </>}
  </div>
}

function DoneStep({ ticket, lines, view, machine }: { ticket: WorkOrder; lines: readonly RestockLine[]; view: RestockView; machine?: Machine }) {
  const { can } = useSession()
  const inMaintenance = machine?.status === 'MAINTENANCE'
  const overview = can('MACHINE_WRITE') ? machinePath(ticket.machineId) : ''
  const canAlerts = can('ALERT_READ')
  if (ticket.status === 'CANCELLED') return <div className="grid gap-2 text-[14px]">
    <p>Phiếu đã bị hủy lúc {formatDateTime(ticket.cancelledAt)}{ticket.cancelledBy?.fullName ? ` bởi ${ticket.cancelledBy.fullName}` : ''}.</p>
    {ticket.cancelReason && <p className="whitespace-pre-wrap break-words">Lý do: {ticket.cancelReason}</p>}
    <p className="text-muted-foreground">Không còn bước nào. Các hộp đã nạp hoặc đã rút trước khi hủy vẫn được giữ trong lịch sử kho.</p>
  </div>
  const alerts = ticket.linkedAlerts ?? []
  return <div className="grid gap-4 text-[14px]">
    <p>Check-out lúc {formatDateTime(ticket.checkedOutAt ?? ticket.completedAt)}{ticket.completedBy?.fullName ? ` bởi ${ticket.completedBy.fullName}` : ''}.</p>
    <ReconcileTable lines={lines} reasons />
    <p className={NOTE_BOX}>{removedText(view.removedByReason)}</p>
    {ticket.resultNote && <p className={cn(NOTE_BOX, 'whitespace-pre-wrap break-words')}><span className="text-muted-foreground">Kết quả: </span>{ticket.resultNote}</p>}
    {alerts.length > 0 && <div role="status" className="grid gap-2 rounded-lg border border-primary/30 bg-primary/5 px-3.5 py-3">
      <p className="font-medium">Cảnh báo liên kết với phiếu</p>
      <ul className="grid gap-1">
        {alerts.map(alert => {
          const label = `${alertHeadline(alert)} (${alert.status === 'RESOLVED' ? 'đã xử lý' : 'đang xử lý'})`
          return <li key={alert.id}>{canAlerts && alert.id ? <Link to={alertPath(alert.id)} className={cn(LINK, 'inline-flex min-h-11 items-center')}>{label}</Link> : label}</li>
        })}
      </ul>
    </div>}
    {inMaintenance && <div className={cn(NOTE_BOX, 'grid gap-2')}>
      <p><strong className="font-medium">Máy {ticket.machineCode} vẫn ở trạng thái Bảo trì</strong> (còn phiếu khác đang làm trên máy) nên kiosk chưa bán hàng. Khi không còn việc thì chuyển máy về Hoạt động{overview ? ' ở thẻ Tổng quan của máy.' : ': nhờ Quản trị viên đổi trạng thái máy.'}</p>
      {/* Wraps on a phone: the label with the machine code is wider than 390px minus the panel padding. */}
      {overview && <p><Button asChild variant="outline" className={cn(BIG, 'h-auto min-h-11 whitespace-normal py-2')}><Link to={overview}>Mở thẻ Tổng quan của máy {ticket.machineCode}</Link></Button></p>}
    </div>}
    <p><Button asChild variant="outline" className={BIG}><Link to="/admin/tickets">Về danh sách phiếu</Link></Button></p>
  </div>
}

/** RESTOCK_PLAN: the planned lines; a line is changed or taken out only while nothing was loaded against it. */
function PlanPanel({ ticket, machineId, lines, slots, changed }: { ticket: WorkOrder; machineId: string; lines: readonly RestockLine[]; slots?: readonly Slot[]; changed: () => void }) {
  const [open, setOpen] = useState(!lines.length)
  const [adding, setAdding] = useState(false)
  const [removing, setRemoving] = useState<RestockLine | null>(null)
  const panelId = useId()
  return <section aria-labelledby={`${panelId}-title`} className={cn(PANEL, 'grid gap-3 text-[14px]')}>
    <div className="flex flex-wrap items-center justify-between gap-2">
      <h2 id={`${panelId}-title`} className="text-base font-semibold">Kế hoạch nạp ({lines.length} dòng)</h2>
      <Button type="button" variant="ghost" className="max-sm:h-11" aria-expanded={open} aria-controls={panelId} onClick={() => setOpen(value => !value)}>{open ? 'Thu gọn' : 'Sửa kế hoạch'}</Button>
    </div>
    {open && <div id={panelId} className="grid gap-3">
      {lines.map(line => <PlanLine key={line.id} ticketId={ticket.id!} line={line} capacity={line.slotStock?.capacity ?? slots?.find(slot => slot.id === line.slotId)?.capacity} changed={changed} remove={() => setRemoving(line)} />)}
      {adding
        ? <AddLine ticketId={ticket.id!} machineId={machineId} slots={slots} close={() => setAdding(false)} changed={changed} />
        : <Button type="button" variant="outline" className={BIG} onClick={() => setAdding(true)}>Thêm dòng nạp</Button>}
    </div>}
    {removing && <ConfirmDialog title={`Bỏ dòng ngăn ${removing.slotCode} khỏi kế hoạch?`} confirmLabel="Bỏ khỏi kế hoạch" close={() => setRemoving(null)}
      successMessage="Đã bỏ dòng khỏi kế hoạch" successDescription={`Ngăn ${removing.slotCode} · ${removing.productName}`}
      message={<p>Dòng “{removing.productName}, {bowls(removing.plannedQuantity ?? 0)}” chưa có hộp nào được nạp nên có thể bỏ khỏi kế hoạch. Tồn kho và lịch sử không thay đổi.</p>}
      onConfirm={async () => {
        try { await restockApi.removeLine(ticket.id!, removing.id!) } catch (error) {
          const shown = describePlanError(error)
          if (shown.stale) changed()
          throw shown.error
        }
        changed()
      }} />}
  </section>
}

function PlanLine({ ticketId, line, capacity, changed, remove }: { ticketId: string; line: RestockLine; capacity?: number; changed: () => void; remove: () => void }) {
  const [value, setValue] = useState(String(line.plannedQuantity ?? ''))
  const [emptyColumn, setEmptyColumn] = useState(false)
  const [error, setError] = useState('')
  const [pending, setPending] = useState(false)
  const loaded = (line.loadedQuantity ?? 0) > 0
  const inputId = useId()
  const limit = { ...planLimitOf(line), capacity }
  const removal = removalTaskText(line)
  async function save() {
    if (pending) return
    const problems = validateLine({ slotId: line.slotId ?? '', productId: line.productId ?? '', plannedQuantity: value, emptyColumn: '', batchId: '' }, capacity, emptyColumn ? undefined : limit.freeSpace)
    if (problems.plannedQuantity) { setError(problems.plannedQuantity); return }
    const body = updateLineBody(line, { plannedQuantity: value, productId: line.productId ?? '', emptyColumn: emptyColumn ? 'true' : '' })
    if (!body) { setError('Số hộp chưa đổi.'); return }
    setPending(true); setError('')
    try {
      await restockApi.updateLine(ticketId, line.id!, body)
      toast.success('Đã lưu dòng nạp', { description: `Ngăn ${line.slotCode} · ${bowls(body.plannedQuantity ?? line.plannedQuantity ?? 0)}` })
      changed()
    } catch (failure) {
      const shown = describePlanError(failure)
      setError(shown.error instanceof ValidationError ? shown.error.fieldErrors.plannedQuantity ?? INVALID_REQUEST : errorMessage(shown.error))
      if (shown.stale) changed()
    } finally { setPending(false) }
  }
  return <div className="grid gap-2 rounded-lg border px-3.5 py-3 sm:grid-cols-[1fr_auto] sm:items-end">
    <div className="grid gap-1">
      <span className="font-medium">Ngăn {line.slotCode} · {line.productName}</span>
      {loaded
        ? <span className="text-[13px] text-muted-foreground">Kế hoạch {bowls(line.plannedQuantity ?? 0)}, đã nạp {bowls(line.loadedQuantity ?? 0)}: không đổi được nữa.</span>
        : <>
          <FormField label="Số hộp dự kiến" required error={error || undefined} hint={planLimitText(limit)}>
            <Input id={inputId} value={value} inputMode="numeric" className="h-11 text-base sm:w-32 sm:text-sm" onChange={event => { setValue(event.target.value); setError('') }} />
          </FormField>
          {!line.removalTask && <EmptyColumnChoice checked={emptyColumn} onChange={checked => { setEmptyColumn(checked); setError('') }} />}
          <LineBatch ticketId={ticketId} line={line} changed={changed} />
          {removal && <span className="text-[13px] text-muted-foreground">{removal.text}</span>}
        </>}
    </div>
    {!loaded && <div className="flex flex-wrap gap-2">
      <Button type="button" variant="outline" className="h-11" disabled={pending} onClick={save}>{pending ? 'Đang lưu…' : 'Lưu'}</Button>
      <Button type="button" variant="ghost" className="h-11" aria-label={`Bỏ dòng ngăn ${line.slotCode} khỏi kế hoạch`} onClick={remove}>Bỏ khỏi kế hoạch</Button>
    </div>}
  </div>
}

/** L7 (BE #146): empty the column in this work order, so the line may plan up to the column's capacity. */
function EmptyColumnChoice({ checked, onChange }: { checked: boolean; onChange: (checked: boolean) => void }) {
  const id = useId()
  return <div className="grid gap-1">
    <label htmlFor={id} className="flex min-h-11 cursor-pointer items-center gap-2.5 text-sm font-medium">
      <input id={id} type="checkbox" checked={checked} aria-describedby={`${id}-hint`} className="size-4.5 shrink-0 cursor-pointer accent-primary" onChange={event => onChange(event.target.checked)} />
      {EMPTY_COLUMN_LABEL}
    </label>
    <p id={`${id}-hint`} className="text-[13px] text-muted-foreground">{EMPTY_COLUMN_HINT}</p>
  </div>
}

/** Đợt 4: the batch the Staff loads the line from; changing it saves at once (only while nothing was loaded). */
function LineBatch({ ticketId, line, changed }: { ticketId: string; line: RestockLine; changed: () => void }) {
  const batches = useBatchOptions(line.productId ?? '')
  const [error, setError] = useState('')
  const [pending, setPending] = useState(false)
  async function choose(batchId: string) {
    if (!batchId || batchId === line.batchId || pending) return
    setPending(true); setError('')
    try {
      await restockApi.updateLine(ticketId, line.id!, { batchId })
      toast.success('Đã đổi lô của dòng', { description: `Ngăn ${line.slotCode}` })
      changed()
    } catch (failure) {
      const shown = describePlanError(failure)
      setError(errorMessage(shown.error))
      if (shown.stale) changed()
    } finally { setPending(false) }
  }
  const current = line.batchId && !batches.some(option => option.value === line.batchId) ? [{ value: line.batchId, label: line.batchCode ?? line.batchId }] : []
  return <FormField label="Lô hàng" required error={error || undefined} hint={lineBatchText(line)}>
    <NativeSelect value={line.batchId ?? ''} disabled={pending} className="h-11 text-base sm:text-sm" onChange={event => void choose(event.target.value)}>
      {!line.batchId && <option value="">Chọn lô…</option>}
      {[...current, ...batches].map(option => <option key={option.value} value={option.value}>{option.label}</option>)}
    </NativeSelect>
  </FormField>
}

function AddLine({ ticketId, machineId, slots, close, changed }: { ticketId: string; machineId: string; slots?: readonly Slot[]; close: () => void; changed: () => void }) {
  const products = useProductOptions(true)
  const form = useForm<LineValues>({ ...NEW_LINE, batchId: '' })
  const { values, errors } = form
  const batches = useBatchOptions(values.productId)
  const [failure, setFailure] = useState('')
  const [pending, setPending] = useState(false)
  const usable = (slots ?? []).filter(slot => slot.machineId === machineId && slot.status !== 'INACTIVE')
  const capacity = usable.find(slot => slot.id === values.slotId)?.capacity
  async function add() {
    if (pending) return
    setFailure('')
    const problems = validateLine(values, capacity)
    if (Object.keys(problems).length) { form.setErrors(problems); return }
    setPending(true)
    try {
      await restockApi.addLine(ticketId, values.batchId ? { ...lineInputBody(values), batchId: values.batchId } : lineInputBody(values))
      toast.success('Đã thêm dòng nạp')
      changed(); close()
    } catch (error) {
      const shown = describePlanError(error)
      if (shown.error instanceof ValidationError) { form.setErrors(shown.error.fieldErrors); setFailure(CHECK_FIELDS) } else setFailure(errorMessage(shown.error))
      if (shown.stale) changed()
      setPending(false)
    }
  }
  return <div className="grid gap-3 rounded-lg border border-dashed px-3.5 py-3">
    <div className="grid gap-3 sm:grid-cols-2">
      <FormField label="Ngăn" required error={errors.slotId || undefined}>
        <NativeSelect value={values.slotId} className="h-11 text-base sm:text-sm" onChange={event => form.set('slotId')(event.target.value)}>
          <option value="">Chọn ngăn…</option>
          {usable.map(slot => <option key={slot.id} value={slot.id}>Ngăn {slot.slotCode} (sức chứa {slot.capacity})</option>)}
        </NativeSelect>
      </FormField>
      <FormField label="Sản phẩm" required error={errors.productId || undefined}>
        <NativeSelect value={values.productId} className="h-11 text-base sm:text-sm" onChange={event => form.set('productId')(event.target.value)}>
          <option value="">Chọn sản phẩm…</option>
          {products.map(option => <option key={option.value} value={option.value}>{option.label}</option>)}
        </NativeSelect>
      </FormField>
      <FormField label="Lô hàng">
        <NativeSelect value={values.batchId} disabled={!values.productId} className="h-11 text-base sm:text-sm" onChange={event => form.set('batchId')(event.target.value)}>
          <option value="">{values.productId ? 'Lô: hệ thống tự chọn' : 'Chọn sản phẩm trước'}</option>
          {batches.map(option => <option key={option.value} value={option.value}>{option.label}</option>)}
        </NativeSelect>
      </FormField>
      <FormField label="Số hộp dự kiến" required error={errors.plannedQuantity || undefined}>
        <Input value={values.plannedQuantity} inputMode="numeric" className="h-11 text-base sm:text-sm" onChange={event => form.set('plannedQuantity')(event.target.value)} />
      </FormField>
    </div>
    <EmptyColumnChoice checked={values.emptyColumn === 'true'} onChange={checked => form.set('emptyColumn')(checked ? 'true' : '')} />
    {failure && <p role="alert" className={ERROR_BOX}>{failure}</p>}
    <div className="flex flex-wrap gap-2">
      <Button type="button" className="h-11" disabled={pending} onClick={add}>{pending ? 'Đang thêm…' : 'Thêm dòng'}</Button>
      <Button type="button" variant="ghost" className="h-11" disabled={pending} onClick={close}>Hủy</Button>
    </div>
  </div>
}

export default TicketRestockPage
