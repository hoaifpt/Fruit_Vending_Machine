// Đợt 4 (ĐX-5): the "Điều khiển ngăn", six buttons per column (Mở/Đóng ngăn dưới, Mở/Đóng ngăn trên, Mở/Đóng tất cả)
// and what the person says when closing. Replaces the pre-V33 operations (REMOVE_ITEM, EMPTY_COLUMN + CLOSE_COLUMN,
// OPEN_REFILL / CLOSE_REFILL): stock no longer follows the kind of command, it follows the numbers given at the close.
// - Fill: Mở ngăn trên → put bowls in → Đóng ngăn trên, with the bowls loaded per batch (restock line).
// - Out (expired, damaged, empty the column): Mở tất cả → take bowls out → Đóng tất cả, with the count and the reason;
//   the bowls taken are written REMOVED from the head of the column.
// - Stuck bowl of a paid order: Mở ngăn dưới → take it → Đóng ngăn dưới, then "Giao tay cho khách" (pick the failed
//   order: bowl SOLD, order COMPLETED "Đã giao tay") or "Bỏ đi" (bowl REMOVED, the order waits for its refund).
// No command closes a gate by itself; while a gate of the machine is open it does not sell and the work order cannot be
// checked out. Closing is always allowed (safety). Pure and unit-tested (tests/slot-control.test.mjs).
import { ApiError } from '../api/client.ts'
import { maintenanceCommandsApi } from '../api/resources.ts'
import type { GateCommandBody, GateOperation, InventorySummary, MaintenanceCommand, MaintenanceReason, Slot } from '../api/resources.ts'
import type { Attempts } from './maintenance-commands.ts'
import { NOTE_MAX, REASON_LABELS, describeMaintenanceError } from './maintenance-commands.ts'

export const GATE_OPERATIONS = ['OPEN_LOWER', 'CLOSE_LOWER', 'OPEN_UPPER', 'CLOSE_UPPER', 'OPEN_ALL', 'CLOSE_ALL'] as const satisfies readonly GateOperation[]
export type Gate = 'LOWER' | 'UPPER' | 'ALL'
export const GATE_OF: Readonly<Record<GateOperation, Gate>> = {
  OPEN_LOWER: 'LOWER', CLOSE_LOWER: 'LOWER', OPEN_UPPER: 'UPPER', CLOSE_UPPER: 'UPPER', OPEN_ALL: 'ALL', CLOSE_ALL: 'ALL',
}
export const isOpening = (operation: GateOperation) => operation.startsWith('OPEN_')
export const isGateOperation = (operation: string | undefined): operation is GateOperation => (GATE_OPERATIONS as readonly string[]).includes(operation ?? '')

export const GATE_LABELS: Readonly<Record<GateOperation, string>> = {
  OPEN_LOWER: 'Mở ngăn dưới', CLOSE_LOWER: 'Đóng ngăn dưới', OPEN_UPPER: 'Mở ngăn trên', CLOSE_UPPER: 'Đóng ngăn trên', OPEN_ALL: 'Mở tất cả', CLOSE_ALL: 'Đóng tất cả',
}
/** What each pair is for, shown next to the buttons. */
export const GATE_PURPOSE: Readonly<Record<Gate, string>> = {
  LOWER: 'Gỡ tô bị kẹt khi máy không nhả cho khách đã trả tiền.',
  UPPER: 'Nạp tô mới vào ngăn từ phía trên.',
  ALL: 'Lấy tô ra: hết hạn, hỏng hoặc xả cả cột.',
}

// ---- gates of a column

export interface GateState { lower: boolean; upper: boolean }
/** Gates as the slot reports them; a backend before V33 sends columnOpen (both) and refillGateOpen (upper). */
export function gatesOf(slot: Pick<Slot, 'lowerOpen' | 'upperOpen' | 'columnOpen' | 'refillGateOpen'> | undefined): GateState {
  if (!slot) return { lower: false, upper: false }
  const column = !!slot.columnOpen
  return { lower: slot.lowerOpen ?? column, upper: slot.upperOpen ?? (column || !!slot.refillGateOpen) }
}
export const anyOpen = (gates: GateState) => gates.lower || gates.upper
export function gateStateText(gates: GateState): string {
  if (gates.lower && gates.upper) return 'Cả hai cổng đang mở.'
  if (gates.lower) return 'Cổng dưới đang mở.'
  if (gates.upper) return 'Cổng trên đang mở.'
  return 'Hai cổng đang đóng.'
}
/** Columns of the machine with an open gate, e.g. ["A (dưới)", "B (trên, dưới)"]. */
export function openGateList(slots: readonly Slot[] | undefined): string[] {
  return (slots ?? []).flatMap(slot => {
    const gates = gatesOf(slot)
    const parts = [gates.upper ? 'trên' : '', gates.lower ? 'dưới' : ''].filter(Boolean)
    return parts.length ? [`${slot.slotCode ?? '?'} (${parts.join(', ')})`] : []
  })
}
export const MACHINE_GATES_OPEN = 'Máy đang có cổng mở: máy không bán và phiếu chưa check-out được cho tới khi đóng hết cổng.'

/** ĐX-8: a gate left open longer than this notifies the worker and the admins ("Cổng mở quá 15 phút"). */
export const GATE_OPEN_LIMIT_MS = 15 * 60_000
export function gateOpenTooLong(slot: Pick<Slot, 'gateOpenedAt'> & Parameters<typeof gatesOf>[0], now: number): boolean {
  return anyOpen(gatesOf(slot)) && !!slot?.gateOpenedAt && now - Date.parse(slot.gateOpenedAt) >= GATE_OPEN_LIMIT_MS
}

// ---- the buttons

/** The pair of buttons each task of a work order needs (Đợt 4: shown inside the task). */
export const TASK_PAIRS: Readonly<Record<string, readonly Gate[]>> = {
  REMOVE_EXPIRED: ['ALL'], REMOVE_DAMAGED: ['ALL'], EMPTY_COLUMN: ['ALL'], REMOVE_JAMMED: ['LOWER'], GATE_SERVICE: ['UPPER', 'ALL', 'LOWER'],
}
export const pairsOfTask = (type: string | undefined): readonly Gate[] => TASK_PAIRS[type ?? ''] ?? ['UPPER', 'ALL', 'LOWER']

export interface ButtonState { blocked?: string; /** The close of an open gate: the next step. */ next?: boolean }
type Summary = Pick<InventorySummary, 'occupiedCount' | 'reservedCount' | 'remainingCapacity'> | undefined
/**
 * Whether one button can be pressed now, and why not. Opening needs that gate closed and no bowl held for an unfinished
 * order (the machine would drop it); "Mở tất cả" also needs a bowl to take out. A close is never blocked: it is how a
 * gate is made safe, even when the server already thinks it is closed.
 */
export function buttonState(operation: GateOperation, gates: GateState, summary: Summary): ButtonState {
  const gate = GATE_OF[operation]
  const open = gate === 'LOWER' ? gates.lower : gate === 'UPPER' ? gates.upper : gates.lower && gates.upper
  if (!isOpening(operation)) return { next: gate === 'ALL' ? gates.lower && gates.upper : open }
  if (open) return { blocked: gate === 'ALL' ? 'Cả hai cổng đã mở.' : `Cổng ${gate === 'LOWER' ? 'dưới' : 'trên'} đã mở.` }
  if ((summary?.reservedCount ?? 0) > 0) return { blocked: `Ngăn có ${summary!.reservedCount} tô đang giữ cho đơn chưa xong. Chờ đơn kết thúc rồi mở.` }
  if (gate === 'ALL' && summary && (summary.occupiedCount ?? 0) === 0) return { blocked: 'Ngăn đang trống, không có tô nào để lấy ra.' }
  if (gate === 'UPPER' && summary && summary.remainingCapacity === 0) return { blocked: 'Ngăn đã đầy, không còn chỗ nạp.' }
  return {}
}

// ---- what is asked when closing

export type CloseKind = 'jam' | 'load' | 'remove'
export const closeKindOf = (operation: GateOperation): CloseKind | null =>
  operation === 'CLOSE_LOWER' ? 'jam' : operation === 'CLOSE_UPPER' ? 'load' : operation === 'CLOSE_ALL' ? 'remove' : null

const COUNT = /^\d{1,3}$/
const parseCount = (raw: string): number | null => (COUNT.test(raw.trim()) ? Number(raw.trim()) : null)
export const bowlsText = (count: number) => `${count} tô`

export interface RemoveValues { count: string; reason: MaintenanceReason | ''; note: string }
/** "Đóng tất cả": how many bowls came out (0 to what the column holds) and why (required once one came out). */
export function validateRemove(values: RemoveValues, present: number | undefined): Record<string, string> {
  const errors: Record<string, string> = {}
  const count = parseCount(values.count)
  if (count === null) errors.count = 'Nhập số tô đã lấy ra (0 nếu không lấy tô nào).'
  else if (present !== undefined && count > present) errors.count = `Ngăn chỉ có ${bowlsText(present)}.`
  if (count && !values.reason) errors.reason = 'Chọn lý do lấy tô ra.'
  const note = values.note.trim()
  if (count && values.reason === 'OTHER' && !note) errors.note = 'Ghi rõ lý do khác.'
  if (note.length > NOTE_MAX) errors.note = `Tối đa ${NOTE_MAX} ký tự.`
  return errors
}

export interface LoadRow { lineId?: string; label: string; batchId: string; quantity: string; planned?: number }
/** "Đóng ngăn trên": bowls put in per row (batch required once a bowl was put in), all of it within the free room. */
export function validateLoads(rows: readonly LoadRow[], free: number | undefined): Record<string, string> {
  const errors: Record<string, string> = {}
  let total = 0
  rows.forEach((row, index) => {
    const quantity = parseCount(row.quantity)
    if (quantity === null) errors[`quantity.${index}`] = 'Nhập số tô đã nạp (0 nếu chưa nạp).'
    else {
      total += quantity
      if (quantity > 0 && !row.batchId) errors[`batch.${index}`] = 'Chọn lô của các tô đã nạp.'
    }
  })
  if (free !== undefined && total > free) errors.total = `Ngăn chỉ còn ${bowlsText(free)} chỗ trống, đã nhập ${bowlsText(total)}.`
  return errors
}

export type JamOutcome = 'HANDED' | 'REMOVED' | 'NONE'
export interface JamValues { outcome: JamOutcome | ''; orderId: string; note: string }
/** "Đóng ngăn dưới": the stuck bowl was handed to the customer of a failed order, thrown away, or none was taken. */
export function validateJam(values: JamValues): Record<string, string> {
  const errors: Record<string, string> = {}
  if (!values.outcome) errors.outcome = 'Chọn đã làm gì với tô bị kẹt.'
  if (values.outcome === 'HANDED' && !values.orderId) errors.orderId = 'Chọn đơn của khách đã nhận tô.'
  if (values.note.trim().length > NOTE_MAX) errors.note = `Tối đa ${NOTE_MAX} ký tự.`
  return errors
}

export interface GateContext { workOrderId?: string; taskId?: string; reason?: MaintenanceReason }
export type CloseValues = { kind: 'remove'; values: RemoveValues } | { kind: 'load'; rows: readonly LoadRow[] } | { kind: 'jam'; values: JamValues }

/** Body of one gate command: only the fields of the Đợt 0 contract; a close carries at most one record of what was done. */
export function gateCommandBody(operation: GateOperation, context: GateContext, close?: CloseValues): GateCommandBody {
  const body: GateCommandBody = { operation, workOrderId: context.workOrderId ?? '' }
  if (context.taskId) body.taskId = context.taskId
  if (!close) return body
  if (close.kind === 'remove') {
    const count = parseCount(close.values.count) ?? 0
    const note = close.values.note.trim()
    if (count > 0) body.removed = { count, reason: (context.reason ?? close.values.reason) as MaintenanceReason, ...(note ? { note } : {}) }
    else if (note) body.note = note
  } else if (close.kind === 'load') {
    const loads = close.rows.flatMap(row => {
      const quantity = parseCount(row.quantity) ?? 0
      return quantity > 0 ? [{ ...(row.lineId ? { lineId: row.lineId } : {}), batchId: row.batchId, quantity }] : []
    })
    if (loads.length) body.loads = loads
  } else {
    const note = close.values.note.trim()
    if (close.values.outcome === 'HANDED') body.handedToCustomer = { orderId: close.values.orderId }
    else if (close.values.outcome === 'REMOVED') body.removed = { count: 1, reason: 'DISPENSE_FAILED', ...(note ? { note } : {}) }
    if (note && close.values.outcome !== 'REMOVED') body.note = note
  }
  return body
}

/** Sends one button press: the click's Idempotency-Key from `attempts` (kept when retrying a network failure), errors in Vietnamese. */
export async function sendGateCommand(attempts: Attempts, machineId: string, slotId: string, body: GateCommandBody): Promise<MaintenanceCommand> {
  if (!body.workOrderId) throw new ApiError(400, 'Lệnh chưa đủ thông tin.', { workOrderId: 'Chọn phiếu bạn đang thực hiện cho máy này.' })
  const signature = JSON.stringify([machineId, slotId, body])
  try {
    const command = await maintenanceCommandsApi.gate(machineId, slotId, body, attempts.keyFor(signature))
    attempts.settle(signature)
    return command
  } catch (error) {
    attempts.settle(signature, error)
    throw describeMaintenanceError(error)
  }
}

/** What a finished close recorded, for the history line. */
export function closeRecordText(command: Pick<MaintenanceCommand, 'removed' | 'loads' | 'handedToCustomer'>): string {
  if (command.handedToCustomer) return `giao tay cho khách đơn ${command.handedToCustomer.orderCode ?? ''}`.trim()
  const parts: string[] = []
  if (command.removed?.count) parts.push(`lấy ra ${bowlsText(command.removed.count)} (${(REASON_LABELS[command.removed.reason] ?? command.removed.reason).toLowerCase()})`)
  const loaded = (command.loads ?? []).reduce((sum, load) => sum + load.quantity, 0)
  if (loaded) parts.push(`nạp ${bowlsText(loaded)}${(command.loads ?? []).some(load => load.batchCode) ? ` lô ${[...new Set((command.loads ?? []).map(load => load.batchCode).filter(Boolean))].join(', ')}` : ''}`)
  return parts.join(', ')
}
