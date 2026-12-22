// "Việc của tôi" (STAFF home): the work orders an admin assigned to the caller (GET /work-orders/me) and, on the machines
// of those work orders, the slots that need someone on site: a head that failed to dispense ("Rút hộp kẹt", maintenance
// command REMOVE_ITEM, ./head-remove-parts.tsx) and expired boxes ("Dọn ngăn hết hạn", POST /inventory/{id}/remove per
// box). Pure rules, unit-tested; the screen is ./pages/MyWorkPage.tsx.
import { workOrdersApi } from '../api/resources.ts'
import type { InventoryItem, MyWorkOrderQuery, Page, WorkOrder, WorkOrderStatus } from '../api/resources.ts'
import { errorMessage } from './useApi.ts'
import { canRemove, isExpiredBox } from './inventory-map.ts'
import type { SlotColumn } from './inventory-map.ts'

export const MY_WORK_PATH = '/admin/my-work'
export const MY_WORK_POLL_MS = 30_000
/** Unfinished work orders of the caller: to do (ASSIGNED, IN_PROGRESS) and sent for review (PENDING_REVIEW). */
export const MY_WORK_STATUSES = ['ASSIGNED', 'IN_PROGRESS', 'PENDING_REVIEW'] as const satisfies readonly WorkOrderStatus[]
export const MY_WORK_SIZE = 50
export const myWorkQuery = (): MyWorkOrderQuery => ({ status: [...MY_WORK_STATUSES], page: 0, size: MY_WORK_SIZE })
export function loadMyWork(signal?: AbortSignal): Promise<Page<WorkOrder>> {
  return workOrdersApi.mine(myWorkQuery(), signal)
}

const PRIORITY_RANK: Record<string, number> = { URGENT: 0, HIGH: 1, NORMAL: 2, LOW: 3 }
const time = (value: string | null | undefined) => (value ? Date.parse(value) : Number.NaN)

/**
 * To do first: what is under way (IN_PROGRESS), then overdue, then priority, then the nearest due time (none last), then
 * code. Work sent for review waits on the admin and is listed apart.
 */
export function splitTasks(tasks: readonly WorkOrder[]): { todo: WorkOrder[]; waiting: WorkOrder[] } {
  const todo = tasks.filter(task => task.status === 'ASSIGNED' || task.status === 'IN_PROGRESS').sort((a, b) => {
    const started = Number(b.status === 'IN_PROGRESS') - Number(a.status === 'IN_PROGRESS')
    if (started) return started
    const late = Number(!!b.overdue) - Number(!!a.overdue)
    if (late) return late
    const priority = (PRIORITY_RANK[a.priority ?? 'NORMAL'] ?? 2) - (PRIORITY_RANK[b.priority ?? 'NORMAL'] ?? 2)
    if (priority) return priority
    const dueA = time(a.dueAt), dueB = time(b.dueAt)
    if (dueA !== dueB) return Number.isNaN(dueA) ? 1 : Number.isNaN(dueB) ? -1 : dueA - dueB
    return (a.code ?? '').localeCompare(b.code ?? '')
  })
  return { todo, waiting: tasks.filter(task => task.status === 'PENDING_REVIEW') }
}

export interface TaskMachine { machineId: string; code: string; name: string; tasks: WorkOrder[] }
/** Machines of the work orders to do, in the order of their first work order; each with its work orders. */
export function taskMachines(todo: readonly WorkOrder[]): TaskMachine[] {
  const machines = new Map<string, TaskMachine>()
  for (const task of todo) {
    if (!task.machineId) continue
    const entry = machines.get(task.machineId) ?? { machineId: task.machineId, code: task.machineCode ?? '', name: task.machineName ?? '', tasks: [] }
    entry.tasks.push(task)
    machines.set(task.machineId, entry)
  }
  return [...machines.values()]
}

/** Status line of a work order on the home: "Đang làm", "Bị trả lại 2 lần", "Quá hạn". */
export function taskFlags(task: Pick<WorkOrder, 'status' | 'overdue' | 'rejectionCount'>): string[] {
  const flags: string[] = []
  if (task.overdue && task.status !== 'PENDING_REVIEW') flags.push('Quá hạn')
  if (task.status === 'IN_PROGRESS' && (task.rejectionCount ?? 0) > 0) flags.push(`Bị trả lại ${task.rejectionCount} lần, cần làm lại`)
  return flags
}

// ---- slots needing someone on site

export type Chore =
  | { kind: 'jammed'; column: SlotColumn; item: InventoryItem }
  | { kind: 'expired'; column: SlotColumn; items: InventoryItem[] }

/**
 * What to do on each slot of the machine: a head that failed to dispense is pulled by the machine (REMOVE_ITEM); the
 * expired boxes that may be recorded as taken out (AVAILABLE / EXPIRED, never one held for an order) are cleared, head
 * first. A slot can need both (a jammed head with expired boxes behind it).
 */
export function slotChores(columns: readonly SlotColumn[]): Chore[] {
  const chores: Chore[] = []
  for (const column of columns) {
    if (column.head?.status === 'DISPENSE_FAILED') chores.push({ kind: 'jammed', column, item: column.head })
    const expired = column.boxes.filter(item => item.status !== 'DISPENSE_FAILED' && isExpiredBox(item) && canRemove(item))
    if (expired.length) chores.push({ kind: 'expired', column, items: expired })
  }
  return chores
}

// ---- clearing expired boxes

export const EXPIRED_REASON = 'Hộp hết hạn'

/** One request per box, in order, stopping at the first refusal (the boxes before it stay recorded). */
export async function removeBoxes(items: readonly InventoryItem[], remove: (item: InventoryItem) => Promise<unknown>): Promise<{ done: number; failed?: { item: InventoryItem; error: unknown } }> {
  let done = 0
  for (const item of items) {
    try { await remove(item) } catch (error) { return { done, failed: { item, error } } }
    done += 1
  }
  return { done }
}

/** Why a run stopped, and how far it went. */
export function clearExpiredFailure(done: number, total: number, error: unknown): string {
  const why = errorMessage(error)
  return done
    ? `Đã ghi nhận rút ${done}/${total} hộp; hộp tiếp theo bị từ chối: ${why} Ngăn đã được tải lại, kiểm tra rồi dọn tiếp.`
    : `Chưa rút được hộp nào: ${why} Ngăn đã được tải lại, kiểm tra rồi thử lại.`
}

/** What an ADMIN sees where field work would be: they assign it in a work order (permissions.ts FIELD_WORK_PERMISSIONS). */
export const ASSIGN_WORK = 'Quản trị viên giao việc: nạp hộp, rút hộp kẹt và dọn hộp hết hạn do nhân viên làm theo phiếu công việc.'
export const ASSIGN_REMOVE = 'Giao cho nhân viên rút hộp này: tạo hoặc phân công phiếu Bảo trì của máy.'
