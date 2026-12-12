// Đợt 4 (ĐX-5): the "Điều khiển ngăn" of one column, six buttons in three pairs (dưới, trên, tất cả), and the dialog
// that asks what was done when a gate closes. Used by the machine's maintenance tab, the restock screen and the tasks of a
// work order. Rules and wording: ./slot-control.ts.
import { useId, useState } from 'react'
import { Lock as LockIcon } from 'lucide-react'
import { toast } from 'sonner'
import { ApiError } from '../api/client.ts'
import { ordersApi } from '../api/resources.ts'
import type { InventorySummary, MaintenanceCommand, MaintenanceReason, RestockLine, Slot } from '../api/resources.ts'
import { Button } from '../components/ui/button.tsx'
import { FormField } from '../components/ui/form-field.tsx'
import { Input, NativeSelect, Textarea } from '../components/ui/input.tsx'
import { cn } from '../lib/cn.ts'
import { formatDateTime, formatMoney } from '../lib/format.ts'
import { FormDialog } from './kit.tsx'
import type { Attempts, Lock } from './maintenance-commands.ts'
import { NOTE_MAX, REASON_OPTIONS, reasonLabel } from './maintenance-commands.ts'
import { useBatchOptions } from './options.ts'
import {
  GATE_LABELS, GATE_PURPOSE, buttonState, bowlsText, closeKindOf, gateCommandBody, gateStateText, gatesOf, isOpening, sendGateCommand, validateJam, validateLoads,
  validateRemove,
} from './slot-control.ts'
import type { CloseKind, Gate, GateContext, JamOutcome, LoadRow } from './slot-control.ts'
import type { CommandScope } from './work-order-tasks.ts'
import { useApi } from './useApi.ts'
import type { GateOperation } from '../api/resources.ts'

const LOCKED = 'cursor-not-allowed border-dashed bg-card text-muted-foreground shadow-none hover:bg-card hover:text-muted-foreground'
const PAIRS: readonly { gate: Gate; open: GateOperation; close: GateOperation; title: string }[] = [
  { gate: 'UPPER', open: 'OPEN_UPPER', close: 'CLOSE_UPPER', title: 'Ngăn trên' },
  { gate: 'LOWER', open: 'OPEN_LOWER', close: 'CLOSE_LOWER', title: 'Ngăn dưới' },
  { gate: 'ALL', open: 'OPEN_ALL', close: 'CLOSE_ALL', title: 'Cả cột' },
]

export interface SlotControlProps {
  machineId: string
  slot: Slot
  summary?: InventorySummary
  /** The caller's IN_PROGRESS work order of the machine (every gate command goes under it). */
  workOrderId?: string
  /** #93 scope of each opening under that work order (the task and its reason); undefined: no restriction known. */
  scopeOf?: (operation: GateOperation) => CommandScope | undefined
  /** Machine-wide lock (status, connection, running command, permission): every button locked with the reason. */
  lock: Lock | null
  lockId?: string
  /** Called when a locked button is pressed (focus the lock notice). */
  onLocked?: () => void
  attempts: Attempts
  /** Restock lines of this column: "Đóng ngăn trên" asks the bowls loaded per line. */
  lines?: readonly RestockLine[]
  readOnly?: boolean
  /** Which pairs to show (all three by default). */
  pairs?: readonly Gate[]
  /**
   * Đợt 4 (luồng staff): a close is sent at once, nothing is asked; what was done is typed once afterwards (task result,
   * bowls loaded per line). Only a stuck bowl under a REMOVE_JAMMED task still asks who got it at "Đóng ngăn dưới".
   */
  freeClose?: boolean
  sent: (command: MaintenanceCommand) => void
  failed: (error: unknown) => void
}

/** Six buttons of one column, with the state of its gates and what each pair is for. */
export function SlotControl({ machineId, slot, summary, workOrderId, scopeOf, lock, lockId, onLocked, attempts, lines, readOnly, pairs, freeClose, sent, failed }: SlotControlProps) {
  const gates = gatesOf(slot)
  const [busy, setBusy] = useState<GateOperation | null>(null)
  const [closing, setClosing] = useState<GateOperation | null>(null)
  const context = (operation: GateOperation): GateContext => {
    const scope = scopeOf?.(isOpening(operation) ? operation : (operation.replace('CLOSE_', 'OPEN_') as GateOperation))
    return { workOrderId, taskId: scope?.task?.id, reason: scope?.reason }
  }
  async function send(operation: GateOperation) {
    if (busy) return
    setBusy(operation)
    try { sent(await sendGateCommand(attempts, machineId, slot.id!, gateCommandBody(operation, context(operation)))) } catch (error) { failed(error) } finally { setBusy(null) }
  }
  const asksAtClose = (operation: GateOperation) => {
    if (!freeClose) return true
    return operation === 'CLOSE_LOWER' && scopeOf?.('OPEN_LOWER')?.task?.type === 'REMOVE_JAMMED'
  }
  const press = (operation: GateOperation) => {
    if (lock) { onLocked?.(); return }
    if (isOpening(operation) || !asksAtClose(operation)) void send(operation)
    else setClosing(operation)
  }
  const blockedOf = (operation: GateOperation): string | undefined => {
    const state = buttonState(operation, gates, summary)
    if (state.blocked) return state.blocked
    if (isOpening(operation)) {
      const scope = scopeOf?.(operation)
      if (scope && !scope.allowed) return scope.blocked
    }
    return undefined
  }
  return <div className="grid gap-3" data-slot-control={slot.slotCode}>
    <p className={cn('text-[13px]', gates.lower || gates.upper ? 'font-medium text-destructive' : 'text-muted-foreground')} role="status">
      Ngăn {slot.slotCode}: {gateStateText(gates)}{gates.lower || gates.upper ? ' Máy không bán cho tới khi đóng hết cổng.' : ''}
    </p>
    <ul className={cn('grid gap-3', (pairs?.length ?? 3) > 1 && 'sm:grid-cols-3')} aria-label={`Điều khiển ngăn ${slot.slotCode}`}>
      {PAIRS.filter(pair => !pairs || pairs.includes(pair.gate) || (pair.gate === 'LOWER' ? gates.lower : pair.gate === 'UPPER' ? gates.upper : false)).map(pair => <li key={pair.gate} className="grid content-start gap-2 rounded-lg border px-3 py-3">
        <p className="text-[13px] font-semibold">{pair.title}</p>
        <p className="text-[12px] text-muted-foreground">{GATE_PURPOSE[pair.gate]}</p>
        {!readOnly && [pair.open, pair.close].map(operation => <GateButton key={operation} operation={operation} lock={lock} lockId={lockId}
          blocked={blockedOf(operation)} next={buttonState(operation, gates, summary).next} pending={busy === operation} busy={!!busy} onPress={() => press(operation)} />)}
      </li>)}
    </ul>
    {closing && <CloseDialog kind={closeKindOf(closing)!} operation={closing} machineId={machineId} slot={slot} summary={summary} lines={lines}
      reason={context(closing).reason} close={() => setClosing(null)}
      send={async values => {
        const command = await sendGateCommand(attempts, machineId, slot.id!, gateCommandBody(closing, context(closing), values))
        sent(command)
      }} />}
  </div>
}

function GateButton({ operation, lock, lockId, blocked, next, pending, busy, onPress }: {
  operation: GateOperation; lock: Lock | null; lockId?: string; blocked?: string; next?: boolean; pending: boolean; busy: boolean; onPress: () => void
}) {
  const hintId = useId()
  const locked = !!lock || !!blocked
  return <span className="grid gap-1">
    <Button type="button" variant={next && !locked ? 'default' : 'outline'} data-gate={operation} className={cn('h-11 w-full justify-center', (locked || busy) && LOCKED)}
      aria-disabled={locked || busy || undefined} aria-describedby={[lock ? lockId : undefined, !lock && blocked ? hintId : undefined].filter(Boolean).join(' ') || undefined}
      onClick={() => { if (lock) { onPress(); return } if (!blocked && !busy) onPress() }}>
      {locked && <LockIcon aria-hidden="true" />}{pending ? 'Đang gửi…' : GATE_LABELS[operation]}
    </Button>
    {!lock && blocked && <span id={hintId} className="text-[12px] text-muted-foreground">{blocked}</span>}
  </span>
}

type CloseSend = (values: Parameters<typeof gateCommandBody>[2] & object) => Promise<void>

/** What the person did while the gate was open; sending it closes the gate. */
function CloseDialog({ kind, operation, machineId, slot, summary, lines, reason, close, send }: {
  kind: CloseKind; operation: GateOperation; machineId: string; slot: Slot; summary?: InventorySummary; lines?: readonly RestockLine[]; reason?: MaintenanceReason
  close: () => void; send: CloseSend
}) {
  const title = `${GATE_LABELS[operation]} ngăn ${slot.slotCode}`
  if (kind === 'remove') return <RemoveDialog title={title} present={summary?.occupiedCount} reason={reason} close={close} send={send} />
  if (kind === 'load') return <LoadDialog title={title} free={summary?.remainingCapacity} lines={lines} close={close} send={send} />
  return <JamDialog title={title} machineId={machineId} close={close} send={send} />
}

function RemoveDialog({ title, present, reason, close, send }: { title: string; present?: number; reason?: MaintenanceReason; close: () => void; send: CloseSend }) {
  const [values, setValues] = useState({ count: present !== undefined ? String(present) : '', reason: (reason ?? '') as MaintenanceReason | '', note: '' })
  const [errors, setErrors] = useState<Record<string, string>>({})
  return <FormDialog title={title} submitLabel="Đóng tất cả" danger close={close} onFieldErrors={setErrors} onSubmit={async () => {
    const problems = validateRemove(values, present)
    setErrors(problems)
    if (Object.keys(problems).length) throw new ApiError(400, 'Kiểm tra lại các ô được đánh dấu.', problems)
    await send({ kind: 'remove', values })
  }}>
    <p className="text-[13px] text-muted-foreground">Máy đóng cổng trên rồi cổng dưới. Số tô bạn nhập được ghi Đã rút từ đầu cột (tô sẽ bán tiếp theo trước){present !== undefined ? `; ngăn đang có ${bowlsText(present)}` : ''}. Máy đếm tô rơi qua cảm biến để đối chiếu.</p>
    <FormField label="Số tô đã lấy ra" required error={errors.count} hint="Nhập 0 nếu không lấy tô nào.">
      <Input value={values.count} inputMode="numeric" autoComplete="off" className="h-11 text-base sm:text-sm" onChange={event => setValues({ ...values, count: event.target.value })} />
    </FormField>
    {reason
      ? <p className="text-[13px]">Lý do ghi theo việc của phiếu: <strong className="font-medium">{reasonLabel(reason)}</strong>.</p>
      : <FormField label="Lý do" required error={errors.reason}>
        <NativeSelect value={values.reason} className="h-11 text-base sm:text-sm" onChange={event => setValues({ ...values, reason: event.target.value as MaintenanceReason })}>
          <option value="">Chọn lý do…</option>
          {REASON_OPTIONS.map(option => <option key={option.value} value={option.value}>{option.label}</option>)}
        </NativeSelect>
      </FormField>}
    <FormField label="Ghi chú (không bắt buộc)" error={errors.note} hint={`Tối đa ${NOTE_MAX} ký tự.`}>
      <Textarea value={values.note} rows={2} onChange={event => setValues({ ...values, note: event.target.value })} />
    </FormField>
  </FormDialog>
}

function LoadDialog({ title, free, lines, close, send }: { title: string; free?: number; lines?: readonly RestockLine[]; close: () => void; send: CloseSend }) {
  const [rows, setRows] = useState<LoadRow[]>(() => lines?.length
    ? lines.map(line => ({ lineId: line.id, label: line.productName ?? '', batchId: '', quantity: String(Math.max(0, (line.plannedQuantity ?? 0) - (line.loadedQuantity ?? 0))), planned: line.plannedQuantity }))
    : [{ label: 'Tô đã nạp', batchId: '', quantity: '0' }])
  const [errors, setErrors] = useState<Record<string, string>>({})
  const change = (index: number, patch: Partial<LoadRow>) => setRows(rows.map((row, at) => at === index ? { ...row, ...patch } : row))
  return <FormDialog title={title} submitLabel="Đóng ngăn trên" close={close} onFieldErrors={setErrors} onSubmit={async () => {
    const problems = validateLoads(rows, free)
    setErrors(problems)
    if (Object.keys(problems).length) throw new ApiError(400, problems.total ?? 'Kiểm tra lại các ô được đánh dấu.', problems)
    await send({ kind: 'load', rows })
  }}>
    <p className="text-[13px] text-muted-foreground">Máy đóng cổng trên. Ghi số tô đã xếp vào theo lô{free !== undefined ? `; ngăn còn ${bowlsText(free)} chỗ trống` : ''}. Nhập 0 nếu chưa nạp tô nào.</p>
    {errors.total && <p role="alert" className="text-[13px] text-destructive">{errors.total}</p>}
    {rows.map((row, index) => <LoadRowFields key={row.lineId ?? index} row={row} index={index} productId={lines?.[index]?.productId ?? ''} errors={errors} change={patch => change(index, patch)} />)}
  </FormDialog>
}

function LoadRowFields({ row, index, productId, errors, change }: { row: LoadRow; index: number; productId: string; errors: Record<string, string>; change: (patch: Partial<LoadRow>) => void }) {
  const batches = useBatchOptions(productId)
  return <fieldset className="grid gap-2 rounded-lg border px-3 py-2.5">
    <legend className="px-1 text-[13px] font-medium">{row.label}{row.planned !== undefined ? ` · kế hoạch ${bowlsText(row.planned)}` : ''}</legend>
    <FormField label="Lô" required error={errors[`batch.${index}`]}>
      <NativeSelect value={row.batchId} className="h-11 text-base sm:text-sm" onChange={event => change({ batchId: event.target.value })}>
        <option value="">Chọn lô…</option>
        {batches.map(option => <option key={option.value} value={option.value}>{option.label}</option>)}
      </NativeSelect>
    </FormField>
    <FormField label="Số tô đã nạp" required error={errors[`quantity.${index}`]}>
      <Input value={row.quantity} inputMode="numeric" autoComplete="off" className="h-11 text-base sm:text-sm" onChange={event => change({ quantity: event.target.value })} />
    </FormField>
  </fieldset>
}

const JAM_CHOICES: readonly { value: JamOutcome; label: string; help: string }[] = [
  { value: 'HANDED', label: 'Giao tay cho khách', help: 'Khách còn ở máy: đơn hoàn tất (Đã giao tay), không cần hoàn tiền, phản ánh của đơn tự đóng.' },
  { value: 'REMOVED', label: 'Bỏ đi', help: 'Tô bị hỏng hoặc khách đã đi: tô ghi Đã rút, đơn chờ hoàn tiền.' },
  { value: 'NONE', label: 'Không lấy tô nào', help: 'Chỉ đóng cổng dưới.' },
]

function JamDialog({ title, machineId, close, send }: { title: string; machineId: string; close: () => void; send: CloseSend }) {
  const [values, setValues] = useState<{ outcome: JamOutcome | ''; orderId: string; note: string }>({ outcome: '', orderId: '', note: '' })
  const [errors, setErrors] = useState<Record<string, string>>({})
  const failed = useApi(signal => ordersApi.list({ machineId, status: 'DISPENSE_FAILED', page: 0, size: 20 }, signal), `stuck-orders|${machineId}`)
  const orders = failed.data?.content ?? []
  return <FormDialog title={title} submitLabel="Đóng ngăn dưới" close={close} onFieldErrors={setErrors} onSubmit={async () => {
    const problems = validateJam(values)
    setErrors(problems)
    if (Object.keys(problems).length) throw new ApiError(400, 'Kiểm tra lại các ô được đánh dấu.', problems)
    await send({ kind: 'jam', values })
  }}>
    <p className="text-[13px] text-muted-foreground">Máy đóng cổng dưới. Chọn đã làm gì với tô bị kẹt.</p>
    <fieldset className="grid gap-2 text-[14px]" aria-invalid={!!errors.outcome || undefined}>
      <legend className="mb-1 font-medium">Tô bị kẹt <span aria-hidden="true">*</span></legend>
      {JAM_CHOICES.map(choice => <label key={choice.value} className="flex items-start gap-2">
        <input type="radio" name="jam-outcome" value={choice.value} checked={values.outcome === choice.value} className="mt-1 size-4 accent-primary"
          onChange={() => setValues({ ...values, outcome: choice.value })} />
        <span><span className="font-medium">{choice.label}</span><span className="block text-[12px] text-muted-foreground">{choice.help}</span></span>
      </label>)}
      {errors.outcome && <span role="alert" className="text-[13px] text-destructive">{errors.outcome}</span>}
    </fieldset>
    {values.outcome === 'HANDED' && <FormField label="Đơn của khách" required error={errors.orderId}
      hint={failed.loading && !failed.data ? 'Đang tải đơn nhả hàng thất bại của máy…' : orders.length ? 'Đơn nhả hàng thất bại của máy này. Đối chiếu mã đơn trên màn hình khách.' : 'Máy không có đơn nhả hàng thất bại nào.'}>
      <NativeSelect value={values.orderId} className="h-11 text-base sm:text-sm" onChange={event => setValues({ ...values, orderId: event.target.value })}>
        <option value="">Chọn đơn…</option>
        {orders.map(order => <option key={order.id} value={order.id}>{order.orderCode} · {formatMoney(order.totalAmount ?? 0)} · {formatDateTime(order.createdAt)}</option>)}
      </NativeSelect>
    </FormField>}
    <FormField label="Ghi chú (không bắt buộc)" error={errors.note} hint={`Tối đa ${NOTE_MAX} ký tự.`}>
      <Textarea value={values.note} rows={2} onChange={event => setValues({ ...values, note: event.target.value })} />
    </FormField>
  </FormDialog>
}

/** Toast after a gate command was accepted by the server. */
export function gateSentToast(command: MaintenanceCommand, machineCode?: string) {
  toast.success(`Đã gửi lệnh “${GATE_LABELS[command.operation as GateOperation] ?? command.operation}”`, {
    description: `${machineCode ? `Máy ${machineCode} · ` : ''}${command.slotCode ? `ngăn ${command.slotCode}` : ''}. Chờ máy báo xong.`,
  })
}
