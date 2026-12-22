// Work order tasks (backend #93, docs/work-orders.md "Việc theo cột") and the column work of STAFF under a work order
// (#89). Pure and unit-tested (tests/work-order-tasks.test.mjs).
// - A work order lists exactly which job may be done on which column: REMOVE_EXPIRED, REMOVE_JAMMED, REMOVE_DAMAGED,
//   EMPTY_COLUMN, GATE_SERVICE. Every column command (but CLOSE_COLUMN of an open column and CLOSE_REFILL) and every bowl
//   taken out by hand must belong to an OPEN task of that column (409 OPERATION_NOT_IN_TASKS); the reason is the task's
//   (400 REASON_MISMATCH), REMOVE_DAMAGED needs a note (400 NOTE_REQUIRED).
// - A work order started before tasks existed (legacyColumnScope) keeps the #89 rule: no task needed, free reason.
// - The task list (GET /work-orders/{id}/tasks) says, computed now, which operations the command endpoint would accept for
//   each task (allowedOperations) or why none (blockedReason); the screens follow it and the backend checks again.
import { ApiError } from '../api/client.ts'
import type {
  InventoryItem, MaintenanceOperation, MaintenanceReason, RemoveInventoryBody, WorkOrder, WorkOrderTask, WorkOrderTaskInput, WorkOrderTaskStatus,
  WorkOrderTaskSummary, WorkOrderTaskType, WorkOrderType,
} from '../api/resources.ts'
import { errorCode } from './form-error.ts'

export const TASK_TYPES = ['REMOVE_EXPIRED', 'REMOVE_JAMMED', 'REMOVE_DAMAGED', 'EMPTY_COLUMN', 'GATE_SERVICE'] as const satisfies readonly WorkOrderTaskType[]
export const TASK_LIMIT = 20
/**
 * ko 19/12/2026: each kind of work order takes only its own column tasks. Restock: take the old (expired) bowls out
 * before loading; maintenance: gate check, empty the column (cleaning, repair); incident: jammed or damaged bowls.
 */
export const TASK_TYPES_BY_WORK_ORDER: Readonly<Record<string, readonly typeof TASK_TYPES[number][]>> = {
  RESTOCK: ['REMOVE_EXPIRED'], MAINTENANCE: ['GATE_SERVICE', 'EMPTY_COLUMN'], INCIDENT: ['REMOVE_JAMMED', 'REMOVE_DAMAGED'],
}
/** The column task types a work order of this type may hold (every type while the type is not chosen yet). */
export const taskTypesFor = (workOrderType: string | undefined): readonly typeof TASK_TYPES[number][] =>
  (workOrderType && TASK_TYPES_BY_WORK_ORDER[workOrderType]) || TASK_TYPES
export const TASK_TEXT_MAX = 500
/** The note of a bowl taken out by hand under a task (RemoveInventoryRequest.note). */
export const REMOVE_NOTE_MAX = 450

export const TASK_TYPE_LABELS: Readonly<Record<WorkOrderTaskType, string>> = {
  REMOVE_EXPIRED: 'Rút hộp hết hạn',
  REMOVE_JAMMED: 'Rút hộp kẹt (nhả hàng thất bại)',
  REMOVE_DAMAGED: 'Rút hộp hỏng',
  EMPTY_COLUMN: 'Xả cả cột',
  GATE_SERVICE: 'Kiểm tra cổng nạp',
  // #118, #124: types the backend creates (restock, plan templates) or kept from older work orders.
  REFILL: 'Nạp hộp', REMOVE: 'Lấy hộp ra', CLEAR_JAM: 'Gỡ hộp kẹt',
}
/** What the task allows, for the Admin choosing it and the Staff doing it. */
export const TASK_TYPE_HELP: Readonly<Record<WorkOrderTaskType, string>> = {
  REMOVE_EXPIRED: 'Dùng 6 nút cổng để lấy hộp hết hạn ra, đóng hết cổng, bấm “Nhập số hộp đã lấy ra” rồi đối chiếu với số hệ thống ghi nhận.',
  REMOVE_JAMMED: 'Dùng 6 nút cổng để gỡ hộp kẹt; khi “Đóng ngăn dưới” chọn Bỏ hộp đi hoặc Đưa lại vị trí bán. Tự xong khi ngăn hết hộp kẹt.',
  REMOVE_DAMAGED: 'Bấm “Mở tất cả”, lấy hết hộp trong ngăn ra kiểm tra, cho hộp còn tốt vào lại, đóng hết cổng rồi nhập số hộp hỏng đã bỏ đi.',
  EMPTY_COLUMN: 'Dùng 6 nút cổng để lấy hết hộp, đóng hết cổng, bấm “Nhập số hộp đã lấy ra” rồi đối chiếu.',
  GATE_SERVICE: 'Dùng 6 nút cổng để kiểm tra, không đổi tồn kho. Đóng hết cổng rồi bấm “Đánh dấu xong”.',
  REFILL: 'Mở ngăn trên, xếp hộp vào, rồi đóng ngăn trên và ghi số hộp đã nạp theo lô.',
  REMOVE: 'Mở ngăn (dưới hoặc tất cả) để lấy hộp ra, đóng lại rồi ghi số hộp đã lấy ra.',
  CLEAR_JAM: 'Mở ngăn dưới để gỡ hộp kẹt; khi đóng chọn Bỏ hộp đi hoặc Đưa lại vị trí bán.'
}
export const taskTypeLabel = (type: string | undefined) => TASK_TYPE_LABELS[type as WorkOrderTaskType] ?? type ?? '—'

export const TASK_STATUS_LABELS: Readonly<Record<WorkOrderTaskStatus, string>> = { OPEN: 'Đang mở', DONE: 'Đã xong', SKIPPED: 'Bỏ qua' }
export const taskStatusLabel = (status: string | undefined) => TASK_STATUS_LABELS[status as WorkOrderTaskStatus] ?? status ?? '—'

/** blockedReason of a task in words (why no button works right now). */
const BLOCKED: Readonly<Record<string, string>> = {
  TASK_CLOSED: 'Việc đã xong hoặc đã bỏ qua.',
  WORK_ORDER_NOT_IN_PROGRESS: 'Phiếu chưa ở trạng thái đang thực hiện.',
  MACHINE_NOT_IN_MAINTENANCE: 'Máy chưa ở trạng thái Bảo trì.',
  MACHINE_OFFLINE: 'Máy đang mất kết nối.',
  MACHINE_COMMAND_IN_PROGRESS: 'Máy đang chạy một lệnh khác.',
  GATES_OPEN: 'Một ngăn khác của máy đang mở cổng dưới. Đóng cổng đó trước rồi mở ngăn này.',
  FIRMWARE_UNSUPPORTED: 'Phần mềm trên máy chưa hỗ trợ lệnh này. Nhờ Quản trị viên cập nhật phần mềm máy, trong lúc chờ thao tác trực tiếp tại máy.',
  COLUMN_OPEN: 'Một cột của máy đang mở để xả: chỉ đóng cột được.',
  REFILL_GATE_OPEN: 'Cổng nạp của ngăn đang mở: đóng cổng nạp trước.',
  SLOT_HAS_RESERVED_ITEM: 'Ngăn có hộp đang giữ cho một đơn chưa xong.',
  SLOT_EMPTY: 'Ngăn đang trống.',
  HEAD_NOT_IN_SCOPE: 'Hộp ở đáy ngăn không thuộc việc này nên không rút bằng lệnh được (cần xả cột hoặc rút tay).',
  INSPECTION_REQUIRED: 'Kiểm tra cả ngăn và ghi số hộp hỏng cần bỏ trước khi mở cổng.',
}
export function blockedText(code: string | null | undefined): string {
  if (!code) return ''
  return BLOCKED[code] ?? `Máy chủ báo ${code}.`
}

/**
 * The reason the backend records for a task (and accepts when sent): REMOVE_EXPIRED → EXPIRED, REMOVE_JAMMED →
 * DISPENSE_FAILED, REMOVE_DAMAGED → DAMAGED, EMPTY_COLUMN → RESTOCK in a RESTOCK work order, else INSPECTION.
 * GATE_SERVICE takes nothing out.
 */
export function taskReason(type: WorkOrderTaskType | undefined, workOrderType: WorkOrderType | undefined): MaintenanceReason | undefined {
  switch (type) {
    case 'REMOVE_EXPIRED': return 'EXPIRED'
    case 'REMOVE_JAMMED': return 'DISPENSE_FAILED'
    case 'REMOVE_DAMAGED': return 'DAMAGED'
    case 'EMPTY_COLUMN': return workOrderType === 'RESTOCK' ? 'RESTOCK' : 'INSPECTION'
    default: return undefined
  }
}

/** The tasks of one column, OPEN first, then in the list order. */
export function tasksOfSlot(tasks: readonly WorkOrderTask[] | undefined, slotId: string | undefined): WorkOrderTask[] {
  const mine = (tasks ?? []).filter(task => task.slotId === slotId)
  return [...mine.filter(task => task.status === 'OPEN'), ...mine.filter(task => task.status !== 'OPEN')]
}

export const isLegacy = (workOrder: Pick<WorkOrder, 'legacyColumnScope'> | undefined) => !!workOrder?.legacyColumnScope

/** Operations always allowed under a work order, without a task (safety): CLOSE_COLUMN of an open column, CLOSE_REFILL. */
export const SAFETY_OPERATIONS: readonly MaintenanceOperation[] = ['CLOSE_COLUMN', 'CLOSE_REFILL', 'CLOSE_LOWER', 'CLOSE_UPPER', 'CLOSE_ALL']
/**
 * Đợt 4 (ĐX-5): a gate button fits a task that allows its pre-V33 counterpart (a backend still listing the old names):
 * "Mở tất cả" empties the column or takes bowls from its head, "Mở ngăn dưới" takes the stuck head out, "Mở ngăn trên"
 * opens the refill gate. Every close is a safety operation (a gate can always be closed).
 */
export const GATE_AS_LEGACY: Partial<Record<MaintenanceOperation, readonly MaintenanceOperation[]>> = {
  OPEN_ALL: ['EMPTY_COLUMN', 'REMOVE_ITEM'], OPEN_LOWER: ['REMOVE_ITEM'], OPEN_UPPER: ['OPEN_REFILL'],
}

/** How a column command would be sent under the work order: allowed or not (why), with which task and reason. */
export interface CommandScope {
  allowed: boolean
  /** Why it is not allowed (a sentence with the next step). */
  blocked?: string
  task?: WorkOrderTask
  /** The reason to send: the task's; undefined when the Staff chooses it (legacy) or none is needed. */
  reason?: MaintenanceReason
  /** The Staff picks the reason (work order without tasks). */
  chooseReason: boolean
  /** A REMOVE_DAMAGED task: the note is required. */
  noteRequired: boolean
}

/** ko, 19/12/2026 (replaces X7): a column with an OPEN task of the work order gets all 6 gate buttons, whatever the task. */
export const GATE_OPEN_OPERATIONS: readonly MaintenanceOperation[] = ['OPEN_LOWER', 'OPEN_UPPER', 'OPEN_ALL']

/**
 * Scope of `operation` on `slotId` under the work order. Legacy work orders allow everything (free reason). Otherwise
 * CLOSE_COLUMN / CLOSE_REFILL are always allowed, OPEN_REFILL also on a RESTOCK work order (its lines allow it), any gate of
 * a column with a restock line (`restockLine`; `headEmpty`: OPEN_UPPER also while no bowl lies in the selling position, FLOW-4a; ko, 19/12/2026: loading gets all 6 buttons too, BE #168 accepts it), and every
 * other operation needs an OPEN task of the column that lists it in allowedOperations right now. When several fit, the
 * first is used (REMOVE_EXPIRED / REMOVE_JAMMED before REMOVE_DAMAGED: the list order of the backend).
 */
export function commandScope(workOrder: Pick<WorkOrder, 'type' | 'legacyColumnScope'> | undefined, tasks: readonly WorkOrderTask[] | undefined,
  slotId: string | undefined, operation: MaintenanceOperation, restockLine = false, headEmpty = false): CommandScope {
  const base = { chooseReason: false, noteRequired: false }
  if (!workOrder) return { ...base, allowed: false, blocked: 'Chưa chọn phiếu.' }
  const removal = operation === 'REMOVE_ITEM' || operation === 'EMPTY_COLUMN' || operation === 'OPEN_ALL' || operation === 'OPEN_LOWER'
  if (isLegacy(workOrder)) return { ...base, allowed: true, chooseReason: removal }
  // A close is always allowed; it still belongs to the task that lists it now (the jammed bowl asked at "Đóng ngăn dưới").
  if (SAFETY_OPERATIONS.includes(operation)) {
    const task = tasksOfSlot(tasks, slotId).find(candidate => candidate.status === 'OPEN' && candidate.allowedOperations?.includes(operation as never))
    return task ? { ...base, allowed: true, task } : { ...base, allowed: true }
  }
  const open = tasksOfSlot(tasks, slotId).filter(task => task.status === 'OPEN')
  const names = [operation, ...(GATE_AS_LEGACY[operation] ?? [])]
  const fit = open.filter(task => names.some(name => task.allowedOperations?.includes(name as never)))
  // ko, 19/12/2026: every work order with column tasks opens any gate of a column that has an OPEN task (the 6 buttons),
  // under the task that lists the gate, else the column's first task (non-damaged first). Replaces X7 (jam: lower only).
  const gate = GATE_OPEN_OPERATIONS.includes(operation) ? open : []
  const preferred = fit.find(task => task.type !== 'REMOVE_DAMAGED') ?? fit[0] ?? gate.find(task => task.type !== 'REMOVE_DAMAGED') ?? gate[0]
  if (preferred) {
    const reason = taskReason(preferred.type, workOrder.type)
    return { ...base, allowed: true, task: preferred, reason: removal ? reason : undefined, noteRequired: preferred.type === 'REMOVE_DAMAGED' }
  }
  if ((operation === 'OPEN_REFILL' || operation === 'OPEN_UPPER') && workOrder.type === 'RESTOCK') return { ...base, allowed: true }
  if (restockLine && workOrder.type === 'RESTOCK' && GATE_OPEN_OPERATIONS.includes(operation)) return { ...base, allowed: true }
  if (headEmpty && operation === 'OPEN_UPPER') return { ...base, allowed: true }
  if (!tasks) return { ...base, allowed: false, blocked: 'Đang tải danh sách việc của phiếu…' }
  if (!open.length) return { ...base, allowed: false, blocked: 'Phiếu không có việc nào đang mở cho ngăn này. Cần rút hộp thì thêm việc vào phiếu (“Thêm việc”, quyền Quản trị viên).' }
  const why = open.map(task => blockedText(task.blockedReason)).find(Boolean)
  return { ...base, allowed: false, blocked: why || `Việc của ngăn này (${open.map(task => taskTypeLabel(task.type).toLowerCase()).join(', ')}) không gồm thao tác này.` }
}

/** Whether a bowl falls in a task's scope for a removal by hand (EXPIRED also when past the batch expiry). */
export function inTaskScope(type: WorkOrderTaskType | undefined, item: Pick<InventoryItem, 'status' | 'expiresAt'>, now = Date.now()): boolean {
  if (item.status === 'RESERVED' || item.status === 'SOLD' || item.status === 'REMOVED') return false
  const expired = item.status === 'EXPIRED' || (item.status === 'AVAILABLE' && !!item.expiresAt && Date.parse(item.expiresAt) <= now)
  switch (type) {
    case 'REMOVE_EXPIRED': return expired
    case 'REMOVE_JAMMED': return item.status === 'DISPENSE_FAILED'
    case 'REMOVE_DAMAGED': case 'EMPTY_COLUMN': return true
    default: return false
  }
}

/** The OPEN tasks of the bowl's column that allow taking it out by hand, most specific first. */
export function removalTasks(tasks: readonly WorkOrderTask[] | undefined, slotId: string | undefined, item: Pick<InventoryItem, 'status' | 'expiresAt'>, now = Date.now()): WorkOrderTask[] {
  const rank: Record<string, number> = { REMOVE_EXPIRED: 0, REMOVE_JAMMED: 0, EMPTY_COLUMN: 1, REMOVE_DAMAGED: 2 }
  return tasksOfSlot(tasks, slotId).filter(task => task.status === 'OPEN' && inTaskScope(task.type, item, now))
    .sort((a, b) => (rank[a.type ?? ''] ?? 9) - (rank[b.type ?? ''] ?? 9))
}

/**
 * Body of POST /inventory/{id}/remove (#89/#93). Legacy work order: { workOrderId, reason } with the Staff's text
 * (1–500). Under a task: { workOrderId, taskId, reason (the task's), note? } where the Staff's text goes in the note
 * (at most 450; required for REMOVE_DAMAGED).
 */
export function manualRemoveBody(workOrder: Pick<WorkOrder, 'id' | 'type' | 'legacyColumnScope'>, task: WorkOrderTask | undefined, text: string): { body?: RemoveInventoryBody; error?: string } {
  const note = text.trim()
  if (isLegacy(workOrder)) {
    if (!note) return { error: 'Nhập lý do rút hộp.' }
    if (note.length > TASK_TEXT_MAX) return { error: `Tối đa ${TASK_TEXT_MAX} ký tự.` }
    return { body: { workOrderId: workOrder.id!, reason: note } }
  }
  if (!task) return { error: 'Phiếu không có việc nào cho phép rút hộp này.' }
  if (task.type === 'REMOVE_DAMAGED' && !note) return { error: 'Ghi rõ hộp hỏng thế nào (bắt buộc với việc rút hộp hỏng).' }
  if (note.length > REMOVE_NOTE_MAX) return { error: `Tối đa ${REMOVE_NOTE_MAX} ký tự.` }
  const body: RemoveInventoryBody = { workOrderId: workOrder.id!, taskId: task.id }
  const reason = taskReason(task.type, workOrder.type)
  if (reason) body.reason = reason
  if (note) body.note = note
  return { body }
}

// ---- Đợt 4 (luồng staff): inspection first (damaged bowls), result typed once after the gates, then the comparison

/** Tasks finished by typing the bowls taken out after the gates (the backend says so with needsResult). */
export const needsResult = (task: Pick<WorkOrderTask, 'type' | 'needsResult'>) =>
  task.needsResult ?? (task.type === 'REMOVE_EXPIRED' || task.type === 'REMOVE_DAMAGED' || task.type === 'EMPTY_COLUMN')
/** A damaged-bowls task waits for "how many must go" before its gates. */
/** Backend #125: a REMOVE_DAMAGED task of a batch taken off sale (reasonHint BATCH_BLOCKED) knows its bowls: no inspection (409 INSPECTION_NOT_NEEDED). */
export const needsInspection = (task: Pick<WorkOrderTask, 'type' | 'status' | 'inspectedCount'> & { reasonHint?: string | null }) =>
  task.type === 'REMOVE_DAMAGED' && task.status === 'OPEN' && typeof task.inspectedCount !== 'number' && task.reasonHint !== 'BATCH_BLOCKED'

const parseWhole = (raw: string): number | null => (/^\d{1,3}$/.test(raw.trim()) ? Number(raw.trim()) : null)

/** Body of POST .../inspection: the bowls to throw away (0..999) and what is wrong with them (required). */
export function inspectionBody(values: { count: string; note: string }): { body?: { count: number; note: string }; errors?: Record<string, string> } {
  const errors: Record<string, string> = {}
  const count = parseWhole(values.count)
  if (count === null) errors.count = 'Nhập số hộp hỏng cần bỏ (0 nếu không có hộp nào hỏng).'
  const note = values.note.trim()
  if (!note) errors.note = 'Ghi hộp hỏng thế nào (ví dụ “móp nắp, rỉ nước”).'
  else if (note.length > TASK_TEXT_MAX) errors.note = `Tối đa ${TASK_TEXT_MAX} ký tự.`
  return Object.keys(errors).length ? { errors } : { body: { count: count!, note } }
}

/** What the person typed against what the system expects, in words: "Khớp" / "Thiếu 2 tô" / "Thừa 1 tô". */
export function resultCompareText(count: number, expected: number | null | undefined): string {
  if (expected === null || expected === undefined) return ''
  if (count === expected) return 'Khớp với số hệ thống ghi nhận'
  return count < expected ? `Ít hơn ${expected - count} hộp so với hệ thống` : `Nhiều hơn ${count - expected} hộp so với hệ thống`
}
/** Body of POST .../result: the bowls taken out; a count different from the expected one needs a note. */
export function resultBody(values: { count: string; note: string }, expected: number | null | undefined, present?: number): { body?: { count: number; note?: string }; errors?: Record<string, string> } {
  const errors: Record<string, string> = {}
  const count = parseWhole(values.count)
  if (count === null) errors.count = 'Nhập số hộp đã lấy ra (0 nếu không lấy hộp nào).'
  else if (present !== undefined && count > present) errors.count = `Ngăn chỉ có ${present} hộp.`
  const note = values.note.trim()
  if (note.length > TASK_TEXT_MAX) errors.note = `Tối đa ${TASK_TEXT_MAX} ký tự.`
  else if (count !== null && typeof expected === 'number' && count !== expected && !note) errors.note = 'Số hộp khác số hệ thống ghi nhận: ghi lý do để quản trị viên đối chiếu.'
  if (Object.keys(errors).length) return { errors }
  return { body: note ? { count: count!, note } : { count: count! } }
}

/** One line of progress under a task. */
export function taskProgressText(task: WorkOrderTask): string {
  const parts: string[] = []
  if (typeof task.inspectedCount === 'number') parts.push(`kiểm tra: ${task.inspectedCount} hộp hỏng cần bỏ`)
  if (typeof task.reportedCount === 'number') {
    parts.push(`đã lấy ra ${task.reportedCount} hộp${typeof task.expectedCount === 'number' ? ` (hệ thống: ${task.expectedCount})` : ''}`)
    return parts.join(' · ')
  }
  if (typeof task.removedCount === 'number' && task.type !== 'GATE_SERVICE') parts.push(`đã rút ${task.removedCount} hộp`)
  if (typeof task.remaining === 'number') parts.push(task.remaining ? `còn ${task.remaining} hộp cần xử lý` : 'ngăn không còn hộp cần xử lý')
  return parts.join(' · ')
}

/**
 * X3 (decided 2026-12-15): an OPEN jammed-bowl task whose column has no jammed bowl left (someone already handed it over,
 * or the task was added by mistake). The backend finishes it once a bowl lies in the selling position, so say how.
 */
export function jamClearedText(task: Pick<WorkOrderTask, 'type' | 'status' | 'remaining' | 'headReady' | 'slotCode'>): string {
  if (task.type !== 'REMOVE_JAMMED' || task.status !== 'OPEN' || task.remaining !== 0) return ''
  // ko 19/12/2026: no "Đưa hộp xuống vị trí bán" button; closing the lower gate, then all, leaves a bowl in the selling position.
  const feed = task.headReady === false ? ' Ngăn chưa có hộp ở vị trí bán: đóng ngăn dưới trước, nạp hàng nếu cần rồi bấm “Đóng tất cả”: hộp tự nằm ở vị trí bán. Rồi bấm “Đánh dấu xong”.' : ' Bấm “Đánh dấu xong” để đóng việc.'
  return `Ngăn ${task.slotCode} không còn hộp kẹt.${feed} Nếu việc này được tạo nhầm, bấm “Bỏ qua” và ghi lý do.`
}

/** "2 việc mở · 1 xong · 0 bỏ qua", or '' when the work order has no task. */
export function taskSummaryText(summary: WorkOrderTaskSummary | undefined): string {
  const open = summary?.open ?? 0, done = summary?.done ?? 0, skipped = summary?.skipped ?? 0
  if (!open && !done && !skipped) return ''
  return `${open} việc đang mở · ${done} đã xong · ${skipped} bỏ qua`
}
export const hasOpenTasks = (workOrder: Pick<WorkOrder, 'taskSummary'> | undefined) => (workOrder?.taskSummary?.open ?? 0) > 0

/** Client checks of a new task (slot and type required, instructions at most 500) and its body (contract fields only). */
export function taskInputBody(values: { slotId: string; type: string; instructions: string }): { body?: WorkOrderTaskInput; errors?: Record<string, string> } {
  const errors: Record<string, string> = {}
  if (!values.slotId) errors.slotId = 'Chọn ngăn.'
  if (!TASK_TYPES.includes(values.type as typeof TASK_TYPES[number])) errors.type = 'Chọn loại việc.'
  const instructions = values.instructions.trim()
  if (instructions.length > TASK_TEXT_MAX) errors.instructions = `Tối đa ${TASK_TEXT_MAX} ký tự.`
  if (Object.keys(errors).length) return { errors }
  const body: WorkOrderTaskInput = { slotId: values.slotId, type: values.type as WorkOrderTaskInput['type'] }
  if (instructions) body.instructions = instructions
  return { body }
}

/** Whether the same column already has a task of that type (409 TASK_DUPLICATE). */
export const duplicateTask = (tasks: readonly Pick<WorkOrderTask, 'slotId' | 'type'>[] | undefined, slotId: string, type: string) =>
  (tasks ?? []).some(task => task.slotId === slotId && task.type === type)

const TASK_ERRORS: Readonly<Record<string, string>> = {
  TASK_DUPLICATE: 'Ngăn này đã có việc cùng loại. Sửa hướng dẫn của việc đó thay vì thêm việc mới.',
  TASK_IN_USE: 'Việc đã có hộp được rút hoặc lệnh được gửi nên không xóa được. Nếu không làm nữa, nhân viên bấm “Bỏ qua” kèm lý do.',
  TASK_CONDITION_NOT_MET: 'Việc chưa đạt điều kiện xong (ngăn còn hộp cần xử lý, hoặc cổng nạp/cột còn mở). Làm tiếp, hoặc “Bỏ qua” kèm lý do.',
  TASK_NOT_REOPENABLE: 'Việc được hệ thống tự đánh dấu xong nên không mở lại được.',
  TASKS_INCOMPLETE: 'Phiếu còn việc chưa xong. Làm xong hoặc bỏ qua (kèm lý do) từng việc trong mục Việc theo cột rồi gửi lại.',
  ASSIGNEE_CANNOT_OPERATE: 'Phiếu có việc theo cột chỉ giao được cho người có quyền thao tác cột máy. Chọn người khác trong danh sách.',
  WORK_ORDER_NOT_IN_PROGRESS: 'Phiếu không còn ở trạng thái đang thực hiện. Trang đã tải lại.',
  STALE_VERSION: 'Việc vừa được sửa ở nơi khác. Trang đã tải lại; xem bản mới rồi sửa lại.',
  COLUMN_OPEN: 'Ngăn còn cổng đang mở. Đóng hết cổng của ngăn rồi gửi lại.',
  RESULT_REQUIRED: 'Việc này xong khi bạn nhập số hộp đã lấy ra: bấm “Nhập số hộp đã lấy ra”.',
  INSPECTION_REQUIRED: 'Kiểm tra cả ngăn và ghi số hộp hỏng cần bỏ trước.',
}
/** Task API errors (and TASKS_INCOMPLETE / ASSIGNEE_CANNOT_OPERATE of other endpoints) in Vietnamese. */
export function describeTaskError(error: unknown): unknown {
  if (!(error instanceof ApiError)) return error
  const code = errorCode(error)
  if (code === 'LINE_EXCEEDS_FREE_SPACE') {
    // L7 (BE #146): the column's restock line was planned past the free space because of this emptying.
    const slot = typeof error.params?.slotCode === 'string' ? `ngăn ${error.params.slotCode}` : 'ngăn này'
    const free = typeof error.params?.free === 'number' ? `${error.params.free} hộp` : 'số chỗ trống hiện có'
    return new ApiError(error.status, `Dòng nạp của ${slot} cần chỗ trống do việc xả cột tạo ra. Giảm số hộp dự kiến của dòng đó xuống ${free} rồi mới bỏ việc xả cột.`, error.fieldErrors)
  }
  if (code && TASK_ERRORS[code]) return new ApiError(error.status, TASK_ERRORS[code], error.fieldErrors)
  if (error.status === 404) return new ApiError(404, 'Không tìm thấy việc hoặc phiếu này nữa (có thể vừa bị xóa hoặc phiếu không còn giao cho bạn). Trang đã tải lại.')
  if (error.status === 409) return new ApiError(409, 'Máy chủ từ chối vì phiếu hoặc việc vừa thay đổi. Trang đã tải lại; kiểm tra rồi thử lại.')
  return error
}
export const taskErrorText = (code: string) => TASK_ERRORS[code]

/** Plan templates (PlanTaskResponse) → rows of the editor; and whether the rows differ from the saved templates. */
export function planTaskDraft(tasks: readonly { slotId?: string; type?: string; instructions?: string | null }[] | undefined): WorkOrderTaskInput[] {
  return (tasks ?? []).map(task => ({ slotId: task.slotId ?? '', type: task.type as WorkOrderTaskInput['type'], ...(task.instructions ? { instructions: task.instructions } : {}) }))
}
export function planTaskBody(rows: readonly WorkOrderTaskInput[]): { tasks: WorkOrderTaskInput[] } {
  return { tasks: rows.filter(row => row.slotId && row.type).map(row => row.instructions?.trim() ? { slotId: row.slotId, type: row.type, instructions: row.instructions.trim() } : { slotId: row.slotId, type: row.type }) }
}
export function planTasksChanged(saved: Parameters<typeof planTaskDraft>[0], rows: readonly WorkOrderTaskInput[]): boolean {
  return JSON.stringify(planTaskBody(planTaskDraft(saved)).tasks) !== JSON.stringify(planTaskBody(rows).tasks)
}
/** PUT /maintenance-plans/{id}/tasks failure in Vietnamese (the plan itself is saved). */
export function describePlanTaskError(error: unknown): Error {
  const code = errorCode(error)
  const text = code && TASK_ERRORS[code] ? TASK_ERRORS[code]
    : error instanceof ApiError && error.status === 400 ? 'Việc theo cột chưa hợp lệ (ngăn không thuộc máy, hoặc quá 20 việc). Kiểm tra lại rồi lưu.'
    : error instanceof Error ? error.message : 'Không lưu được việc theo cột.'
  return new Error(`Lịch đã lưu nhưng việc theo cột chưa lưu được: ${text}`)
}

/** #89 canOperateMachine of a work order: a warning when its assignee may not do column work. */
export function operateWarning(workOrder: Pick<WorkOrder, 'canOperateMachine' | 'assignee'>): string {
  if (workOrder.canOperateMachine !== false) return ''
  return `${workOrder.assignee?.fullName ?? 'Người phụ trách'} không có quyền thao tác cột (rút hộp, xả cột, cổng nạp, đối soát lệnh), nên không làm được phần việc tại máy của phiếu này. Giao phiếu cho người có quyền thao tác cột máy.`
}

/** #91 columnOpen of the cancel response: columns left open (the cancel succeeded). */
export function cancelColumnWarning(columns: readonly string[] | null | undefined): string {
  if (!columns?.length) return ''
  return `Phiếu đã hủy nhưng cột ${columns.join(', ')} của máy vẫn đang mở để xả: máy không bán cho tới khi có người đóng cổng (nút “Đóng tất cả”) trong một phiếu khác.`
}
