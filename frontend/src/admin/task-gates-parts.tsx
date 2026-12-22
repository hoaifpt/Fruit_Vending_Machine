// Đợt 4 (ĐX-5): the six gate buttons inside the work order the worker is doing ("Việc theo cột" of the ticket page), so
// the work is done from one place: every column with an OPEN task shows all six (luồng staff: pressed freely, a close
// asks nothing), and a column whose gate is still open always shows its close.
// What locks the buttons (machine not in Bảo trì, OFFLINE, a command running, no permission) is said once above them.
// Rules: ./slot-control.ts, ./maintenance-commands.ts.
import { useEffect, useRef, useState } from 'react'
import type { Ref } from 'react'
import { Lock as LockIcon } from 'lucide-react'
import { toast } from 'sonner'
import { machinesApi, maintenanceCommandsApi, slotsApi } from '../api/resources.ts'
import type { GateOperation, InventorySummary, MaintenanceCommand, Slot, WorkOrder, WorkOrderTask } from '../api/resources.ts'
import { cn } from '../lib/cn.ts'
import { CONNECTION_POLL_MS } from './connection.ts'
import {
  MAINTENANCE_IDLE_POLL_MS, MAINTENANCE_POLL_MS, commandLabel, commandStatusLabel, createAttempts, isMaintenanceMissing, machineLock, needsRefresh, runningCommand,
} from './maintenance-commands.ts'
import type { Lock } from './maintenance-commands.ts'
import { SlotControl } from './slot-control-parts.tsx'
import { anyOpen, gatesOf, headEmptySlots, openGatesText } from './slot-control.ts'
export { pairsOfTask } from './slot-control.ts'
import type { Gate } from './slot-control.ts'
import { errorMessage, useApi } from './useApi.ts'
import { useConnection } from './useConnection.ts'
import { useSession } from './useSession.ts'
import { commandScope } from './work-order-tasks.ts'

const NOTE_BOX = 'rounded-lg border bg-muted/40 px-3.5 py-2.5 text-[13px]'
const ERROR_BOX = 'rounded-lg border border-destructive/30 bg-destructive/8 px-3.5 py-2.5 text-[13px] text-destructive'

export interface TicketGates {
  lock: Lock | null
  running?: MaintenanceCommand
  lockRef: Ref<HTMLDivElement>
  failure: string
  slots?: Slot[]
  slotOf: (slotId: string | undefined) => Slot | undefined
  summaryOf: (slotId: string | undefined) => InventorySummary | undefined
  /** Codes and ids of the machine's columns with a gate open. */
  openSlots: Slot[]
  /** Columns closed with bowls but none in the selling position: they need their buttons until one is in place. */
  emptyHeads: Slot[]
  control: (slotId: string | undefined, pairs: readonly Gate[]) => React.ReactNode
}

/** Everything the gate buttons of one work order share: the machine, its newest command, its columns and their bowls. */
export function useTicketGates(ticket: WorkOrder, tasks: readonly WorkOrderTask[] | undefined, enabled: boolean, changed: () => void): TicketGates {
  const { can } = useSession()
  const machineId = ticket.machineId ?? ''
  const [tick, setTick] = useState(0)
  const [fast, setFast] = useState(false)
  const commands = useApi(signal => enabled ? maintenanceCommandsApi.list({ machineId, page: 0, size: 1 }, signal) : Promise.resolve(undefined), `ticket-gates-commands|${machineId}|${enabled}`,
    { pollMs: enabled ? (fast ? MAINTENANCE_POLL_MS : MAINTENANCE_IDLE_POLL_MS) : undefined, stopOn: isMaintenanceMissing })
  const [sent, setSent] = useState<MaintenanceCommand | null>(null)
  const listed = !!sent && !!commands.data?.content.some(command => command.id === sent.id || (command.createdAt ?? '') > (sent.createdAt ?? ''))
  const running = runningCommand(commands.data?.content) ?? (sent && !listed ? sent : undefined)
  if (commands.data && fast !== !!running) setFast(!!running)
  const machine = useApi(signal => enabled ? machinesApi.get(machineId, signal) : Promise.resolve(undefined), `ticket-gates-machine|${machineId}|${enabled}|${tick}`,
    { pollMs: enabled ? CONNECTION_POLL_MS : undefined })
  const shown = useConnection(machine.data?.lastSeenAt, machine, machine.data?.connectivity)
  // A task closed or reopened (e.g. a removal confirmed) may leave a column without a bowl in the selling position: read the columns again.
  const taskKey = (tasks ?? []).map(task => `${task.id}:${task.status}:${task.version ?? ''}`).join(',')
  const slots = useApi(signal => enabled ? slotsApi.list(machineId, { page: 0, size: 20, sort: 'slotCode,asc' }, signal) : Promise.resolve(undefined), `ticket-gates-slots|${machineId}|${enabled}|${tick}|${taskKey}`)
  const emptyHeads = headEmptySlots(slots.data?.content)
  const slotIds = [...new Set([...(tasks ?? []).filter(task => task.status === 'OPEN').map(task => task.slotId ?? ''), ...emptyHeads.map(slot => slot.id ?? '')].filter(Boolean))].sort()
  const summaries = useApi(async signal => {
    if (!enabled) return undefined
    const entries = await Promise.all(slotIds.map(async slotId => [slotId, await slotsApi.summary(machineId, slotId, signal)] as const))
    return Object.fromEntries(entries) as Record<string, InventorySummary>
  }, `ticket-gates-summaries|${machineId}|${slotIds.join(',')}|${enabled}|${tick}`)
  const [attempts] = useState(createAttempts)
  const [failure, setFailure] = useState('')
  const lockRef = useRef<HTMLDivElement>(null)

  // A command that just ended may have moved a gate or the bowls: read everything again (and the tasks of the ticket).
  const lastRunning = useRef<string | undefined>(undefined)
  useEffect(() => {
    if (lastRunning.current && !running) { setTick(value => value + 1); changed() }
    lastRunning.current = running?.id
  }, [running, changed])

  const missing = isMaintenanceMissing(commands.error) && !commands.data
  const lock = enabled ? machineLock({
    canMaintain: can('MAINTENANCE_COMMAND_EXECUTE'), canChangeStatus: can('MACHINE_WRITE'), machineStatus: machine.data?.status ?? 'MAINTENANCE',
    connection: shown.shown, neverConnected: shown.never, running, missing,
  }) : null
  const slotOf = (slotId: string | undefined) => slots.data?.content.find(slot => slot.id === slotId)
  const summaryOf = (slotId: string | undefined) => (slotId ? summaries.data?.[slotId] : undefined)
  const openSlots = (slots.data?.content ?? []).filter(slot => anyOpen(gatesOf(slot)))
  const control = (slotId: string | undefined, pairs: readonly Gate[]) => {
    const slot = slotOf(slotId)
    if (!enabled || !slot) return null
    return <SlotControl machineId={machineId} slot={slot} summary={summaryOf(slotId)} workOrderId={ticket.id} attempts={attempts}
      scopeOf={(operation: GateOperation) => commandScope(ticket, tasks, slot.id, operation, false, slot.headReady === false)}
      lock={lock} onLocked={() => (lockRef as { current: HTMLDivElement | null }).current?.focus()} pairs={pairs} freeClose
      sent={command => {
        setFailure(''); setSent(command); commands.reload()
        toast.success(`Đã gửi lệnh “${commandLabel(command.operation)}”`, { description: `Ngăn ${command.slotCode ?? ''}. Chờ máy báo xong.` })
      }}
      failed={error => {
        setFailure(errorMessage(error))
        if (needsRefresh(error)) { setTick(value => value + 1); commands.reload(); changed() }
      }} />
  }
  return { lock, running, lockRef, failure, slots: slots.data?.content, slotOf, summaryOf, openSlots, emptyHeads, control }
}

/** The command the machine is running, or why every button is locked now, and the last failure. */
export function TicketGatesState({ gates }: { gates: TicketGates }) {
  const { lock, running, lockRef, failure, openSlots } = gates
  const open = openGatesText(openSlots.map(slot => slot.slotCode ?? '?'))
  return <>
    {open && <p role="status" className="mb-3 rounded-lg border border-destructive/30 bg-destructive/8 px-3.5 py-2.5 text-[13px] font-medium text-destructive">{open}</p>}
    {running && <p role="status" className={cn(NOTE_BOX, 'mb-3')}>
      <strong className="font-medium">Đang chờ máy: “{commandLabel(running.operation)}”{running.slotCode ? ` ngăn ${running.slotCode}` : ''}</strong> ({commandStatusLabel(running.status).toLowerCase()}). Trang tự cập nhật mỗi 2 giây.
    </p>}
    {!running && lock && <div ref={lockRef} tabIndex={-1} data-lock={lock.code}
      className="mb-3 flex gap-3 rounded-xl border border-status-warning-foreground/30 bg-status-warning px-4 py-3.5 text-[13px] text-status-warning-foreground focus-visible:ring-3 focus-visible:ring-ring/40 focus-visible:outline-none">
      <LockIcon aria-hidden="true" className="mt-0.5 size-4 shrink-0" />
      <div className="grid min-w-0 gap-1">
        <p className="font-semibold">Các nút cổng đang khóa</p>
        <p>{lock.reason}</p>
        <p><strong className="font-semibold">Việc cần làm:</strong> {lock.next}</p>
      </div>
    </div>}
    {failure && <p role="alert" className={cn(ERROR_BOX, 'mb-3')}>{failure}</p>}
  </>
}
