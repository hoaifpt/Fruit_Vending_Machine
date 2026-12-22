// ko 19/12/2026: every MAINTENANCE / INCIDENT work order is carried out in the same four steps as a restock, on its own
// screen (/admin/tickets/:id/work, made for a phone at the machine): (1) check in with a photo, (2) the six gate buttons
// of every column with an OPEN task, pressed freely, (3) the result of each task (bowls taken out, done, skipped) and the
// checklist, (4) compare tasks and results, then check out with a note and photos. The step follows server data, so a
// reload lands on the right step; the person may move between steps 2–4 while every gate is closed.
import type { WorkOrder, WorkOrderTask } from '../api/resources.ts'
import { TICKETS_PATH } from './tickets.ts'
import { taskStatusLabel, taskTypeLabel } from './work-order-tasks.ts'

export const WORK_STEP_KEYS = ['start', 'operate', 'result', 'checkout'] as const
export type WorkStepKey = typeof WORK_STEP_KEYS[number]
/** `done`: the work order is DONE or CANCELLED, only the summary is shown. */
export type WorkStep = WorkStepKey | 'done'

export const WORK_STEP_LABELS: Readonly<Record<WorkStepKey, string>> = {
  start: 'Check-in', operate: 'Thao tác ngăn', result: 'Nhập kết quả', checkout: 'Đối chiếu, check-out',
}
/** Steps the person may move between while the work order is IN_PROGRESS. */
export const WORK_MOVABLE: readonly WorkStepKey[] = ['operate', 'result', 'checkout']

export function workPath(ticketId: string): string {
  return `${TICKETS_PATH}/${encodeURIComponent(ticketId)}/work`
}

/** A RESTOCK work order has its own screen; every other type is done here. */
export const usesWorkScreen = (ticket: Partial<Pick<WorkOrder, 'type'>>) => ticket.type !== 'RESTOCK'

type Task = Pick<WorkOrderTask, 'status'>
export interface WorkStepInput {
  status: WorkOrder['status']
  /** Columns of the machine with a gate open. */
  gatesOpen: number
  running: boolean
  /** undefined while loading (or a legacy work order without tasks). */
  tasks?: readonly Task[]
}

/**
 * Where the work stands: check-in until IN_PROGRESS; the gates while one is open or a command runs; the gates while a
 * column task is still OPEN; the results when the work order has no column task (its checklist); else check-out.
 */
export function workStep(input: WorkStepInput): WorkStep {
  if (input.status === 'DONE' || input.status === 'CANCELLED') return 'done'
  if (input.status !== 'IN_PROGRESS') return 'start'
  if (input.running || input.gatesOpen > 0) return 'operate'
  const tasks = input.tasks ?? []
  if (!tasks.length) return 'result'
  return tasks.some(task => task.status === 'OPEN') ? 'operate' : 'checkout'
}

/** What is shown: the person's choice among steps 2–4 while IN_PROGRESS; a gate still open keeps them on the gates. */
export function shownWorkStep(derived: WorkStep, chosen: WorkStepKey | null, gatesOpen = 0): WorkStep {
  if (!chosen || derived === 'done' || derived === 'start' || !WORK_MOVABLE.includes(chosen)) return derived
  if (chosen !== 'operate' && gatesOpen > 0) return 'operate'
  return chosen
}

export function workProgress(step: WorkStep): { index: number; total: number; label: string } {
  const total = WORK_STEP_KEYS.length
  if (step === 'done') return { index: total, total, label: 'Đã xong' }
  return { index: WORK_STEP_KEYS.indexOf(step) + 1, total, label: WORK_STEP_LABELS[step] }
}
export function workStepState(key: WorkStepKey, step: WorkStep): 'done' | 'current' | 'todo' {
  if (step === 'done') return 'done'
  const at = WORK_STEP_KEYS.indexOf(step), index = WORK_STEP_KEYS.indexOf(key)
  return index < at ? 'done' : index === at ? 'current' : 'todo'
}

/** Why check-out cannot be pressed yet: gates open, tasks still OPEN. Empty when ready. */
export function checkoutBlockers(openColumns: readonly string[], tasks: readonly Pick<WorkOrderTask, 'status' | 'slotCode' | 'type'>[] | undefined, emptyHeads: readonly string[] = []): string[] {
  const blockers = emptyHeadBlockers(emptyHeads)
  if (openColumns.length) blockers.push(`Ngăn ${openColumns.join(', ')} còn cổng mở: quay lại “Thao tác ngăn” để đóng.`)
  const open = (tasks ?? []).filter(task => task.status === 'OPEN')
  if (open.length) blockers.push(`Còn ${open.length} việc chưa xong (${open.map(task => `ngăn ${task.slotCode} · ${taskTypeLabel(task.type).toLowerCase()}`).join('; ')}): ghi kết quả hoặc “Bỏ qua” ở bước “Nhập kết quả”.`)
  return blockers
}

/** Columns whose selling position is empty (BE #168, 409 HEAD_NOT_READY at check-out): said before the photo and the note are filled in. */
export function emptyHeadBlockers(codes: readonly string[]): string[] {
  return codes.length ? [`Ngăn ${codes.join(', ')} chưa có hộp ở vị trí bán: quay lại “Thao tác ngăn”, bấm “Đóng tất cả” ở ngăn đó.`] : []
}

/**
 * ko 19/12/2026: what still keeps step 3 ("Nhập kết quả") from moving on: a task still OPEN, a required checklist item
 * not ticked, an item that needs a photo and has none.
 */
export function resultBlockers(
  tasks: readonly Pick<WorkOrderTask, 'status' | 'slotCode' | 'type'>[] | undefined,
  checklist: readonly { id?: string; label?: string; required?: boolean; checked?: boolean; photoRequired?: boolean }[] | null | undefined,
  photoCount: (itemId: string | undefined) => number,
): string[] {
  const blockers: string[] = []
  const open = (tasks ?? []).filter(task => task.status === 'OPEN')
  if (open.length) blockers.push(`Còn ${open.length} việc chưa ghi kết quả (${open.map(task => `ngăn ${task.slotCode} · ${taskTypeLabel(task.type).toLowerCase()}`).join('; ')}): ghi số hộp, “Đánh dấu xong” hoặc “Bỏ qua”.`)
  const items = checklist ?? []
  const unticked = items.filter(item => item.required !== false && !item.checked)
  if (unticked.length) blockers.push(`Chưa đánh dấu mục bắt buộc: ${unticked.map(item => `“${item.label ?? ''}”`).join(', ')}.`)
  const noPhoto = items.filter(item => item.photoRequired && (item.required !== false || item.checked) && photoCount(item.id) === 0)
  if (noPhoto.length) blockers.push(`Chưa có ảnh cho mục: ${noPhoto.map(item => `“${item.label ?? ''}”`).join(', ')}.`)
  return blockers
}

/**
 * Toast after the check-in: what the machine does now, from the answer's machineStatus (a jam stops the machine before
 * anyone checks in); `stops` (this check-in asked to stop it) only when the answer has none.
 */
export function checkedInText(machineCode: string | undefined, status: WorkOrder['machineStatus'], stops: boolean): string {
  const now = status ?? (stops ? 'MAINTENANCE' : 'ACTIVE')
  if (now === 'ACTIVE') return `Máy ${machineCode} vẫn bán bình thường.`
  return now === 'MAINTENANCE' ? `Máy ${machineCode} đang Bảo trì, kiosk ngừng bán.` : `Máy ${machineCode} đang ngừng hoạt động.`
}

/**
 * Toast after the check-out, from the answer's machineStatus: the machine sells again only once no other work order of it
 * is being done. Without a status (older backend) nothing is claimed about the machine.
 */
export function checkedOutText(machineCode: string | undefined, status: WorkOrder['machineStatus']): string {
  if (status === 'ACTIVE') return `Máy ${machineCode} đã bán lại.`
  if (status === 'MAINTENANCE') return `Máy ${machineCode} vẫn đang Bảo trì, kiosk chưa bán lại. Kiểm tra các phiếu khác đang làm của máy.`
  return status === 'INACTIVE' ? `Máy ${machineCode} đang ngừng hoạt động.` : ''
}

/** One row of the comparison at check-out: the task and what came of it. */
export function taskOutcomeText(task: Pick<WorkOrderTask, 'status' | 'type' | 'reportedCount' | 'removedCount' | 'expectedCount' | 'skipReason'>): string {
  if (task.status === 'SKIPPED') return `Bỏ qua: ${task.skipReason || 'không ghi lý do'}`
  if (task.status !== 'DONE') return taskStatusLabel(task.status)
  const count = typeof task.reportedCount === 'number' ? task.reportedCount : task.removedCount
  if (task.type === 'GATE_SERVICE' || typeof count !== 'number') return 'Đã xong'
  const what = task.type === 'REMOVE_DAMAGED' ? 'hộp hỏng bỏ đi' : 'hộp lấy ra'
  const expected = typeof task.expectedCount === 'number' && task.expectedCount !== count ? ` (hệ thống ghi nhận ${task.expectedCount}, lệch ${count - task.expectedCount > 0 ? '+' : ''}${count - task.expectedCount})` : ''
  return `Đã xong · ${count} ${what}${expected}`
}
