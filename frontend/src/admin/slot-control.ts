// Đợt 4 (ĐX-5): the "Điều khiển ngăn", six buttons per column (Mở/Đóng ngăn dưới, Mở/Đóng ngăn trên, Mở/Đóng tất cả)
// and what the person says when closing. Replaces the pre-V33 operations (REMOVE_ITEM, EMPTY_COLUMN + CLOSE_COLUMN,
// OPEN_REFILL / CLOSE_REFILL): stock no longer follows the kind of command, it follows the numbers given at the close.
// - Fill: Mở ngăn trên → put bowls in → Đóng ngăn trên, with the bowls loaded per batch (restock line).
// - Out (expired, damaged, empty the column): Mở tất cả → take bowls out → Đóng tất cả, with the count and the reason;
//   the bowls taken are written REMOVED from the head of the column.
// - Stuck bowl of a paid order: Mở ngăn dưới → Đóng ngăn dưới, then "Bỏ hộp đi" (removedCount 1: bowl REMOVED) or "Đưa
//   lại vị trí bán" (removedCount 0, BE #168: bowl AVAILABLE again); the order waits for its refund either way.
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
  LOWER: 'Gỡ hộp bị kẹt khi máy không nhả cho khách đã trả tiền.',
  UPPER: 'Nạp hộp mới vào ngăn từ phía trên.',
  ALL: 'Lấy hộp ra: hết hạn, hỏng hoặc xả cả cột.',
}

// ---- gates of a column

export interface GateState { lower: boolean; upper: boolean }
/** Gates as the slot reports them (MachineSlotResponse.lowerOpen / upperOpen, #118). */
export function gatesOf(slot: Pick<Slot, 'lowerOpen' | 'upperOpen'> | undefined): GateState {
  return { lower: !!slot?.lowerOpen, upper: !!slot?.upperOpen }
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
/** Đợt 4 (luồng staff): every task shows all six buttons, in this order: trên, dưới, tất cả. */
export const ALL_PAIRS: readonly Gate[] = ['UPPER', 'LOWER', 'ALL']
export const pairsOfTask = (_type?: string): readonly Gate[] => ALL_PAIRS

export interface ButtonState { blocked?: string; /** The close of an open gate: the next step. */ next?: boolean }
type Summary = Pick<InventorySummary, 'occupiedCount' | 'reservedCount' | 'remainingCapacity'> | undefined
/**
 * Whether one button can be pressed now, and why not. Opening needs that gate closed and no bowl held for an unfinished
 * order (the machine would drop it). Đợt 4 (luồng staff): no limit on how often or in which order the buttons are pressed;
 * an empty or full column does not lock them. A close is never blocked: it is how a gate is made safe.
 */
export function buttonState(operation: GateOperation, gates: GateState, summary: Summary): ButtonState {
  const gate = GATE_OF[operation]
  const open = gate === 'LOWER' ? gates.lower : gate === 'UPPER' ? gates.upper : gates.lower && gates.upper
  if (!isOpening(operation)) return { next: gate === 'ALL' ? gates.lower && gates.upper : open }
  if (open) return { blocked: gate === 'ALL' ? 'Cả hai cổng đã mở.' : `Cổng ${gate === 'LOWER' ? 'dưới' : 'trên'} đã mở.` }
  if ((summary?.reservedCount ?? 0) > 0) return { blocked: `Ngăn có ${summary!.reservedCount} hộp đang giữ cho đơn chưa xong. Chờ đơn kết thúc rồi mở.` }
  return {}
}

/**
 * Issue #118: "Đưa hộp xuống vị trí bán" (FEED_ONE) is offered when the column holds bowls but none lies in the selling
 * position (headReady false, after the lower gate closed last), with every gate closed. The machine does not sell the
 * column until then; a REMOVE_JAMMED task finishes by itself once a bowl is in place (X3, decided 2026-12-15).
 */
export function canFeed(slot: Pick<Slot, 'headReady'> & Parameters<typeof gatesOf>[0], summary: Pick<InventorySummary, 'occupiedCount'> | undefined): boolean {
  const gates = gatesOf(slot)
  return slot?.headReady === false && !gates.lower && !gates.upper && (summary?.occupiedCount ?? 1) > 0
}
/**
 * X1 (decided 2026-12-15): gates of several columns may be open at once, so the page says which ones, at the top.
 * '' when every gate is closed.
 */
export function openGatesText(codes: readonly string[]): string {
  if (!codes.length) return ''
  return `Đang mở cổng: ngăn ${codes.join(', ')}. Máy không bán cho tới khi đóng hết cổng; đóng hết mới check-out được.`
}
/** Columns the check-out would refuse (409 HEAD_NOT_READY): every gate closed and no bowl in the selling position. */
export function headEmptySlots<T extends Pick<Slot, 'headReady' | 'lowerOpen' | 'upperOpen'>>(slots: readonly T[] | undefined): T[] {
  return (slots ?? []).filter(slot => canFeed(slot, undefined))
}
export const FEED_HINT = 'Ngăn còn hộp nhưng chưa có hộp ở vị trí bán: máy chưa bán được ngăn này. Mở ngăn rồi đóng ngăn dưới trước, nạp hàng nếu cần rồi bấm “Đóng tất cả”: hộp tự nằm ở vị trí bán.'

// ---- what is asked when closing

export type CloseKind = 'jam' | 'load' | 'remove'
export const closeKindOf = (operation: GateOperation): CloseKind | null =>
  operation === 'CLOSE_LOWER' ? 'jam' : operation === 'CLOSE_UPPER' ? 'load' : operation === 'CLOSE_ALL' ? 'remove' : null

const COUNT = /^\d{1,3}$/
const parseCount = (raw: string): number | null => (COUNT.test(raw.trim()) ? Number(raw.trim()) : null)
export const bowlsText = (count: number) => `${count} hộp`

export interface RemoveValues { count: string; reason: MaintenanceReason | ''; note: string }
/** "Đóng tất cả": how many bowls came out (0 to what the column holds) and why (required once one came out). */
export function validateRemove(values: RemoveValues, present: number | undefined): Record<string, string> {
  const errors: Record<string, string> = {}
  const count = parseCount(values.count)
  if (count === null) errors.count = 'Nhập số hộp đã lấy ra (0 nếu không lấy hộp nào).'
  else if (present !== undefined && count > present) errors.count = `Ngăn chỉ có ${bowlsText(present)}.`
  if (count && !values.reason) errors.reason = 'Chọn lý do lấy hộp ra.'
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
    if (quantity === null) errors[`quantity.${index}`] = 'Nhập số hộp đã nạp (0 nếu chưa nạp).'
    else {
      total += quantity
      if (quantity > 0 && !row.batchId) errors[`batch.${index}`] = 'Chọn lô của các hộp đã nạp.'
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
  if (!values.outcome) errors.outcome = 'Chọn đã làm gì với hộp bị kẹt.'
  if (values.outcome === 'HANDED' && !values.orderId) errors.orderId = 'Chọn đơn của khách đã nhận hộp.'
  if (values.note.trim().length > NOTE_MAX) errors.note = `Tối đa ${NOTE_MAX} ký tự.`
  return errors
}

export interface GateContext { workOrderId?: string; taskId?: string; reason?: MaintenanceReason }
export type CloseValues = { kind: 'remove'; values: RemoveValues } | { kind: 'load'; rows: readonly LoadRow[] } | { kind: 'jam'; values: JamValues }

/**
 * Body of one gate command: only the fields of CreateMaintenanceCommandRequest; a close carries at most one record of
 * what was done. Bowls taken out go as removedCount + reason with the note beside them (the backend's `removed` object
 * is CLOSE_LOWER only and has no note).
 */
export function gateCommandBody(operation: GateOperation, context: GateContext, close?: CloseValues): GateCommandBody {
  const body: GateCommandBody = { operation, workOrderId: context.workOrderId ?? '' }
  if (context.taskId) body.taskId = context.taskId
  if (!close) return body
  if (close.kind === 'remove') {
    const count = parseCount(close.values.count) ?? 0
    const note = close.values.note.trim()
    if (count > 0) Object.assign(body, { removedCount: count, reason: (context.reason ?? close.values.reason) as MaintenanceReason })
    if (note) body.note = note
  } else if (close.kind === 'load') {
    const loads = close.rows.flatMap(row => {
      const quantity = parseCount(row.quantity) ?? 0
      return quantity > 0 ? [{ ...(row.lineId ? { lineId: row.lineId } : {}), batchId: row.batchId, quantity }] : []
    })
    if (loads.length) body.loads = loads
  } else {
    const note = close.values.note.trim()
    if (close.values.outcome === 'HANDED') body.handedToCustomer = { orderId: close.values.orderId }
    else if (close.values.outcome === 'REMOVED') Object.assign(body, { removedCount: 1, reason: 'DISPENSE_FAILED' })
    // BE #168 (JAM-1): 0 puts the stuck bowl back for sale; without a count the gate only closes and the bowl stays stuck.
    else if (close.values.outcome === 'NONE') body.removedCount = 0
    if (note) body.note = note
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
    throw closeFieldErrors(describeMaintenanceError(error))
  }
}

/** The backend names the close fields removedCount / removed.count / removed.reason; the dialogs call them count and reason. */
const CLOSE_FIELDS: Readonly<Record<string, string>> = { removedCount: 'count', 'removed.count': 'count', 'removed.reason': 'reason', 'removed.note': 'note' }
function closeFieldErrors(error: unknown): unknown {
  if (!(error instanceof ApiError) || !error.fieldErrors || !Object.keys(error.fieldErrors).some(field => CLOSE_FIELDS[field])) return error
  const fields = Object.fromEntries(Object.entries(error.fieldErrors).map(([field, message]) => [CLOSE_FIELDS[field] ?? field, message]))
  return new ApiError(error.status, error.message, fields)
}

const CLOSES_OUT: readonly string[] = ['CLOSE_ALL', 'CLOSE_LOWER']
/** What a finished close recorded, for the history line (the backend gives removedCount, reason and handedToOrderId). */
export function closeRecordText(command: Pick<MaintenanceCommand, 'removed' | 'loads' | 'handedToCustomer' | 'operation' | 'removedCount' | 'handedToOrderId'>): string {
  if (command.handedToCustomer) return `giao tay cho khách đơn ${command.handedToCustomer.orderCode ?? ''}`.trim()
  if (command.handedToOrderId) return 'giao tay cho khách'
  const parts: string[] = []
  if (command.removed?.count) parts.push(`lấy ra ${bowlsText(command.removed.count)} (${(REASON_LABELS[command.removed.reason] ?? command.removed.reason).toLowerCase()})`)
  else if (command.removedCount && CLOSES_OUT.includes(command.operation ?? '')) parts.push(`lấy ra ${bowlsText(command.removedCount)}`)
  const loaded = (command.loads ?? []).reduce((sum, load) => sum + (load.quantity ?? 0), 0)
  if (loaded) parts.push(`nạp ${bowlsText(loaded)}${(command.loads ?? []).some(load => load.batchCode) ? ` lô ${[...new Set((command.loads ?? []).map(load => load.batchCode).filter(Boolean))].join(', ')}` : ''}`)
  return parts.join(', ')
}
