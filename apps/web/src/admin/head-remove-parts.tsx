// "Rút hộp" of a dispense-failed head on the stock map (guide "fe-guide-temperature-only-and-remove-bowl" part B).
// The box cannot be recorded as taken out by hand (POST /inventory/{id}/remove answers 409 for DISPENSE_FAILED): the
// machine has to drop it, so the button sends the maintenance command REMOVE_ITEM (reason DISPENSE_FAILED, the head's
// inventoryItemId) to the column, then follows it (GET /maintenance-commands/{id} every 1.5 s, at most 60 s):
// COMPLETED reloads the map (the next box becomes the head), FAILED says why and allows a new try (new Idempotency-Key),
// NEEDS_RECONCILIATION asks Staff what happened at the machine (ReconcileDialog). The button is always shown; while a
// rule is not met (machine not in MAINTENANCE, offline, another command running, refill gate open, a box held for an
// order, no MAINTENANCE_COMMAND_EXECUTE) it is locked with why and what to do. #89: the command goes under the caller's
// IN_PROGRESS work order of the machine; #93: an OPEN task of the column must allow it (REMOVE_JAMMED, reason
// DISPENSE_FAILED); #91: no command while a column of the machine is open. Rules: ./maintenance-commands.ts, ./work-order-tasks.ts.
import { useEffect, useId, useRef, useState } from 'react'
import { PackageMinus } from 'lucide-react'
import { toast } from 'sonner'
import type { InventoryItem, MaintenanceCommand, Slot } from '../api/resources.ts'
import { AlertDialog, AlertDialogCancel, AlertDialogContent, AlertDialogDescription, AlertDialogFooter, AlertDialogTitle } from '../components/ui/alert-dialog.tsx'
import { Button } from '../components/ui/button.tsx'
import { FormField } from '../components/ui/form-field.tsx'
import { Textarea } from '../components/ui/input.tsx'
import { cn } from '../lib/cn.ts'
import { Link } from './kit.tsx'
import {
  NOTE_MAX, WATCH_TIMEOUT, failureText, headRemoveLock, headRemoveWarning, needsRefresh, progressText, sendMaintenanceCommand, watchCommand,
} from './maintenance-commands.ts'
import type { HeadCommandEnv } from './head-remove.ts'
import { ReconcileDialog } from './maintenance-parts.tsx'
import { MyWorkLink, WorkOrderBar } from './machine-work-parts.tsx'
import { commandScope } from './work-order-tasks.ts'
import type { CommandScope } from './work-order-tasks.ts'
import { errorMessage } from './useApi.ts'
import { useSession } from './useSession.ts'
import { useReturnFocus } from './return-focus.ts'

const ERROR_BOX = 'rounded-md border border-destructive/30 bg-destructive/8 px-2 py-1.5 text-xs text-destructive'

type Phase =
  | { kind: 'idle' }
  | { kind: 'watching'; command: MaintenanceCommand }
  | { kind: 'failed'; command: MaintenanceCommand }
  | { kind: 'reconcile'; command: MaintenanceCommand }
  | { kind: 'timeout'; command: MaintenanceCommand }

/** The button, its lock, the confirmation and the follow-up of the command it sent, under a dispense-failed head. */
export function HeadRemoveCommand({ env, slot, item, reservedInSlot, describedBy }: {
  env: HeadCommandEnv; slot: Slot; item: InventoryItem; reservedInSlot: number; describedBy: string
}) {
  const { can } = useSession()
  const canReset = can('MACHINE_RESET')
  const lockId = useId()
  const statusId = useId()
  const [asking, setAsking] = useState(false)
  const [phase, setPhase] = useState<Phase>({ kind: 'idle' })
  const [reconciling, setReconciling] = useState(false)
  const watch = useRef<AbortController | null>(null)
  useEffect(() => () => watch.current?.abort(), [])

  const watching = phase.kind === 'watching'
  const work = env.work
  const scope = commandScope(work.selected, work.tasks, slot.id, 'REMOVE_ITEM')
  const machineRules = headRemoveLock({
    canMaintain: can('MAINTENANCE_COMMAND_EXECUTE'), canChangeStatus: can('MACHINE_WRITE'), machineStatus: env.machine.status!,
    connection: env.connection.shown, neverConnected: env.connection.never, running: env.running, missing: env.missing,
    refillGateOpen: slot.refillGateOpen, reservedInSlot, hasWorkOrder: work.hasWorkOrder, machineOpenColumns: env.openColumns,
  })
  const taskLock = machineRules ? null
    : work.loading || work.error ? { code: 'task' as const, reason: work.loading ? 'Đang tìm phiếu bạn đang thực hiện cho máy này…' : 'Không tải được phiếu bạn đang làm.', next: work.error ? 'Tải lại trang rồi thử lại.' : '' }
    : work.selected && !scope.allowed ? { code: 'task' as const, reason: scope.blocked ?? '', next: '' } : null
  const lock = watching ? null : machineRules ?? taskLock

  async function follow(command: MaintenanceCommand) {
    watch.current?.abort()
    const controller = new AbortController()
    watch.current = controller
    setPhase({ kind: 'watching', command })
    try {
      const end = await watchCommand(command, { signal: controller.signal, onUpdate: next => setPhase({ kind: 'watching', command: next }) })
      if (controller.signal.aborted) return
      if (!end) { setPhase({ kind: 'timeout', command }); env.refresh(); return }
      if (end.status === 'COMPLETED' || (end.status === 'RECONCILED' && end.reconciliationOutcome === 'DONE')) {
        toast.success(`Đã rút hộp đáy ngăn ${slot.slotCode}`, { description: 'Hộp kế tiếp đã xuống đáy ngăn.' })
        setPhase({ kind: 'idle' })
      } else if (end.status === 'NEEDS_RECONCILIATION') setPhase({ kind: 'reconcile', command: end })
      else setPhase({ kind: 'failed', command: end })
      env.refresh()
    } catch (error) {
      if (controller.signal.aborted) return
      toast.error('Không theo dõi được lệnh', { description: errorMessage(error) })
      setPhase({ kind: 'timeout', command })
      env.refresh()
    }
  }

  const command = phase.kind === 'idle' ? undefined : phase.command
  const machinePath = `/admin/machines/${env.machine.id}?tab=maintenance`
  return <div className="grid gap-1.5">
    <Button type="button" size="sm" variant={lock || watching ? 'outline' : 'destructive'}
      className={cn('justify-self-start max-sm:h-11', (lock || watching) && 'cursor-not-allowed opacity-60 hover:bg-card')}
      data-focus-key={`head-remove-${slot.id}`} aria-label={`Rút hộp đáy ngăn ${slot.slotCode}`}
      aria-disabled={lock || watching ? 'true' : undefined}
      aria-describedby={[describedBy, lock ? lockId : '', command ? statusId : ''].filter(Boolean).join(' ')}
      onClick={event => { if (lock || watching) { event.preventDefault(); return } setAsking(true) }}>
      <PackageMinus aria-hidden="true" />{watching ? 'Đang rút hộp…' : 'Rút hộp'}
    </Button>
    {!lock && work.selected && <WorkOrderBar work={work} />}
    {lock && <p id={lockId} className="text-xs text-muted-foreground">{lock.reason} {lock.next}
      {lock.code === 'status' || lock.code === 'gate' || lock.code === 'running' || lock.code === 'column'
        ? <> <Link to={machinePath} className="font-medium">Mở thẻ Bảo trì của máy</Link></> : null}
      {lock.code === 'workOrder' ? <> <MyWorkLink /></> : null}</p>}
    <div id={statusId} role="status" aria-live="polite" className="text-xs">
      {phase.kind === 'watching' && <p className="text-muted-foreground">{progressText(phase.command.status)}</p>}
      {phase.kind === 'failed' && <p className={ERROR_BOX}>
        {phase.command.failureReason === 'CONTROLLER_FAULT'
          ? 'Máy không rút được hộp: bộ điều khiển đang lỗi FAULT nên từ chối lệnh. Tồn kho không đổi.'
          : `Máy không rút được hộp: ${failureText(phase.command.failureReason)} Tồn kho không đổi.`}
        {phase.command.failureReason === 'CONTROLLER_FAULT' && (canReset
          ? <> <Link to={machinePath} className="font-medium">Khởi động lại bộ điều khiển ở thẻ Bảo trì</Link>, rồi rút hộp lại.</>
          : ' Báo Quản trị viên khởi động lại bộ điều khiển (Reset máy) rồi rút hộp lại.')}
        {phase.command.failureReason !== 'CONTROLLER_FAULT' && ' Bấm Rút hộp để thử lại.'}
      </p>}
      {phase.kind === 'reconcile' && <div className={cn(ERROR_BOX, 'grid gap-1.5')}>
        <p>Máy đã nhận lệnh nhưng không báo xong ({failureText(phase.command.failureReason)}). Kiểm tra ngăn tại máy rồi ghi lại hộp đã ra hay chưa.</p>
        <Button type="button" size="sm" variant="outline" className="justify-self-start max-sm:h-11" onClick={() => setReconciling(true)}>Đối soát</Button>
      </div>}
      {phase.kind === 'timeout' && <p className="text-muted-foreground">{WATCH_TIMEOUT}</p>}
    </div>
    {asking && <ConfirmRemove env={env} slot={slot} item={item} scope={scope} close={() => setAsking(false)} sent={follow} />}
    {reconciling && phase.kind === 'reconcile' && <ReconcileDialog command={{ ...phase.command, slotCode: phase.command.slotCode ?? slot.slotCode }}
      close={() => setReconciling(false)} done={() => { setPhase({ kind: 'idle' }); env.refresh() }} />}
  </div>
}

/** "Cửa dưới của ngăn … sẽ mở": the warning, an optional note, then POST REMOVE_ITEM with the click's Idempotency-Key. */
function ConfirmRemove({ env, slot, item, scope, close, sent }: {
  env: HeadCommandEnv; slot: Slot; item: InventoryItem; scope: CommandScope; close: () => void; sent: (command: MaintenanceCommand) => void
}) {
  const [note, setNote] = useState('')
  const [pending, setPending] = useState(false)
  const [failure, setFailure] = useState('')
  const [noteError, setNoteError] = useState('')
  const { onCloseAutoFocus } = useReturnFocus()
  async function confirm() {
    if (pending) return
    setPending(true); setFailure(''); setNoteError('')
    try {
      const command = await sendMaintenanceCommand(env.attempts, env.machine.id, slot.id, 'REMOVE_ITEM', {
        reason: scope.reason ?? 'DISPENSE_FAILED', inventoryItemId: item.id, note, workOrderId: env.work.selected?.id, taskId: scope.task?.id, noteRequired: scope.noteRequired,
      })
      close()
      sent(command)
    } catch (error) {
      const fields = (error as { fieldErrors?: Record<string, string> }).fieldErrors
      if (fields?.note) setNoteError(fields.note)
      setFailure(errorMessage(error)); setPending(false)
      if (needsRefresh(error)) env.refresh()
    }
  }
  return <AlertDialog open onOpenChange={open => { if (!open && !pending) close() }}>
    <AlertDialogContent aria-busy={pending} onEscapeKeyDown={event => { if (pending) event.preventDefault() }} onCloseAutoFocus={onCloseAutoFocus}>
      <AlertDialogTitle>Rút hộp đáy ngăn {slot.slotCode}?</AlertDialogTitle>
      <AlertDialogDescription asChild><div className="grid gap-2">
        <p className="font-medium text-foreground">{headRemoveWarning(slot.slotCode)}</p>
        <p>Hộp {item.productName ?? ''}{item.batchCode ? ` (lô ${item.batchCode})` : ''} nhả hàng thất bại. Khi máy báo xong, hộp chuyển Đã rút và ngăn bán tiếp từ hộp kế tiếp. Nếu máy không rút được, tồn kho không đổi.</p>
      </div></AlertDialogDescription>
      <FormField label={scope.noteRequired ? 'Ghi chú' : 'Ghi chú (không bắt buộc)'} required={scope.noteRequired} error={noteError || undefined}
        hint={scope.noteRequired ? `Ghi rõ hộp hỏng thế nào (bắt buộc với việc rút hộp hỏng). Tối đa ${NOTE_MAX} ký tự.` : `Ví dụ: đã kiểm tra tại máy. Tối đa ${NOTE_MAX} ký tự.`}>
        <Textarea value={note} rows={2} disabled={pending} onChange={event => setNote(event.target.value)} />
      </FormField>
      {failure && <p className="rounded-lg border border-destructive/30 bg-destructive/8 px-3.5 py-2.5 text-[13px] text-destructive" role="alert">{failure}</p>}
      <AlertDialogFooter>
        <AlertDialogCancel disabled={pending}>Hủy</AlertDialogCancel>
        <Button type="button" variant="destructive" disabled={pending} onClick={confirm}>{pending ? 'Đang gửi…' : 'Rút hộp'}</Button>
      </AlertDialogFooter>
    </AlertDialogContent>
  </AlertDialog>
}
