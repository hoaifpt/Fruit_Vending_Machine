// Mock of backend #93 (docs/work-orders.md "Việc theo cột"): per-column tasks of a work order, the scope check of
// column commands and manual removals, automatic completion, and the task templates of maintenance plans. Messages in
// English with the backend's code first (`TASK_DUPLICATE: …`), as the backend sends them.
import { conflict, created, Form, MockHttpError, notFound, ok } from './http.ts'
import type { HandlerContext, Route } from './handlers.ts'
import { dropAllocation, headOf, history, machineView, permissionsOfUser, presentItems, setItemStatus } from './handlers.ts'
import type { MockAlert, MockItem, MockStore } from './seed.ts'
import type { components } from '../schema'
import { planTemplates } from './plan-templates.ts'
import { findWorkOrder, planView, recordEvent, syncPlans } from './work-orders.ts'
import type { MockPlan, MockWorkOrder } from './work-orders.ts'

type S = components['schemas']
type TaskType = NonNullable<S['WorkOrderTaskResponse']['type']>
type TaskStatus = NonNullable<S['WorkOrderTaskResponse']['status']>
type Operation = NonNullable<S['MaintenanceCommandResponse']['operation']> | 'EMPTY_COLUMN' | 'CLOSE_COLUMN' | 'OPEN_REFILL' | 'CLOSE_REFILL'
type Reason = NonNullable<S['MaintenanceCommandResponse']['reason']>
type Slot = MockStore['slots'][number]

export interface MockTask {
  id: string; workOrderId: string; slotId: string; type: TaskType; status: TaskStatus; instructions: string | null
  removedCount: number; skipReason: string | null; doneAt: string | null; doneById: string | null; manualDone: boolean
  createdById: string | null; version: number; createdAt: string
  /** Đợt 4 (luồng staff): REMOVE_DAMAGED checks the whole column first and says how many bowls must go. */
  inspectedCount?: number | null; inspectionNote?: string | null
  /** Đợt 4: what the Staff typed after working the gates, the figure of the system it was compared with, and why they differ. */
  reportedCount?: number | null; expectedCount?: number | null; resultNote?: string | null
}
export interface MockPlanTask { id: string; planId: string; slotId: string; type: TaskType; instructions: string | null }

const TYPES: readonly TaskType[] = ['REMOVE_EXPIRED', 'REMOVE_JAMMED', 'REMOVE_DAMAGED', 'EMPTY_COLUMN', 'GATE_SERVICE']
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i
const UNFINISHED_COMMAND = ['PENDING', 'SENT', 'ACCEPTED']
const iso = (ms: number) => new Date(ms).toISOString()
const newId = () => crypto.randomUUID()
const decode = (value: string) => decodeURIComponent(value)
const has = (ctx: HandlerContext, code: string) => permissionsOfUser(ctx.store, ctx.user!).includes(code)
const person = (store: MockStore, userId: string | null | undefined) => {
  const user = store.users.find(candidate => candidate.id === userId)
  return user ? { id: user.id, fullName: user.fullName } : null
}
function route(method: string, template: string, policy: Route['policy'], handle: Route['handle']): Route {
  return { method, pattern: new RegExp(`^${template.replace(/:(\w+)/g, '(?<$1>[^/]+)')}/?$`), policy, handle }
}

const expired = (item: MockItem, now: number) => item.status === 'EXPIRED' || (item.status === 'AVAILABLE' && Date.parse(item.expiresAt) <= now)
/** Whether a bowl is in the task's scope. */
export function inScope(type: TaskType, item: MockItem, now: number): boolean {
  if (item.status === 'RESERVED') return false
  if (type === 'REMOVE_EXPIRED') return expired(item, now)
  if (type === 'REMOVE_JAMMED') return item.status === 'DISPENSE_FAILED'
  return type === 'REMOVE_DAMAGED' || type === 'EMPTY_COLUMN'
}
export function taskReason(type: TaskType, order: Pick<MockWorkOrder, 'type'>): Reason | null {
  if (type === 'REMOVE_EXPIRED') return 'EXPIRED'
  if (type === 'REMOVE_JAMMED') return 'DISPENSE_FAILED'
  if (type === 'REMOVE_DAMAGED') return 'DAMAGED'
  if (type === 'EMPTY_COLUMN') return order.type === 'RESTOCK' ? 'RESTOCK' : 'INSPECTION'
  return null
}
/** Whether the task's condition holds (it is met automatically while OPEN under an IN_PROGRESS work order). */
function conditionMet(store: MockStore, task: MockTask, slot: Slot | undefined, now: number): boolean {
  if (!slot) return false
  const present = presentItems(store, slot.id!)
  if (task.type === 'REMOVE_EXPIRED') return !present.some(item => expired(item, now))
  // Backend TaskConditions: no jammed bowl, and a bowl in the selling position (or none left at all).
  if (task.type === 'REMOVE_JAMMED') return !present.some(item => item.status === 'DISPENSE_FAILED') && (slot.headReady !== false || !present.length)
  if (task.type === 'EMPTY_COLUMN') return !present.length && !slot.columnOpen
  if (task.type === 'GATE_SERVICE') return !slot.refillGateOpen
  return false
}
const remainingOf = (store: MockStore, task: MockTask, slot: Slot | undefined, now: number) =>
  task.type === 'REMOVE_DAMAGED' || task.type === 'GATE_SERVICE' || !slot ? null : presentItems(store, slot.id!).filter(item => inScope(task.type, item, now)).length

/** Operations the command endpoint would accept for the task now, or why none. */
function allowed(store: MockStore, order: MockWorkOrder, task: MockTask, slot: Slot | undefined, now: number): { operations: Operation[]; blocked: string | null } {
  const none = (blocked: string) => ({ operations: [], blocked })
  if (task.status !== 'OPEN') return none('TASK_CLOSED')
  if (order.status !== 'IN_PROGRESS') return none('WORK_ORDER_NOT_IN_PROGRESS')
  const machine = store.machines.find(candidate => candidate.id === order.machineId)
  if (!machine || !slot) return none('SLOT_EMPTY')
  if (machine.status !== 'MAINTENANCE') return none('MACHINE_NOT_IN_MAINTENANCE')
  const connectivity = machineView(store, machine, now).connectivity
  if (connectivity === 'OFFLINE' || connectivity === 'NEVER_SEEN') return none('MACHINE_OFFLINE')
  if (store.maintenanceCommands.some(command => command.machineId === machine.id && UNFINISHED_COMMAND.includes(command.status))) return none('MACHINE_COMMAND_IN_PROGRESS')
  // Đợt 4 (luồng staff): the six gate buttons are free on the task's column; only the machine and a bowl held for an
  // order stop them. What was taken out is typed once afterwards (POST .../result).
  if (presentItems(store, slot.id!).some(item => item.status === 'RESERVED')) return none('SLOT_HAS_RESERVED_ITEM')
  return { operations: ['REMOVE_ITEM', 'EMPTY_COLUMN', 'OPEN_REFILL'], blocked: null }
}
/** Bowls of the column the system expects the task to take out now: expired ones, all of them, or what the inspection found. */
function expectedOf(store: MockStore, task: MockTask, slot: Slot | undefined, now: number): number | null {
  if (!slot) return null
  const present = presentItems(store, slot.id!).filter(item => item.status !== 'RESERVED')
  if (task.type === 'REMOVE_EXPIRED') return present.filter(item => expired(item, now)).length
  if (task.type === 'EMPTY_COLUMN') return present.length
  if (task.type === 'REMOVE_DAMAGED') return typeof task.inspectedCount === 'number' ? task.inspectedCount : null
  return null
}
/** Types finished by the count typed after the gates (POST .../result), not by "Đánh dấu xong". */
export const RESULT_TYPES: readonly TaskType[] = ['REMOVE_EXPIRED', 'REMOVE_DAMAGED', 'EMPTY_COLUMN']

export function taskView(store: MockStore, task: MockTask, now: number) {
  const order = store.workOrders.find(candidate => candidate.id === task.workOrderId)!
  const slot = store.slots.find(candidate => candidate.id === task.slotId)
  const head = slot ? headOf(store, slot.id!) : undefined
  const remaining = remainingOf(store, task, slot, now)
  const present = slot ? presentItems(store, slot.id!) : []
  const firstOut = present.findIndex(item => !inScope(task.type, item, now))
  const requiresEmptyColumn = (task.type === 'REMOVE_EXPIRED' || task.type === 'REMOVE_JAMMED') && firstOut >= 0 && present.slice(firstOut).some(item => inScope(task.type, item, now))
  const { operations, blocked } = allowed(store, order, task, slot, now)
  return {
    id: task.id, workOrderId: task.workOrderId, slotId: task.slotId, slotCode: slot?.slotCode ?? '', type: task.type, status: task.status, instructions: task.instructions,
    removedCount: task.removedCount, remaining, headStatus: head ? (expired(head, now) ? 'EXPIRED' : head.status) : null, requiresEmptyColumn,
    // api.yaml WorkOrderTaskResponse: the gates of the column and whether a bowl lies in the selling position (#118).
    lowerOpen: !!(slot?.lowerOpen ?? slot?.columnOpen), upperOpen: !!(slot?.upperOpen ?? (slot?.refillGateOpen || slot?.columnOpen)), headReady: slot?.headReady ?? true,
    allowedOperations: operations, blockedReason: operations.length ? null : blocked,
    commands: store.maintenanceCommands.filter(command => command.taskId === task.id).sort((a, b) => a.createdAt.localeCompare(b.createdAt))
      .map(command => ({ id: command.id, commandCode: command.commandCode, operation: command.operation, status: command.status, removedCount: command.removedCount, finishedAt: command.finishedAt })),
    skipReason: task.skipReason, doneAt: task.doneAt, doneBy: person(store, task.doneById), createdBy: person(store, task.createdById), version: task.version, createdAt: task.createdAt,
    inspectedCount: task.inspectedCount ?? null, inspectionNote: task.inspectionNote ?? null,
    expectedCount: task.status === 'OPEN' ? expectedOf(store, task, slot, now) : (task.expectedCount ?? null),
    reportedCount: task.reportedCount ?? null, resultNote: task.resultNote ?? null, needsResult: RESULT_TYPES.includes(task.type),
  }
}

const eventDetails = (store: MockStore, task: MockTask) => ({ taskId: task.id, type: task.type, slotId: task.slotId, slotCode: store.slots.find(slot => slot.id === task.slotId)?.slotCode ?? null })
export const tasksOf = (store: MockStore, orderId: string) => store.workOrderTasks.filter(task => task.workOrderId === orderId)
/** WorkOrderResponse fields of #89/#93. */
export function taskFields(store: MockStore, order: MockWorkOrder) {
  const tasks = tasksOf(store, order.id)
  const assignee = store.users.find(user => user.id === order.assigneeId)
  return {
    taskSummary: { open: tasks.filter(task => task.status === 'OPEN').length, done: tasks.filter(task => task.status === 'DONE').length, skipped: tasks.filter(task => task.status === 'SKIPPED').length },
    legacyColumnScope: !!order.legacyColumnScope,
    canOperateMachine: assignee ? permissionsOfUser(store, assignee).includes('MAINTENANCE_COMMAND_EXECUTE') : null,
  }
}

/** Tasks of the slot's IN_PROGRESS work orders whose condition now holds become DONE (doneBy null). */
export function settleTasks(store: MockStore, slotId: string, now: number) {
  const slot = store.slots.find(candidate => candidate.id === slotId)
  for (const task of store.workOrderTasks) {
    // Đợt 4: only a stuck bowl finishes by itself (handed over or thrown away at the close); the other removals finish
    // with the count typed after the gates.
    if (task.slotId !== slotId || task.status !== 'OPEN' || task.type !== 'REMOVE_JAMMED') continue
    const order = store.workOrders.find(candidate => candidate.id === task.workOrderId)
    if (order?.status !== 'IN_PROGRESS' || !conditionMet(store, task, slot, now)) continue
    Object.assign(task, { status: 'DONE', doneAt: iso(now), doneById: null, manualDone: false, version: task.version + 1 })
    recordEvent(store, order, 'TASK_DONE', null, now, { details: eventDetails(store, task) })
  }
}

/**
 * Scope of a column command (#93): legacy work orders allow everything with the free reason; CLOSE_COLUMN and
 * CLOSE_REFILL never need a task; OPEN_REFILL is also allowed on a RESTOCK line's slot; otherwise an OPEN task of the slot
 * must allow the operation now (409 OPERATION_NOT_IN_TASKS). Returns the task and the reason it records.
 */
export function commandTaskScope(ctx: HandlerContext, order: MockWorkOrder, slot: Slot, operation: Operation, taskId: string | null): { task?: MockTask; reason?: Reason; noteRequired: boolean } {
  if (order.legacyColumnScope || operation === 'CLOSE_COLUMN' || operation === 'CLOSE_REFILL') return { noteRequired: false }
  const { store, now } = ctx
  const open = tasksOf(store, order.id).filter(task => task.slotId === slot.id && task.status === 'OPEN')
  const fit = open.filter(task => (!taskId || task.id === taskId) && allowed(store, order, task, slot, now).operations.includes(operation))
  const task = fit.find(candidate => candidate.type !== 'REMOVE_DAMAGED') ?? fit[0]
  if (!task) {
    if (operation === 'OPEN_REFILL' && store.restockLines.some(line => line.workOrderId === order.id && line.slotId === slot.id)) return { noteRequired: false }
    throw conflict(`OPERATION_NOT_IN_TASKS: ${operation} on slot ${slot.slotCode} is not part of an open task (${open.map(candidate => candidate.type).join(', ') || 'none'})`)
  }
  return { task, reason: taskReason(task.type, order) ?? undefined, noteRequired: task.type === 'REMOVE_DAMAGED' }
}

/** Scope of a bowl taken out by hand (#93), same rules; the task counts the removal. */
export function removalTaskScope(ctx: HandlerContext, order: MockWorkOrder, item: MockItem, taskId: string | null): { task?: MockTask; reason?: Reason; noteRequired: boolean } {
  if (order.legacyColumnScope) return { noteRequired: false }
  const open = tasksOf(ctx.store, order.id).filter(task => task.slotId === item.slotId && task.status === 'OPEN' && (!taskId || task.id === taskId) && inScope(task.type, item, ctx.now))
  const task = open.find(candidate => candidate.type !== 'REMOVE_DAMAGED') ?? open[0]
  if (!task) throw conflict('OPERATION_NOT_IN_TASKS: the bowl is not in an open task of its slot')
  return { task, reason: taskReason(task.type, order) ?? undefined, noteRequired: task.type === 'REMOVE_DAMAGED' }
}

/** POST /alerts/{id}/work-order: PRODUCT_EXPIRED → REMOVE_EXPIRED, DISPENSE_FAILED → REMOVE_JAMMED of the alert's column. */
export function alertTasks(ctx: HandlerContext, order: MockWorkOrder, alert: MockAlert) {
  const type: TaskType | null = alert.type === 'PRODUCT_EXPIRED' ? 'REMOVE_EXPIRED' : alert.type === 'DISPENSE_FAILED' ? 'REMOVE_JAMMED' : null
  if (!type || !alert.slotId || !canOperate(ctx.store, order.assigneeId)) return
  const task = newTask(ctx.now, order.id, { slotId: alert.slotId, type, instructions: null }, null)
  ctx.store.workOrderTasks.push(task)
  if (taskView(ctx.store, task, ctx.now).requiresEmptyColumn) ctx.store.workOrderTasks.push(newTask(ctx.now, order.id, { slotId: alert.slotId, type: 'EMPTY_COLUMN', instructions: null }, null))
}
/** 400 ASSIGNEE_CANNOT_OPERATE: a work order with tasks only goes to someone who may operate columns. */
export function requireOperator(store: MockStore, order: MockWorkOrder, assigneeId: string) {
  if (tasksOf(store, order.id).length && !canOperate(store, assigneeId)) throw new MockHttpError(400, 'ASSIGNEE_CANNOT_OPERATE: the assignee may not operate columns')
}

/** 409 TASKS_INCOMPLETE on submission while a task is OPEN. */
export function requireTasksDone(store: MockStore, order: MockWorkOrder) {
  const open = tasksOf(store, order.id).filter(task => task.status === 'OPEN')
  if (open.length) throw conflict(`TASKS_INCOMPLETE: ${open.length} task(s) still open`)
}

const canOperate = (store: MockStore, userId: string | null) => {
  const user = store.users.find(candidate => candidate.id === userId)
  return !user || permissionsOfUser(store, user).includes('MAINTENANCE_COMMAND_EXECUTE')
}

function taskInput(ctx: HandlerContext, order: Pick<MockWorkOrder, 'machineId'>, body: unknown, prefix = ''): { slotId: string; type: TaskType; instructions: string | null } {
  const form = new Form(body, ['slotId', 'type', 'instructions'])
  const data = body as Record<string, unknown>
  const type = form.oneOf('type', TYPES)
  const instructions = form.optionalText('instructions', 500)
  const slotId = typeof data.slotId === 'string' && UUID.test(data.slotId) ? data.slotId : ''
  if (!slotId) form.reject('slotId', 'Must be a valid UUID')
  else if (!ctx.store.slots.some(slot => slot.id === slotId && slot.machineId === order.machineId)) form.reject('slotId', 'Slot does not belong to the machine')
  if (prefix && Object.keys(form.errors).length) throw new MockHttpError(400, 'Dữ liệu gửi lên chưa hợp lệ.', Object.fromEntries(Object.entries(form.errors).map(([key, value]) => [`${prefix}${key}`, value])))
  form.done()
  return { slotId, type, instructions }
}

/** POST /work-orders with `tasks` (and the plan generator): adds the tasks of a new work order. */
export function addTasks(ctx: HandlerContext, order: MockWorkOrder, inputs: unknown, actorId: string | null) {
  if (inputs === undefined || inputs === null) return
  if (!Array.isArray(inputs) || inputs.length > 20) throw new MockHttpError(400, 'Dữ liệu gửi lên chưa hợp lệ.', { tasks: 'At most 20 tasks' })
  const parsed = inputs.map((input, index) => taskInput(ctx, order, input, `tasks[${index}].`))
  if (parsed.length && !canOperate(ctx.store, order.assigneeId)) throw new MockHttpError(400, 'ASSIGNEE_CANNOT_OPERATE: the assignee may not operate columns')
  for (const input of parsed) {
    if (ctx.store.workOrderTasks.some(task => task.workOrderId === order.id && task.slotId === input.slotId && task.type === input.type)) throw conflict('TASK_DUPLICATE: the slot already has a task of this type')
    ctx.store.workOrderTasks.push(newTask(ctx.now, order.id, input, actorId))
  }
}
function newTask(now: number, workOrderId: string, input: { slotId: string; type: TaskType; instructions: string | null }, actorId: string | null): MockTask {
  return { id: newId(), workOrderId, ...input, status: 'OPEN', removedCount: 0, skipReason: null, doneAt: null, doneById: null, manualDone: false, createdById: actorId, version: 0, createdAt: iso(now) }
}
/** Copies the task templates of a plan into the work order it generated. */
export function copyPlanTasks(store: MockStore, plan: MockPlan, order: MockWorkOrder, now: number) {
  for (const template of store.planTasks.filter(candidate => candidate.planId === plan.id)) {
    store.workOrderTasks.push(newTask(now, order.id, { slotId: template.slotId, type: template.type, instructions: template.instructions }, null))
  }
}
export function planTaskViews(store: MockStore, planId: string) {
  return store.planTasks.filter(task => task.planId === planId).map(task => ({ id: task.id, slotId: task.slotId, slotCode: store.slots.find(slot => slot.id === task.slotId)?.slotCode ?? '', type: task.type, instructions: task.instructions }))
}

function findTask(ctx: HandlerContext, order: MockWorkOrder): MockTask {
  const task = ctx.store.workOrderTasks.find(candidate => candidate.id === decode(ctx.params.taskId) && candidate.workOrderId === order.id)
  if (!task) throw notFound('Task not found')
  return task
}
const unfinished = (order: MockWorkOrder) => order.status !== 'DONE' && order.status !== 'CANCELLED'
function assigneeOnly(ctx: HandlerContext, order: MockWorkOrder) {
  if (order.assigneeId !== ctx.user!.id) throw notFound('Work order not found')
  if (order.status !== 'IN_PROGRESS') throw conflict(`WORK_ORDER_NOT_IN_PROGRESS: work order ${order.code} is ${order.status}`)
}
const visible = (ctx: HandlerContext, order: MockWorkOrder) => {
  if (order.assigneeId !== ctx.user!.id && !has(ctx, 'WORK_ORDER_READ_ALL')) throw notFound('Work order not found')
}

export const workOrderTaskRoutes: Route[] = [
  route('GET', '/work-orders/:id/tasks', 'any', ctx => {
    const order = findWorkOrder(ctx)
    visible(ctx, order)
    return ok(tasksOf(ctx.store, order.id).map(task => taskView(ctx.store, task, ctx.now)))
  }),
  route('POST', '/work-orders/:id/tasks', { permission: 'WORK_ORDER_MANAGE' }, ctx => {
    const order = findWorkOrder(ctx)
    if (!unfinished(order) || order.status === 'PENDING_REVIEW') throw conflict(`INVALID_WORK_ORDER_TRANSITION: cannot add a task to a work order that is ${order.status}`)
    const input = taskInput(ctx, order, ctx.body)
    if (!canOperate(ctx.store, order.assigneeId)) throw new MockHttpError(400, 'ASSIGNEE_CANNOT_OPERATE: the assignee may not operate columns')
    if (ctx.store.workOrderTasks.some(task => task.workOrderId === order.id && task.slotId === input.slotId && task.type === input.type)) throw conflict('TASK_DUPLICATE: the slot already has a task of this type')
    const task = newTask(ctx.now, order.id, input, ctx.user!.id)
    ctx.store.workOrderTasks.push(task)
    recordEvent(ctx.store, order, 'TASK_ADDED', ctx.user!.id, ctx.now, { details: eventDetails(ctx.store, task) })
    const view = taskView(ctx.store, task, ctx.now)
    return created({ task: view, requiresEmptyColumn: view.requiresEmptyColumn })
  }),
  route('PATCH', '/work-orders/:id/tasks/:taskId', { permission: 'WORK_ORDER_MANAGE' }, ctx => {
    const order = findWorkOrder(ctx)
    const task = findTask(ctx, order)
    const form = new Form(ctx.body, ['instructions', 'version'])
    const instructions = form.optionalText('instructions', 500)
    const version = form.integer('version', 0, Number.MAX_SAFE_INTEGER)
    form.done()
    if (version !== task.version) throw conflict('STALE_VERSION: the task was changed by someone else; read it again')
    const from = task.instructions ?? null
    Object.assign(task, { instructions, version: task.version + 1 })
    // As the backend: an instruction edit is an UPDATED event of the work order, with the task in its details.
    recordEvent(ctx.store, order, 'UPDATED', ctx.user!.id, ctx.now, { details: { ...eventDetails(ctx.store, task), from, to: instructions ?? null } })
    return ok(taskView(ctx.store, task, ctx.now))
  }),
  route('DELETE', '/work-orders/:id/tasks/:taskId', { permission: 'WORK_ORDER_MANAGE' }, ctx => {
    const order = findWorkOrder(ctx)
    const task = findTask(ctx, order)
    if (task.removedCount || ctx.store.maintenanceCommands.some(command => command.taskId === task.id)) throw conflict('TASK_IN_USE: bowls were removed or commands sent for this task')
    ctx.store.workOrderTasks = ctx.store.workOrderTasks.filter(candidate => candidate.id !== task.id)
    recordEvent(ctx.store, order, 'TASK_REMOVED', ctx.user!.id, ctx.now, { details: eventDetails(ctx.store, task) })
    return { status: 204, data: undefined }
  }),
  route('POST', '/work-orders/:id/tasks/:taskId/done', { permission: 'WORK_ORDER_EXECUTE' }, ctx => {
    const order = findWorkOrder(ctx)
    assigneeOnly(ctx, order)
    const task = findTask(ctx, order)
    if (task.status !== 'OPEN') throw conflict('TASK_CONDITION_NOT_MET: the task is not open')
    if (RESULT_TYPES.includes(task.type)) throw conflict('RESULT_REQUIRED: type the bowls taken out (POST .../result) to finish this task')
    const slot = ctx.store.slots.find(candidate => candidate.id === task.slotId)
    if (!conditionMet(ctx.store, task, slot, ctx.now)) throw conflict('TASK_CONDITION_NOT_MET: the column still needs work')
    Object.assign(task, { status: 'DONE', doneAt: iso(ctx.now), doneById: ctx.user!.id, manualDone: true, version: task.version + 1 })
    recordEvent(ctx.store, order, 'TASK_DONE', ctx.user!.id, ctx.now, { details: eventDetails(ctx.store, task) })
    return ok(taskView(ctx.store, task, ctx.now))
  }),
  // Đợt 4 (luồng staff) REMOVE_DAMAGED: check every bowl of the column first, say how many must go and what is wrong.
  route('POST', '/work-orders/:id/tasks/:taskId/inspection', { permission: 'WORK_ORDER_EXECUTE' }, ctx => {
    const order = findWorkOrder(ctx)
    assigneeOnly(ctx, order)
    const task = findTask(ctx, order)
    const form = new Form(ctx.body, ['count', 'note'])
    const count = form.integer('count', 0, 999)
    const note = form.text('note', 500)
    form.done()
    if (task.status !== 'OPEN') throw conflict('TASK_CONDITION_NOT_MET: the task is not open')
    if (task.type !== 'REMOVE_DAMAGED') throw conflict('INSPECTION_NOT_NEEDED: only a damaged-bowls task is inspected first')
    const slot = ctx.store.slots.find(candidate => candidate.id === task.slotId)
    const present = slot ? presentItems(ctx.store, slot.id!).filter(item => item.status !== 'RESERVED').length : 0
    if (count > present) throw new MockHttpError(400, 'Dữ liệu gửi lên chưa hợp lệ.', { count: `The column holds ${present} bowl(s)` })
    Object.assign(task, { inspectedCount: count, inspectionNote: note, version: task.version + 1 })
    recordEvent(ctx.store, order, 'NOTE', ctx.user!.id, ctx.now, { note: `Kiểm tra ngăn ${slot?.slotCode ?? ''}: ${count} hộp hỏng cần bỏ. ${note}`, details: eventDetails(ctx.store, task) })
    return ok(taskView(ctx.store, task, ctx.now))
  }),
  // Đợt 4 (luồng staff): after working the gates freely, the Staff types how many bowls came out; it is compared with
  // what the system expects (a difference needs a note), the bowls are written REMOVED from the column and the task is done.
  route('POST', '/work-orders/:id/tasks/:taskId/result', { permission: 'WORK_ORDER_EXECUTE' }, ctx => {
    const { store, now } = ctx
    const order = findWorkOrder(ctx)
    assigneeOnly(ctx, order)
    const task = findTask(ctx, order)
    const form = new Form(ctx.body, ['count', 'note'])
    const count = form.integer('count', 0, 999)
    const note = form.optionalText('note', 500)
    form.done()
    if (task.status !== 'OPEN') throw conflict('TASK_CONDITION_NOT_MET: the task is not open')
    if (!RESULT_TYPES.includes(task.type)) throw conflict('RESULT_NOT_NEEDED: this task is finished with "done"')
    const slot = store.slots.find(candidate => candidate.id === task.slotId)!
    if (slot.lowerOpen || slot.upperOpen || slot.columnOpen || slot.refillGateOpen) throw conflict(`COLUMN_OPEN: close every gate of slot ${slot.slotCode} first`)
    const removable = presentItems(store, slot.id!).filter(item => item.status !== 'RESERVED')
    if (count > removable.length) throw new MockHttpError(400, 'Dữ liệu gửi lên chưa hợp lệ.', { count: `The column holds ${removable.length} bowl(s)` })
    const expected = expectedOf(store, task, slot, now) ?? count
    if (count !== expected && !note) throw new MockHttpError(400, 'Dữ liệu gửi lên chưa hợp lệ.', { note: 'A note is required when the count differs from what was expected' })
    // Expired bowls come out first for an expiry task; otherwise from the head of the column.
    const ordered = task.type === 'REMOVE_EXPIRED' ? [...removable.filter(item => expired(item, now)), ...removable.filter(item => !expired(item, now))] : removable
    const reason = taskReason(task.type, order) ?? 'OTHER'
    for (const item of ordered.slice(0, count)) {
      const before = item.status
      setItemStatus(item, 'REMOVED', now)
      dropAllocation(store, item, now)
      item.removedAt = iso(now)
      history(store, item, 'REMOVE', now, { referenceId: task.id, performedBy: ctx.user!.id, reason: `${reason} (${order.code})`, statusBefore: before, statusAfter: 'REMOVED' })
    }
    Object.assign(task, {
      status: 'DONE', doneAt: iso(now), doneById: ctx.user!.id, manualDone: true, version: task.version + 1, removedCount: task.removedCount + count,
      reportedCount: count, expectedCount: expected, resultNote: note ?? null,
    })
    recordEvent(store, order, 'TASK_DONE', ctx.user!.id, now, { note: note ?? undefined, details: { ...eventDetails(store, task), reportedCount: count, expectedCount: expected } })
    return ok(taskView(store, task, now))
  }),
  route('POST', '/work-orders/:id/tasks/:taskId/skip', { permission: 'WORK_ORDER_EXECUTE' }, ctx => {
    const order = findWorkOrder(ctx)
    assigneeOnly(ctx, order)
    const task = findTask(ctx, order)
    const form = new Form(ctx.body, ['reason'])
    const reason = form.text('reason', 500)
    form.done()
    if (task.status !== 'OPEN') throw conflict('TASK_CONDITION_NOT_MET: the task is not open')
    Object.assign(task, { status: 'SKIPPED', skipReason: reason, version: task.version + 1 })
    recordEvent(ctx.store, order, 'TASK_SKIPPED', ctx.user!.id, ctx.now, { note: reason, details: eventDetails(ctx.store, task) })
    return ok(taskView(ctx.store, task, ctx.now))
  }),
  route('POST', '/work-orders/:id/tasks/:taskId/reopen', { permission: 'WORK_ORDER_EXECUTE' }, ctx => {
    const order = findWorkOrder(ctx)
    assigneeOnly(ctx, order)
    const task = findTask(ctx, order)
    if (task.status === 'OPEN' || (task.status === 'DONE' && !task.manualDone)) throw conflict('TASK_NOT_REOPENABLE: the task was met automatically')
    // Đợt 4: the bowls of a typed result are already written REMOVED; it is not undone.
    if (task.status === 'DONE' && typeof task.reportedCount === 'number') throw conflict('TASK_NOT_REOPENABLE: the bowls taken out were already recorded')
    Object.assign(task, { status: 'OPEN', skipReason: null, doneAt: null, doneById: null, manualDone: false, version: task.version + 1 })
    recordEvent(ctx.store, order, 'TASK_REOPENED', ctx.user!.id, ctx.now, { details: eventDetails(ctx.store, task) })
    return ok(taskView(ctx.store, task, ctx.now))
  }),
]

/** PUT /maintenance-plans/{id}/tasks body → the plan's templates (replaces them). */
function replacePlanTasks(ctx: HandlerContext, plan: MockPlan) {
  const form = new Form(ctx.body, ['tasks'])
  const data = ctx.body as Record<string, unknown>
  if (!Array.isArray(data.tasks) || data.tasks.length > 20) { form.reject('tasks', 'At most 20 tasks'); form.done() }
  form.done()
  const parsed = (data.tasks as unknown[]).map((input, index) => taskInput(ctx, plan, input, `tasks[${index}].`))
  const keys = parsed.map(input => `${input.slotId}|${input.type}`)
  if (new Set(keys).size !== keys.length) throw conflict('TASK_DUPLICATE: two templates for the same slot and type')
  ctx.store.planTasks = [...ctx.store.planTasks.filter(task => task.planId !== plan.id), ...parsed.map(input => ({ id: newId(), planId: plan.id, ...input }))]
}

// BE #164 (PLAN-1): the column task templates sent with the plan's create / PATCH.
planTemplates.tasks = (ctx, plan, tasks) => replacePlanTasks({ ...ctx, body: { tasks } }, plan)

workOrderTaskRoutes.push(route('PUT', '/maintenance-plans/:id/tasks', { permission: 'MAINTENANCE_PLAN_MANAGE' }, ctx => {
  const plan = ctx.store.maintenancePlans.find(candidate => candidate.id === decode(ctx.params.id))
  if (!plan) throw notFound('Maintenance plan not found')
  replacePlanTasks(ctx, plan)
  plan.updatedAt = iso(ctx.now)
  syncPlans(ctx.store, ctx.now)
  return ok(planView(ctx.store, plan, ctx.now))
}))
