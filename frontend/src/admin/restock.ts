// Rules of screen O4 "Thực hiện phiếu nạp hàng" (FE 7.2) that do not need React, unit-tested in tests/restock.test.mjs.
// API: api-contract/api.yaml, backend #68 (docs/restock.md): GET /work-orders/{id}/restock (lines with their loads,
// linked maintenance commands, bowls removed by reason), POST .../restock-lines/{lineId}/loads (RESTOCK_EXECUTE, work
// order IN_PROGRESS), old bowls taken out by maintenance commands carrying workOrderId (REMOVE_ITEM / EMPTY_COLUMN, refill
// gate closed), refill gates opened and closed per column (OPEN_REFILL / CLOSE_REFILL), then POST /complete with a
// result note and a reason for every line loaded ≠ planned (all gates closed). The step shown is always derived from server
// data (work order, lines, slots' refillGateOpen, the machine's running command), so a reload resumes at the right step.
// Quantities follow the load rules of FE 4.3 (inventory-load.ts). Nothing is ever deleted.
import { ApiError } from '../api/client.ts'
import type {
  InventorySummary, LineVariance, LinkedMaintenanceCommand, MaintenanceOperation, RestockLine, RestockLineInput, Slot, SlotSuggestion,
  UpdateRestockLineBody, WorkOrder, WorkOrderTaskInput,
} from '../api/resources.ts'
import { ValidationError, errorCode, listFieldOf, restockCapacityText } from './form-error.ts'
import type { LoadRoom } from './inventory-load.ts'
import { LOAD_MAX_PER_REQUEST, QUANTITY_INVALID, fitConflictText, loadMax, parseBoxCount, quantityProblem } from './inventory-load.ts'
import type { FitConflict } from './inventory-load.ts'
import { REASON_LABELS } from './maintenance-commands.ts'
import { TICKETS_PATH, TICKET_LIMITS, evidenceText, hasRestockLines, headNotReadyText } from './tickets.ts'
import { taskErrorText } from './work-order-tasks.ts'

const count = new Intl.NumberFormat('vi-VN')
const n = (value: number) => count.format(value)
/** Plain-language count of bowls: "3 hộp". */
export const bowls = (value: number) => `${n(value)} hộp`

// ---- steps

// Đợt 4 (luồng staff): check-in → the six buttons of the planned columns, pressed freely → "Sang bước tiếp theo" (every
// gate closed) → the bowls loaded per line, from the batch the Admin set → plan against result and check-out.
export const RESTOCK_STEPS = ['start', 'operate', 'count', 'reconcile'] as const
export type RestockStepKey = typeof RESTOCK_STEPS[number]
/** `done`: the work order is DONE or CANCELLED, only the summary is shown. */
export type RestockStep = RestockStepKey | 'done'

export const STEP_LABELS: Readonly<Record<RestockStepKey, string>> = {
  start: 'Check-in', operate: 'Thao tác ngăn', count: 'Nhập số hộp đã nạp', reconcile: 'Đối chiếu, check-out',
}
/** Steps the person may move between while the work order is IN_PROGRESS. */
export const WORK_STEPS: readonly RestockStepKey[] = ['operate', 'count', 'reconcile']

/**
 * N4 (manual test 2): one line on the restock plan and its progress. Nothing loaded yet is not a variance: the lines
 * that differ from the plan are only named once boxes went in or the work order is closed.
 */
export function restockSummaryText(summary: { lines?: number; plannedTotal?: number; loadedTotal?: number; varianceLines?: number } | undefined, closed: boolean): string {
  if (!summary?.lines) return 'Phiếu chưa có dòng nạp (ngăn, sản phẩm, số hộp): chưa check-in được cho tới khi quản trị viên lập kế hoạch.'
  const loaded = summary.loadedTotal ?? 0
  const plan = `Phiếu nạp ${summary.lines} dòng, kế hoạch ${summary.plannedTotal ?? 0} hộp`
  if (!loaded && !closed) return `${plan}, chưa nạp hộp nào.`
  return `${plan}, đã nạp ${loaded} hộp${summary.varianceLines ? `, ${summary.varianceLines} dòng lệch kế hoạch` : ''}.`
}

export function restockPath(ticketId: string): string {
  return `${TICKETS_PATH}/${encodeURIComponent(ticketId)}/restock`
}
export { hasRestockLines }

export interface StepInput {
  status: WorkOrder['status']
  lines: readonly Pick<RestockLine, 'plannedQuantity' | 'loadedQuantity'>[]
  /** Columns of the machine with a gate open. */
  gatesOpen: number
  /** The machine's unfinished maintenance command, if any (only its operation matters). */
  running?: { operation?: MaintenanceOperation | string }
  /** #91: columns of the machine open for emptying (EMPTY_COLUMN done, CLOSE_COLUMN not yet): the work stays on "Thao tác ngăn". */
  columnsOpen?: number
}

const loadedOf = (line: Pick<RestockLine, 'loadedQuantity'>) => line.loadedQuantity ?? 0
const plannedOf = (line: Pick<RestockLine, 'plannedQuantity'>) => line.plannedQuantity ?? 0

/**
 * Step to resume at, from server data only:
 * DONE / CANCELLED → done; not IN_PROGRESS → start;
 * a command running or a gate open → operate (the buttons are where the work is);
 * all gates closed: something loaded → reconcile, nothing loaded yet → operate.
 */
export function restockStep(input: StepInput): RestockStep {
  if (input.status === 'DONE' || input.status === 'CANCELLED') return 'done'
  if (input.status !== 'IN_PROGRESS') return 'start'
  if (input.running || input.gatesOpen > 0 || (input.columnsOpen ?? 0) > 0) return 'operate'
  return input.lines.some(line => loadedOf(line) > 0) ? 'reconcile' : 'operate'
}

/**
 * What is shown: the person's choice among the work steps while the work order is IN_PROGRESS, otherwise the derived
 * step. Typing the counts and the check-out come only once every gate is closed.
 */
export function shownStep(derived: RestockStep, chosen: RestockStepKey | null, gatesOpen = 0): RestockStep {
  if (!chosen || derived === 'done' || derived === 'start' || !WORK_STEPS.includes(chosen)) return derived
  if (chosen !== 'operate' && gatesOpen > 0) return 'operate'
  return chosen
}

/** Bowls typed for one line at "Nhập số tô đã nạp": a whole number 0..1000. A blank is 0 only where `blankLoadAllowed`. */
export function typedLoad(raw: string): number | null {
  const text = raw.trim()
  if (!text) return 0
  return /^\d{1,4}$/.test(text) && Number(text) <= LOAD_MAX_PER_REQUEST ? Number(text) : null
}
/**
 * A line's count may stay blank when bowls were already recorded for it (nothing more to add) or while its removal task
 * is open (the field is locked). Any other line needs a number, 0 included, so a forgotten line is not saved as 0.
 */
export function blankLoadAllowed(line: Parameters<typeof removalTaskText>[0] & Pick<RestockLine, 'loadedQuantity'>): boolean {
  return (line.loadedQuantity ?? 0) > 0 || !!removalTaskText(line)?.open
}
export const LOAD_REQUIRED = 'Nhập số hộp đã nạp. Không nạp hộp nào thì nhập 0.'
/** "Lô B-0412 · HSD 14/12" or why there is none. */
export function lineBatchText(line: Pick<RestockLine, 'batchCode' | 'batchChosen' | 'batchShort'>): string {
  if (!line.batchCode) return 'Chưa có lô còn hạn cho sản phẩm này: nhờ quản trị viên chọn lô.'
  // BE #164 (L6): the batch has fewer bowls left than the line still needs.
  const short = line.batchShort ? ' · lô này không còn đủ hộp cho số cần nạp: chọn lô khác hoặc giảm số nạp' : ''
  return `Lô ${line.batchCode}${line.batchChosen === false ? ' (hệ thống chọn)' : ''}${short}`
}

/** Position for the progress bar: 1-based, and how many steps are behind. `done` counts as after the last step. */
export function stepProgress(step: RestockStep): { index: number; total: number; label: string } {
  const total = RESTOCK_STEPS.length
  if (step === 'done') return { index: total, total, label: 'Đã xong' }
  return { index: RESTOCK_STEPS.indexOf(step) + 1, total, label: STEP_LABELS[step] }
}

/** State of each step in the progress bar relative to the shown one. */
export function stepState(step: RestockStepKey, shown: RestockStep): 'done' | 'current' | 'todo' {
  if (shown === 'done') return 'done'
  const at = RESTOCK_STEPS.indexOf(shown), index = RESTOCK_STEPS.indexOf(step)
  return index < at ? 'done' : index === at ? 'current' : 'todo'
}

// ---- old bowls of a column (from its inventory summary)

export interface ColumnState {
  /** Bowls physically there. */
  present: number
  /** Expired (status or date) or failed to dispense: must come out before selling again. */
  toRemove: number
  /** Held for an order: the column cannot be emptied now. */
  reserved: number
  headBlocked: boolean
}
export function columnState(summary: Pick<InventorySummary, 'occupiedCount' | 'availableCount' | 'expiredCount' | 'reservedCount' | 'headStatus' | 'headExpired'> | undefined): ColumnState | undefined {
  if (!summary) return undefined
  const present = summary.occupiedCount ?? 0
  const reserved = summary.reservedCount ?? 0
  const failed = Math.max(0, present - (summary.availableCount ?? 0) - (summary.expiredCount ?? 0) - reserved)
  const headBlocked = summary.headStatus === 'EXPIRED' || summary.headStatus === 'DISPENSE_FAILED' || !!summary.headExpired
  return { present, toRemove: (summary.expiredCount ?? 0) + failed, reserved, headBlocked }
}
/** One sentence about the old bowls of a column for step 2. */
export function columnText(state: ColumnState | undefined): string {
  if (!state) return 'Đang đọc số hộp trong ngăn…'
  if (!state.present) return 'Ngăn đang trống, không có hộp cũ cần rút.'
  const parts = [`Đang có ${bowls(state.present)}`]
  parts.push(state.toRemove ? `${bowls(state.toRemove)} hết hạn hoặc nhả lỗi cần rút` : 'không có hộp hết hạn')
  if (state.headBlocked) parts.push('hộp ở đáy ngăn đang chặn bán')
  if (state.reserved) parts.push(`${bowls(state.reserved)} đang giữ cho đơn (chờ đơn xong mới rút được)`)
  return `${parts.join(', ')}.`
}

/** Bowls removed by the linked maintenance commands, in words: "Đã rút 3 hộp (Hộp hết hạn: 2, Hộp dập, hỏng: 1)". */
export function removedText(removedByReason: Record<string, number> | undefined): string {
  const entries = Object.entries(removedByReason ?? {}).filter(([, value]) => value > 0)
  if (!entries.length) return 'Chưa rút hộp nào trong phiếu này.'
  const total = entries.reduce((sum, [, value]) => sum + value, 0)
  return `Đã rút ${bowls(total)} trong phiếu này (${entries.map(([reason, value]) => `${REASON_LABELS[reason as keyof typeof REASON_LABELS] ?? reason}: ${n(value)}`).join(', ')}).`
}

/**
 * Product a suggestion loads (issue #110): `suggestedProduct` (the current one, or the last one an empty column held),
 * else `currentProduct` for an older backend; undefined when the column never held one.
 */
export const suggestedProductOf = (slot: Pick<SlotSuggestion, 'suggestedProduct' | 'currentProduct'>) => slot.suggestedProduct ?? slot.currentProduct ?? undefined

/** A suggestion of GET /machines/{id}/restock-suggestions in words, for planning. */
export function suggestionText(slot: Pick<SlotSuggestion, 'slotCode' | 'currentProduct' | 'suggestedProduct' | 'suggestedAction' | 'suggestedLoadQuantity' | 'expiredCount' | 'dispenseFailedCount' | 'expiringTodayCount'>): string {
  const what = `Ngăn ${slot.slotCode} · ${suggestedProductOf(slot)?.name ?? 'chưa rõ sản phẩm'}`
  const quantity = bowls(slot.suggestedLoadQuantity ?? 0)
  if (slot.suggestedAction === 'EMPTY_THEN_LOAD') {
    const old = (slot.expiredCount ?? 0) + (slot.dispenseFailedCount ?? 0) + (slot.expiringTodayCount ?? 0)
    return `${what}: xả ngăn${old ? ` (${bowls(old)} hết hạn, sắp hết hạn hoặc nhả lỗi)` : ''} rồi nạp ${quantity}`
  }
  if (slot.suggestedAction === 'LOAD') return `${what}: nạp thêm ${quantity}`
  return `${what}: không cần nạp`
}

// ---- loading per line

/** Bowls still to load for the plan (never negative). */
export const leftToLoad = (line: Pick<RestockLine, 'plannedQuantity' | 'loadedQuantity'>) => Math.max(plannedOf(line) - loadedOf(line), 0)

/**
 * Count pre-filled for a line: what is left of the plan, capped by what fits now (slot free places, batch left,
 * 1000 per request; see loadMax). '' when nothing is left or nothing fits.
 */
export function defaultQuantity(line: Pick<RestockLine, 'plannedQuantity' | 'loadedQuantity'>, room: LoadRoom): string {
  const value = Math.min(leftToLoad(line), loadMax(room).max)
  return value > 0 ? String(value) : ''
}

/** Problem of a line's count as typed (same wording and limits as the load sheet of FE 4.3); '' when fine. */
export function lineQuantityProblem(raw: string, room: LoadRoom, required = false): string {
  return quantityProblem(raw, room, required)
}

/**
 * Body of POST .../restock-lines/{lineId}/loads: { batchId, quantity } and acknowledgeExpiryInversion only when the
 * person confirmed loading a batch that expires before bowls already in the column.
 */
export function lineLoadBody(batchId: string, raw: string, room: LoadRoom = {}, acknowledge = false) {
  const errors: Record<string, string> = {}
  if (!batchId) errors.batchId = 'Chọn lô hàng để nạp.'
  const problem = quantityProblem(raw, room, true)
  if (problem) errors.quantity = problem
  const quantity = parseBoxCount(raw)
  if (quantity === undefined || quantity < 1 || quantity > LOAD_MAX_PER_REQUEST) errors.quantity ||= QUANTITY_INVALID
  if (Object.keys(errors).length) throw new ValidationError(errors)
  return acknowledge ? { batchId, quantity: quantity!, acknowledgeExpiryInversion: true } : { batchId, quantity: quantity! }
}

// ---- reconciliation and completion

export interface ReconcileRow {
  lineId: string; slotCode: string; productName: string; planned: number; loaded: number; difference: number; text: string
  /** Reason already stored on the line (varianceReason), if any. */
  savedReason: string | null
}
export interface Reconciliation { rows: ReconcileRow[]; planned: number; loaded: number; difference: number; varianceLines: number }

/** "Khớp", "Thiếu 2 hộp" or "Thừa 1 hộp": the difference in words (not by colour only). */
export function differenceText(difference: number): string {
  if (difference === 0) return 'Khớp kế hoạch'
  return difference < 0 ? `Thiếu ${n(-difference)} hộp` : `Thừa ${n(difference)} hộp`
}

/** Plan against result per line and in total; a line whose loaded ≠ planned needs a reason (rule of POST /complete). */
export function reconcile(lines: readonly RestockLine[]): Reconciliation {
  const rows = lines.map(line => {
    const planned = plannedOf(line), loaded = loadedOf(line), difference = loaded - planned
    return { lineId: line.id ?? '', slotCode: line.slotCode ?? '', productName: line.productName ?? '', planned, loaded, difference, text: differenceText(difference), savedReason: line.varianceReason?.trim() || null }
  })
  const sum = (pick: (row: ReconcileRow) => number) => rows.reduce((total, row) => total + pick(row), 0)
  return { rows, planned: sum(row => row.planned), loaded: sum(row => row.loaded), difference: sum(row => row.difference), varianceLines: rows.filter(row => row.difference !== 0).length }
}

export const VARIANCE_REQUIRED = 'Dòng này nạp khác kế hoạch: ghi lý do (ví dụ “Lô mới chỉ còn 4 hộp”).'
export const RESULT_REQUIRED = 'Ghi kết quả nạp hàng (bắt buộc), ví dụ “Đã xả B, nạp đủ A”.'
export const varianceField = (lineId: string) => `variance-${lineId}`

/**
 * Body of the check-out (POST /check-out, V33) for a restock: resultNote (required) and lineVariances for every line loaded ≠ planned whose
 * reason was typed now; a differing line without a typed or stored reason is a field error. Typed reasons of matching
 * lines are not sent.
 */
/** What the restock check-out sends besides its photos (POST /check-out, V33). */
export interface RestockCheckOutBody { resultNote: string; lineVariances?: LineVariance[] }
export function restockCompleteBody(note: string, rows: readonly ReconcileRow[], reasons: Readonly<Record<string, string>>): { body?: RestockCheckOutBody; errors?: Record<string, string> } {
  const errors: Record<string, string> = {}
  const text = note.trim()
  if (!text) errors.resultNote = RESULT_REQUIRED
  else if (text.length > TICKET_LIMITS.note) errors.resultNote = `Tối đa ${TICKET_LIMITS.note} ký tự.`
  const lineVariances: LineVariance[] = []
  for (const row of rows) {
    if (row.difference === 0) continue
    const reason = (reasons[row.lineId] ?? '').trim()
    if (reason.length > 500) errors[varianceField(row.lineId)] = 'Tối đa 500 ký tự.'
    else if (reason) lineVariances.push({ lineId: row.lineId, reason })
    else if (!row.savedReason) errors[varianceField(row.lineId)] = VARIANCE_REQUIRED
  }
  if (Object.keys(errors).length) return { errors }
  return { body: lineVariances.length ? { resultNote: text, lineVariances } : { resultNote: text } }
}

// ---- errors

export const RESTOCK_STALE = 'Phiếu không còn ở trạng thái đang thực hiện (có thể đã hoàn tất hoặc bị hủy ở nơi khác). Trang đã tải lại; xem trạng thái mới nhất.'
export const RESTOCK_NOT_ASSIGNEE = 'Phiếu này không còn giao cho bạn (hoặc tài khoản thiếu quyền nạp hàng) nên bạn không thực hiện bước này được. Hãy hỏi quản trị viên.'

/**
 * A failed load of a line: field errors for the batch and the count (capacity, batch quantity with the FE 4.3 wording;
 * `refresh` when the figures must be read again), `inversion` when the batch expires before bowls already in the column
 * (the person may confirm and load anyway), `stale` when the work order is no longer IN_PROGRESS or no longer theirs.
 */
export function describeLineLoadError(error: unknown, quantity: number | undefined, room: LoadRoom): { error: unknown; refresh: boolean; stale?: boolean; inversion?: string; conflict?: FitConflict; removalTaskId?: string } {
  if (!(error instanceof ApiError)) return { error, refresh: false }
  const code = errorCode(error)
  const batch = room.batchCode ? `Lô ${room.batchCode}` : 'Lô đã chọn'
  if (error.status === 409) {
    if (code === 'BATCH_QUANTITY_EXCEEDED') {
      const left = typeof error.params?.remaining === 'number' ? error.params.remaining : undefined
      const count = bowls(quantity ?? 0)
      const text = left === undefined ? `${batch} không còn đủ hộp cho ${count}. Giảm số hộp, hoặc nhờ quản trị viên nhập thêm lô.`
        : left <= 0 ? `${batch} đã nạp hết, không còn hộp nào. Nhờ quản trị viên nhập thêm lô.`
        : `${batch} chỉ còn nạp được ${bowls(left)}, bạn nhập ${count}. Giảm xuống ${bowls(left)}, hoặc nhờ quản trị viên nhập thêm lô.`
      return { error: new ValidationError({ quantity: text }), refresh: true, conflict: { kind: 'batch', quantity: quantity ?? 0 } }
    }
    if (code === 'SLOT_CAPACITY_EXCEEDED') {
      const conflict: FitConflict = { kind: 'slot', quantity: quantity ?? 0 }
      return { error: new ValidationError({ quantity: fitConflictText(conflict, room, 'pending') }), refresh: true, conflict }
    }
    if (code === 'EXPIRY_INVERSION') return { error: error, refresh: false, inversion: `${batch} hết hạn sớm hơn các hộp đang có trong ngăn: hộp mới sẽ nằm trên và bán sau chúng, có thể hết hạn trong ngăn. Chọn lô khác, hoặc xác nhận vẫn nạp.` }
    if (code === 'BATCH_PRODUCT_MISMATCH') return { error: new ValidationError({ batchId: 'Lô đã chọn không phải sản phẩm của dòng này. Chọn lô đúng sản phẩm.' }), refresh: false }
    if (code === 'BATCH_EXPIRED') return { error: new ValidationError({ batchId: `${batch} đã hoặc sắp hết hạn (trong 5 phút) nên không nạp được. Chọn lô khác còn hạn.` }), refresh: true }
    if (code === 'REMOVAL_RESULT_REQUIRED') return { error: new ApiError(409, removalRequiredText(room.slotCode)), refresh: true, removalTaskId: error.fieldErrors.taskId || undefined }
    if (code === 'SLOT_INACTIVE') return { error: new ApiError(409, `Ngăn ${room.slotCode ?? ''} đang ngừng hoạt động nên không nạp được. Nhờ quản trị viên bật ngăn rồi thử lại.`), refresh: true }
    if (code === 'WORK_ORDER_NOT_IN_PROGRESS' || code === 'INVALID_WORK_ORDER_TRANSITION') return { error: new ApiError(409, RESTOCK_STALE), refresh: true, stale: true }
    return { error: new ApiError(409, 'Máy chủ từ chối lần nạp này vì dữ liệu vừa thay đổi. Số liệu đã được tải lại; kiểm tra rồi nạp lại.'), refresh: true }
  }
  if (error.status === 404 || error.status === 403) return { error: new ApiError(error.status, RESTOCK_NOT_ASSIGNEE), refresh: false, stale: true }
  if (error.status === 400 && (error.fieldErrors.quantity || error.fieldErrors.batchId)) {
    return { error: new ValidationError({ ...(error.fieldErrors.quantity ? { quantity: QUANTITY_INVALID } : {}), ...(error.fieldErrors.batchId ? { batchId: 'Lô đã chọn không hợp lệ. Chọn lại lô.' } : {}) }), refresh: false }
  }
  return { error, refresh: false }
}

/**
 * A failed completion: field errors on the result or the lines, known blockers explained, 409/404 reload the screen.
 * `sent` is the `lineVariances` of the body that failed: a 400 on `lineVariances[i].reason` (also as the backend's
 * path `complete.request.lineVariances[i].reason`) lands under the reason of that line.
 */
export function describeCompleteError(error: unknown, rows: readonly ReconcileRow[], sent: readonly Pick<LineVariance, 'lineId'>[] = []): { error: unknown; stale: boolean } {
  if (!(error instanceof ApiError)) return { error, stale: false }
  const code = errorCode(error)
  if (error.status === 400) {
    const fields: Record<string, string> = {}
    for (const [key, message] of Object.entries(error.fieldErrors)) {
      if (key === 'resultNote') fields.resultNote = /size|max|2000/i.test(message) ? `Tối đa ${TICKET_LIMITS.note} ký tự.` : RESULT_REQUIRED
      const item = listFieldOf(key)
      const lineId = item?.list === 'lineVariances' ? sent[item.index]?.lineId : undefined
      if (lineId && rows.some(row => row.lineId === lineId)) fields[varianceField(lineId)] = /size|max|500/i.test(message) ? 'Tối đa 500 ký tự.' : VARIANCE_REQUIRED
    }
    if (Object.keys(fields).length) return { error: new ValidationError(fields), stale: false }
  }
  if (code === 'RESTOCK_VARIANCE_REASON_REQUIRED') {
    return { error: new ValidationError(Object.fromEntries(rows.filter(row => row.difference !== 0 && !row.savedReason).map(row => [varianceField(row.lineId), VARIANCE_REQUIRED]))), stale: false }
  }
  if (code === 'REFILL_GATE_OPEN' || code === 'COLUMN_OPEN') return { error: new ApiError(409, 'Còn ngăn đang mở cổng. Quay lại bước “Thao tác ngăn”, đóng hết cổng rồi check-out.'), stale: true }
  if (code === 'TASKS_INCOMPLETE') return { error: new ApiError(409, taskErrorText('TASKS_INCOMPLETE')), stale: true }
  if (code === 'EVIDENCE_INCOMPLETE') return { error: new ApiError(409, evidenceText(error)), stale: false }
  if (code === 'HEAD_NOT_READY') return { error: new ApiError(409, headNotReadyText(error, 'Còn ngăn chưa có hộp ở vị trí bán. Quay lại bước “Thao tác ngăn”, đóng ngăn dưới trước, nạp hàng nếu cần rồi bấm “Đóng tất cả”: hộp tự nằm ở vị trí bán, rồi hoàn tất.')), stale: true }
  if (code === 'MACHINE_COMMAND_IN_PROGRESS') return { error: new ApiError(409, 'Còn lệnh bảo trì chưa xong hoặc chờ đối soát. Chờ lệnh xong (hoặc đối soát ở thẻ Bảo trì của máy) rồi hoàn tất.'), stale: true }
  if (error.status === 409) return { error: new ApiError(409, RESTOCK_STALE), stale: true }
  if (error.status === 404 || error.status === 403) return { error: new ApiError(error.status, RESTOCK_NOT_ASSIGNEE), stale: true }
  return { error, stale: false }
}

// ---- refill gates and linked maintenance commands

/** Columns whose upper (refill) gate is open alone: upperOpen without lowerOpen. */
export function openGates<T extends Pick<Slot, 'upperOpen' | 'lowerOpen'>>(slots: readonly T[] | undefined): T[] {
  return (slots ?? []).filter(slot => !!slot.upperOpen && !slot.lowerOpen)
}
/** The newest maintenance command of this work order that needs attention: it failed, or waits for a reconciliation. */
export function linkedAttention<T extends Pick<LinkedMaintenanceCommand, 'status' | 'createdAt'>>(commands: readonly T[] | undefined): T | undefined {
  const newest = [...(commands ?? [])].sort((a, b) => (b.createdAt ?? '').localeCompare(a.createdAt ?? ''))[0]
  return newest && (newest.status === 'FAILED' || newest.status === 'NEEDS_RECONCILIATION') ? newest : undefined
}

// ---- planning lines (RESTOCK_PLAN, only while nothing was loaded against a line)

export const PLAN_LINE_MAX = 1000
/** `emptyColumn` ('true' or ''): L7 / BE #146, empty the column in this work order (EMPTY_COLUMN task) and plan up to its capacity. */
/** `batchId`: the batch chosen in "Tạo phiếu" when the first expiring one has too few boxes; '' lets the server choose (FEFO). */
export interface LineValues { slotId: string; productId: string; plannedQuantity: string; emptyColumn: string; batchId: string; [key: string]: string }
export const NEW_LINE: LineValues = { slotId: '', productId: '', plannedQuantity: '', emptyColumn: '', batchId: '' }
/** Label and help of the "Xả cả cột" choice of a restock line. */
export const EMPTY_COLUMN_LABEL = 'Xả cả cột trước khi nạp'
export const EMPTY_COLUMN_HINT = 'Thêm việc “Xả cả cột” cho ngăn này vào phiếu: nhân viên lấy hết hộp đang có ra rồi nạp, nên số hộp dự kiến được tới sức chứa của ngăn.'

/**
 * #130: how many bowls a line may plan. A column emptied in the work order (its removal task OPEN or DONE) may take up
 * to its capacity; any other column only its free space now. `freeSpace` is undefined when the limit is the capacity.
 */
export interface PlanLimit { capacity?: number; freeSpace?: number }
export function planLimitOf(line: Pick<RestockLine, 'slotStock' | 'removalTask'>): PlanLimit {
  const stock = line.slotStock
  if (!stock) return {}
  const emptied = !!line.removalTask && line.removalTask.status !== 'SKIPPED'
  return { capacity: stock.capacity, freeSpace: emptied ? undefined : Number(stock.freeSpace) }
}
/** Hint under "Số hộp dự kiến". */
export function planLimitText(limit: PlanLimit): string | undefined {
  if (limit.capacity === undefined) return undefined
  if (limit.freeSpace === undefined || limit.freeSpace >= limit.capacity) return `Tối đa ${bowls(limit.capacity)} (sức chứa ngăn).`
  return `Tối đa ${bowls(limit.freeSpace)} (chỗ trống hiện có; ngăn chứa được ${bowls(limit.capacity)}). Ngăn được xả trong phiếu thì nạp được tới sức chứa.`
}

/** Client checks of a planned line: slot, product, 1..capacity, and 1..free space when the column is not emptied (the server checks again). */
export function validateLine(values: LineValues, capacity?: number, freeSpace?: number): Record<string, string> {
  const errors: Record<string, string> = {}
  if (!values.slotId) errors.slotId = 'Chọn ngăn.'
  if (!values.productId) errors.productId = 'Chọn sản phẩm.'
  const quantity = parseBoxCount(values.plannedQuantity)
  const max = Math.min(capacity ?? PLAN_LINE_MAX, PLAN_LINE_MAX)
  if (quantity === undefined || quantity < 1) errors.plannedQuantity = QUANTITY_INVALID
  else if (quantity > max) errors.plannedQuantity = `Tối đa ${bowls(max)} (sức chứa của ngăn).`
  else if (freeSpace !== undefined && quantity > freeSpace) {
    errors.plannedQuantity = freeSpace > 0
      ? `Ngăn chỉ còn ${bowls(freeSpace)} chỗ trống. Giảm số hộp, hoặc xả ngăn trong phiếu này để nạp tới sức chứa.`
      : 'Ngăn đã đầy. Xả ngăn trong phiếu này để nạp lại, hoặc bỏ dòng.'
  }
  return errors
}

// ---- #130: the removal task of a column to empty before loading

/** 409 REMOVAL_RESULT_REQUIRED: the column still has a removal task without its result. */
export const removalRequiredText = (slotCode?: string) =>
  `${slotCode ? `Ngăn ${slotCode}` : 'Ngăn này'} còn việc xả ngăn chưa ghi kết quả. Lấy hết hộp ra, đóng cổng, ghi số hộp đã lấy ra ở mục “Việc theo cột” rồi mới nạp.`
const REMOVAL_TYPE_TEXT: Readonly<Record<string, string>> = { EMPTY_COLUMN: 'Xả ngăn', REMOVE_EXPIRED: 'Bỏ hộp hết hạn', REMOVE_DAMAGED: 'Bỏ hộp hỏng' }
/** One line on the removal task of a restock line, or undefined when the column has none. */
export function removalTaskText(line: Pick<RestockLine, 'removalTask'>): { text: string; open: boolean } | undefined {
  const task = line.removalTask
  if (!task) return undefined
  const what = REMOVAL_TYPE_TEXT[task.type ?? ''] ?? 'Lấy hộp ra'
  if (task.status === 'OPEN') {
    const count = typeof task.expectedCount === 'number' ? ` (hệ thống ghi nhận ${task.expectedCount} hộp trong ngăn)` : ''
    return { text: `${what} trước khi nạp: chưa xong${count}. Ghi kết quả việc này rồi mới nạp được.`, open: true }
  }
  if (task.status === 'DONE') return { text: `${what} trước khi nạp: đã xong.`, open: false }
  return { text: `${what} trước khi nạp: đã bỏ qua, chỉ nạp được vào chỗ trống.`, open: false }
}
/** A count above the free space of the column: the server would refuse it (409 SLOT_CAPACITY_EXCEEDED). */
export const loadOverFreeText = (slotCode: string | undefined, free: number) => free > 0
  ? `${slotCode ? `Ngăn ${slotCode}` : 'Ngăn'} chỉ còn ${bowls(free)} chỗ trống: nhập tối đa ${free}. Nếu thực tế ngăn còn chỗ, kiểm tra lại số hộp đã ghi khi xả ngăn.`
  : `${slotCode ? `Ngăn ${slotCode}` : 'Ngăn'} đã đầy theo hệ thống nên không nạp thêm được. Nếu thực tế ngăn còn chỗ, kiểm tra lại số hộp đã ghi khi xả ngăn.`
/** Bowls a line can still take right now: the free space of its column (undefined when not known). */
export const freeSpaceOf = (line: Pick<RestockLine, 'slotStock'>) => (line.slotStock ? Number(line.slotStock.freeSpace) : undefined)
/** Body of POST .../restock-lines. */
export function lineInputBody(values: LineValues): RestockLineInput {
  const body: RestockLineInput = { slotId: values.slotId, productId: values.productId, plannedQuantity: parseBoxCount(values.plannedQuantity) ?? 0 }
  if (values.emptyColumn === 'true') body.emptyColumn = true
  if (values.batchId) body.batchId = values.batchId
  return body
}
/** Body of PATCH .../restock-lines/{lineId}: only what changed; undefined when nothing did. */
export function updateLineBody(line: Pick<RestockLine, 'plannedQuantity' | 'productId'>, values: Pick<LineValues, 'plannedQuantity' | 'productId' | 'emptyColumn'>): UpdateRestockLineBody | undefined {
  const body: UpdateRestockLineBody = {}
  if (values.emptyColumn === 'true') body.emptyColumn = true
  const quantity = parseBoxCount(values.plannedQuantity)
  if (quantity !== undefined && quantity !== line.plannedQuantity) body.plannedQuantity = quantity
  if (values.productId && values.productId !== line.productId) body.productId = values.productId
  return Object.keys(body).length ? body : undefined
}

const PLAN_CONFLICTS: Readonly<Record<string, string>> = {
  LINE_ALREADY_LOADED: 'Dòng này đã có hộp được nạp nên không sửa hay bỏ được nữa. Ghi chênh lệch ở bước Đối chiếu.',
  DUPLICATE_LINE: 'Ngăn này đã có dòng cho sản phẩm đó. Sửa số hộp của dòng đang có thay vì thêm dòng mới.',
  SLOT_INACTIVE: 'Ngăn đang ngừng hoạt động nên không lập kế hoạch nạp được. Bật ngăn trước.',
  PRODUCT_INACTIVE: 'Sản phẩm đang ngừng bán nên không nạp được. Chọn sản phẩm khác.',
  INVALID_WORK_ORDER_TRANSITION: 'Phiếu đã hoàn tất hoặc đã hủy nên không đổi kế hoạch được nữa.',
  TASK_DUPLICATE: 'Ngăn này đã có việc “Xả cả cột” trong phiếu. Bỏ chọn “Xả cả cột trước khi nạp” rồi lưu lại.',
}
/** Backend #193, one product per column: the form can be put right on the spot, so nothing is reloaded. */
const ONE_PRODUCT = new Set(['SLOT_HOLDS_ANOTHER_PRODUCT', 'SLOT_PLANNED_FOR_ANOTHER_PRODUCT'])
/** Vietnamese text of a planning conflict code (also returned by POST /work-orders with restockLines). */
export function planConflictText(code: string | undefined, params?: Readonly<Record<string, unknown>>): string | undefined {
  if (!code) return undefined
  const slot = typeof params?.slotCode === 'string' && params.slotCode ? params.slotCode : 'này'
  if (code === 'SLOT_HOLDS_ANOTHER_PRODUCT') {
    const names = Array.isArray(params?.products) ? params.products.filter(name => typeof name === 'string').join(', ') : ''
    return `Ngăn ${slot} đang còn hộp ${names || 'của sản phẩm khác'}, mà mỗi ngăn chỉ chứa một loại. Chọn đúng sản phẩm đang có, hoặc chọn “${EMPTY_COLUMN_LABEL}”.`
  }
  if (code === 'SLOT_PLANNED_FOR_ANOTHER_PRODUCT') {
    const name = typeof params?.product === 'string' ? params.product : ''
    return `Phiếu này đã có dòng nạp ${name || 'sản phẩm khác'} cho ngăn ${slot}, mà mỗi ngăn chỉ chứa một loại. Sửa hoặc bỏ dòng đó trước.`
  }
  return PLAN_CONFLICTS[code]
}

/**
 * Lines typed in "Tạo phiếu" for a RESTOCK planned by hand (slots without stock have no known product, so the
 * suggestions skip them): every row filled, 1..capacity, a slot at most once (it holds one product), at least one row.
 * Returns the body lines, or the problem of the first bad row (1-based) in Vietnamese.
 */
export function manualRestockLines(rows: readonly LineValues[], capacityOf: (slotId: string) => number | undefined): { lines?: RestockLineInput[]; error?: string } {
  if (!rows.length) return { error: 'Thêm ít nhất một dòng nạp (ngăn, sản phẩm, số hộp).' }
  const productOf = new Map<string, string>()
  for (const [index, row] of rows.entries()) {
    const problems = validateLine(row, capacityOf(row.slotId))
    const first = problems.slotId ?? problems.productId ?? problems.plannedQuantity
    if (first) return { error: `Dòng ${index + 1}: ${first}` }
    const planned = productOf.get(row.slotId)
    if (planned) return { error: `Dòng ${index + 1}: ${planConflictText(planned === row.productId ? 'DUPLICATE_LINE' : 'SLOT_PLANNED_FOR_ANOTHER_PRODUCT')}` }
    productOf.set(row.slotId, row.productId)
  }
  return { lines: rows.map(lineInputBody) }
}

/** A failed planning call in words; `stale` when the screen must reload. */
export function describePlanError(error: unknown): { error: unknown; stale: boolean } {
  if (!(error instanceof ApiError)) return { error, stale: false }
  const code = errorCode(error)
  if (error.status === 400) {
    // `addLine.input.plannedQuantity`, `updateLine.request.plannedQuantity` reach here as `plannedQuantity`.
    const fields: Record<string, string> = {}
    if (error.fieldErrors.slotId) fields.slotId = 'Ngăn đã chọn không hợp lệ. Chọn lại ngăn.'
    if (error.fieldErrors.productId) fields.productId = 'Sản phẩm đã chọn không hợp lệ. Chọn lại sản phẩm.'
    if (error.fieldErrors.plannedQuantity) fields.plannedQuantity = restockCapacityText(error.fieldErrors.plannedQuantity)
      ?? `Số hộp dự kiến phải là số nguyên từ 1 đến ${PLAN_LINE_MAX}, không vượt chỗ trống của ngăn (hoặc sức chứa nếu ngăn được xả trong phiếu này).`
    if (Object.keys(fields).length) return { error: new ValidationError(fields), stale: false }
  }
  if (error.status === 409) return { error: new ApiError(409, planConflictText(code, error.params) || 'Kế hoạch vừa thay đổi ở nơi khác. Trang đã tải lại; kiểm tra rồi thử lại.'), stale: !code || !ONE_PRODUCT.has(code) }
  if (error.status === 404) return { error: new ApiError(404, 'Không tìm thấy dòng hoặc phiếu này nữa. Trang đã tải lại.'), stale: true }
  return { error, stale: false }
}

// ---- ko 16/12/2026: is there a batch with enough boxes for a restock line, before the work order is made

export interface SupplyBatch { id: string; code: string; expiresAt?: string; remaining: number }
/**
 * The batch a line will load from and whether it covers the planned boxes. Usable batches: not expired, not stopped from
 * sale, boxes left in the warehouse, expiring after today (Vietnam day). The server's default (BE #110, #164) is the first
 * to expire that covers the line, else the first to expire; `chosenId` overrides it. `better` is another usable batch that
 * alone covers the line (when the chosen one does not); `today` is a batch with boxes left that is skipped because it
 * expires today, said when the line is short (20/12/2026: the form counted on such a batch and did not warn).
 */
export interface LineSupply { batch?: SupplyBatch; short: number; better?: SupplyBatch; today?: SupplyBatch }
/** First instant of the next Vietnam day (UTC+7, no DST). */
function vietnamDayEnd(now: number): number {
  const offset = 7 * 3_600_000, day = 86_400_000
  return (Math.floor((now + offset) / day) + 1) * day - offset
}
/** The batches a line may be loaded from, first to expire first (the choices of "Lô hàng"). */
export function supplyBatches(stock: readonly { batchId?: string; batchCode?: string; expiresAt?: string; expired?: boolean; saleBlocked?: boolean; remaining?: number }[]): SupplyBatch[] {
  return stock
    .filter(row => row.batchId && !row.expired && !row.saleBlocked && (row.remaining ?? 0) > 0)
    .map(row => ({ id: row.batchId!, code: row.batchCode ?? row.batchId!, expiresAt: row.expiresAt, remaining: row.remaining ?? 0 }))
    .sort((a, b) => (a.expiresAt ?? '').localeCompare(b.expiresAt ?? '') || a.code.localeCompare(b.code))
}
/** Expires before the Vietnam day ends: the server never picks it by itself; the planner still may. */
export function expiresToday(batch: Pick<SupplyBatch, 'expiresAt'>, now = Date.now()): boolean {
  return !!batch.expiresAt && Date.parse(batch.expiresAt) < vietnamDayEnd(now)
}
export function lineSupply(stock: readonly { batchId?: string; batchCode?: string; expiresAt?: string; expired?: boolean; saleBlocked?: boolean; remaining?: number }[], quantity: number | undefined, chosenId = '', now = Date.now()): LineSupply {
  const left = supplyBatches(stock)
  const endsToday = (row: SupplyBatch) => expiresToday(row, now)
  const usable = left.filter(row => !endsToday(row))
  const want = quantity ?? 0
  const batch = (chosenId && left.find(row => row.id === chosenId)) || usable.find(row => row.remaining >= want) || usable[0]
  const short = batch ? Math.max(0, want - batch.remaining) : want
  const better = short > 0 ? usable.find(row => row.id !== batch?.id && row.remaining >= want) : undefined
  const today = short > 0 ? left.find(row => endsToday(row) && row.id !== batch?.id) : undefined
  return { batch, short, better, ...(today ? { today } : {}) }
}

/** ko 19/12/2026: what "Theo gợi ý của hệ thống" fills into the new restock work order form (lines and expired-bowl tasks). */
export function suggestedPlan(slots: readonly SlotSuggestion[]): { lines: LineValues[]; tasks: WorkOrderTaskInput[] } {
  const planned = slots.filter(slot => slot.suggestedAction && slot.suggestedAction !== 'NONE' && suggestedProductOf(slot)?.id)
  return {
    lines: planned.map(slot => ({ ...NEW_LINE, slotId: slot.slotId ?? '', productId: suggestedProductOf(slot)?.id ?? '', plannedQuantity: String(slot.suggestedLoadQuantity ?? ''), emptyColumn: slot.suggestedAction === 'EMPTY_THEN_LOAD' ? 'true' : '' })),
    // A column emptied before loading needs no expired-bowl task (every bowl comes out).
    tasks: planned.filter(slot => slot.suggestedAction === 'LOAD' && (slot.expiredCount ?? 0) > 0).map(slot => ({ slotId: slot.slotId ?? '', type: 'REMOVE_EXPIRED' as WorkOrderTaskInput['type'] })),
  }
}

