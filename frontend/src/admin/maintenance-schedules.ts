// Rules of screen O5 "Lịch bảo trì" (FE 7.3) that do not need React, unit-tested in tests/maintenance-schedules.test.mjs.
// API: /maintenance-plans of api-contract/api.yaml (backend #70, docs/maintenance-plans.md). A plan repeats a maintenance
// job at one machine every N days; the server keeps `nextDueDate` (a Vietnam calendar day), creates the MAINTENANCE work
// order `leadDays` before it (source SCHEDULE) and moves it after the work order is done (completion day + N) or cancelled
// (scheduled day + N). MAINTENANCE_PLAN_READ reads, MAINTENANCE_PLAN_MANAGE (ADMIN) changes; PATCH sends the `version`
// last read (stale → 409 STALE_VERSION). Plans are never deleted: they are deactivated and activated again.
// The calendar helpers below are shared with the revenue screens (business days in Vietnam).
import { ApiError } from '../api/client.ts'
import type { ChecklistItemInput, CreateMaintenancePlanBody, MaintenancePlan, MaintenancePlanListQuery, PlanChecklistItem, RepeatUnit, ReplaceChecklistBody, UpdateMaintenancePlanBody, WorkOrder, WorkOrderPriority } from '../api/resources.ts'
import { oneOf, uuidParam } from '../lib/table-query.ts'
import { ValidationError, errorCode } from './form-error.ts'

const DAY_MS = 86_400_000
/** Asia/Ho_Chi_Minh is UTC+7 all year (no DST). */
const VIETNAM_OFFSET_MS = 7 * 3_600_000

export const PLAN_LIMITS = { title: 200, instructions: 2000, minInterval: 1, maxInterval: 365, maxLead: 30 } as const
/** A due date this many days away or closer is "sắp đến hạn". */
export const DUE_SOON_DAYS = 3
export const DEFAULT_DUE_TIME = '17:00'

// ---- calendar days in Vietnam (`YYYY-MM-DD`)

/** Whether `value` is a real calendar date `YYYY-MM-DD` (no 31/02). */
export function isDateString(value: string | null | undefined): value is string {
  if (!value || !/^\d{4}-\d{2}-\d{2}$/.test(value)) return false
  const ms = Date.parse(`${value}T00:00:00Z`)
  return Number.isFinite(ms) && new Date(ms).toISOString().slice(0, 10) === value
}
/** The Vietnam calendar day of an instant (ms since epoch). */
export function vietnamDate(ms: number): string {
  return new Date(ms + VIETNAM_OFFSET_MS).toISOString().slice(0, 10)
}
/** The Vietnam calendar day of an ISO instant, or undefined. */
export function vietnamDateOf(instant: string | null | undefined): string | undefined {
  const ms = Date.parse(instant ?? '')
  return Number.isFinite(ms) ? vietnamDate(ms) : undefined
}
/** `date` plus `days` calendar days (crosses months, years and 29/02 correctly). */
export function addDays(date: string, days: number): string {
  return new Date(Date.parse(`${date}T00:00:00Z`) + days * DAY_MS).toISOString().slice(0, 10)
}
/**
 * `date` plus one repeat: a day, a week, or the same day next month / year by the calendar (31/01 → 28 or 29/02, the
 * last day of a shorter month; 29/02 → 28/02 next year).
 */
export function addPeriod(date: string, unit: RepeatUnit): string {
  if (unit === 'DAILY') return addDays(date, 1)
  if (unit === 'WEEKLY') return addDays(date, 7)
  const [year, month, day] = date.split('-').map(Number)
  const months = unit === 'MONTHLY' ? 1 : 12
  const target = new Date(Date.UTC(year, month - 1 + months, 1))
  const last = new Date(Date.UTC(target.getUTCFullYear(), target.getUTCMonth() + 1, 0)).getUTCDate()
  target.setUTCDate(Math.min(day, last))
  return target.toISOString().slice(0, 10)
}
/** Whole days from `from` to `to` (negative when `to` is earlier). */
export function daysBetween(from: string, to: string): number {
  return Math.round((Date.parse(`${to}T00:00:00Z`) - Date.parse(`${from}T00:00:00Z`)) / DAY_MS)
}
/** Start (00:00 Asia/Ho_Chi_Minh) of a Vietnam calendar day, as a UTC instant. */
export function dueInstant(date: string): string {
  return new Date(Date.parse(`${date}T00:00:00Z`) - VIETNAM_OFFSET_MS).toISOString()
}
/** `dd/MM/yyyy` of a calendar day (no time zone shift: it already is a Vietnam day). */
/** N9: plans that are on before switched-off ones, each group in the backend's order (due day first). */
export function activeFirst<T extends { active?: boolean }>(plans: readonly T[]): T[] {
  return [...plans.filter(plan => plan.active), ...plans.filter(plan => !plan.active)]
}

export function formatDay(date: string | null | undefined): string {
  return isDateString(date) ? `${date.slice(8, 10)}/${date.slice(5, 7)}/${date.slice(0, 4)}` : '—'
}

// ---- due state of a row

export type DueState = 'paused' | 'none' | 'overdue' | 'working' | 'today' | 'soon' | 'later'
export interface DueInfo { state: DueState; date?: string; days?: number }

/**
 * Where a plan stands as of `now`, from the server's nextDueDate and `overdue` (past due with no unfinished work order):
 * paused, overdue, past due but its work order is open ("working"), due today, soon (≤ DUE_SOON_DAYS days) or later.
 */
export function dueInfo(plan: Pick<MaintenancePlan, 'active' | 'nextDueDate' | 'overdue'>, now = Date.now()): DueInfo {
  if (!plan.active) return { state: 'paused' }
  const date = isDateString(plan.nextDueDate) ? plan.nextDueDate : undefined
  if (!date) return { state: 'none' }
  const days = daysBetween(vietnamDate(now), date)
  if (plan.overdue) return { state: 'overdue', date, days }
  if (days < 0) return { state: 'working', date, days }
  if (days === 0) return { state: 'today', date, days }
  return { state: days <= DUE_SOON_DAYS ? 'soon' : 'later', date, days }
}
/** Words for a due state (never colour alone). */
export function dueLabel(info: DueInfo): string {
  switch (info.state) {
    case 'paused': return 'Đã tắt'
    case 'none': return 'Chưa có ngày đến hạn'
    case 'overdue': return info.days !== undefined && info.days < 0 ? `Quá hạn ${-info.days} ngày, chưa có phiếu` : 'Quá hạn'
    case 'working': return `Quá hạn ${-(info.days ?? 0)} ngày · phiếu đang mở`
    case 'today': return 'Đến hạn hôm nay'
    case 'soon': return `Sắp đến hạn · còn ${info.days} ngày`
    case 'later': return `Còn ${info.days} ngày`
  }
}
/**
 * The repeat choices of the form: once a day, a week, a month or a year. Months and years follow the calendar
 * (`repeatUnit`, BE spec 9e); `intervalDays` is still sent with the nearest number of days for servers without it.
 */
export const REPEAT_OPTIONS = [
  { value: 'DAILY', label: 'Hàng ngày', days: 1 },
  { value: 'WEEKLY', label: 'Hàng tuần', days: 7 },
  { value: 'MONTHLY', label: 'Hàng tháng', days: 30 },
  { value: 'YEARLY', label: 'Hàng năm', days: 365 },
] as const satisfies readonly { value: RepeatUnit; label: string; days: number }[]
/** Fewest days between two repeats (a month can be 28 days): the lead must stay below it. */
const SHORTEST_DAYS: Readonly<Record<RepeatUnit, number>> = { DAILY: 1, WEEKLY: 7, MONTHLY: 28, YEARLY: 365 }
const repeatOption = (unit: string | null | undefined) => REPEAT_OPTIONS.find(option => option.value === unit)
/** The repeat of a plan: its `repeatUnit`, else the unit an older plan's interval matches (1, 7, 30, 365 days). */
export function repeatUnitOf(plan: Pick<MaintenancePlan, 'repeatUnit' | 'intervalDays'>): RepeatUnit | undefined {
  return repeatOption(plan.repeatUnit)?.value ?? REPEAT_OPTIONS.find(option => option.days === plan.intervalDays)?.value
}
/** "Hàng tháng" for a plan; an older plan with another interval reads "Mỗi N ngày". */
export function intervalText(plan: Pick<MaintenancePlan, 'repeatUnit' | 'intervalDays'>): string {
  return repeatOption(repeatUnitOf(plan))?.label ?? `Mỗi ${plan.intervalDays ?? '—'} ngày`
}
export const leadText = (days: number | undefined) => (days ? `tạo phiếu trước ${days} ngày` : 'tạo phiếu đúng ngày đến hạn')

// ---- list filters (URL)

/** GET /maintenance-plans filters; the order is fixed by the server (next due date first). */
export const SCHEDULE_FILTER_KEYS = ['machineId', 'active'] as const
export const SCHEDULE_ACTIVE_OPTIONS = [{ value: 'true', label: 'Đang bật' }, { value: 'false', label: 'Đã tắt' }]

export interface ScheduleFilters { machineId: string; active: '' | 'true' | 'false'; page: number }

/** Filters from the URL; values the contract would reject with a 400 (non-UUID id, non-boolean) are dropped. */
export function readScheduleFilters(params: URLSearchParams): ScheduleFilters {
  const page = Number(params.get('page') ?? '')
  return {
    machineId: uuidParam((params.get('machineId') ?? '').trim()),
    active: oneOf(params.get('active'), ['true', 'false']) as ScheduleFilters['active'],
    page: Number.isSafeInteger(page) && page > 0 ? page : 0,
  }
}
/** Query of GET /maintenance-plans: only parameters of the contract (no sort), absent when not in effect. */
export function scheduleListQuery(filters: ScheduleFilters, size: number): MaintenancePlanListQuery {
  return { page: filters.page, size, machineId: filters.machineId || undefined, active: filters.active ? filters.active === 'true' : undefined }
}

export const SCHEDULES_PATH = '/admin/maintenance-schedules'

// ---- availability

/** `missing`: the backend has no maintenance plans (404 on the path, or 405/501). */
export type SchedulesAvailability = 'missing' | 'forbidden' | 'unauthorized' | 'error'
export function schedulesAvailability(error: unknown): SchedulesAvailability {
  const status = error instanceof ApiError ? error.status : undefined
  if (status === 404 || status === 405 || status === 501) return 'missing'
  if (status === 403) return 'forbidden'
  if (status === 401) return 'unauthorized'
  return 'error'
}
export const SCHEDULES_MISSING = 'Chưa có dữ liệu lịch bảo trì: máy chủ chưa cung cấp chức năng lịch bảo trì. Tạm thời hãy tạo phiếu bảo trì thủ công ở mục Phiếu công việc.'

// ---- form

export interface ScheduleValues {
  machineId: string; title: string; instructions: string
  /** A RepeatUnit, or '' for an older plan that keeps its `intervalDays` (number text). */
  repeatUnit: string; intervalDays: string
  /** Text of the number input, validated to an integer. */
  leadDays: string
  /** `HH:mm`, local time in Vietnam. */
  dueTime: string
  priority: WorkOrderPriority | ''
  defaultAssigneeId: string
  /** `<input type="date">`: firstDueDate when creating (empty = today + interval), nextDueDate when editing. */
  dueDate: string
  [key: string]: string
}
export function newScheduleValues(): ScheduleValues {
  return { machineId: '', title: '', instructions: '', repeatUnit: 'WEEKLY', intervalDays: '', leadDays: '1', dueTime: DEFAULT_DUE_TIME, priority: 'NORMAL', defaultAssigneeId: '', dueDate: '' }
}
export function scheduleValues(plan: MaintenancePlan): ScheduleValues {
  return {
    machineId: plan.machineId ?? '', title: plan.title ?? '', instructions: plan.instructions ?? '', repeatUnit: repeatUnitOf(plan) ?? '', intervalDays: String(plan.intervalDays ?? ''),
    leadDays: String(plan.leadDays ?? 0), dueTime: plan.dueTime?.slice(0, 5) ?? DEFAULT_DUE_TIME, priority: plan.priority ?? 'NORMAL',
    defaultAssigneeId: plan.defaultAssignee?.id ?? '', dueDate: plan.nextDueDate ?? '',
  }
}

const integerIn = (raw: string, min: number, max: number): number | undefined => {
  const text = raw.trim()
  if (!/^\d{1,3}$/.test(text)) return undefined
  const value = Number(text)
  return value >= min && value <= max ? value : undefined
}
/** The interval as an integer 1..365, or undefined. */
export const parseInterval = (raw: string) => integerIn(raw, PLAN_LIMITS.minInterval, PLAN_LIMITS.maxInterval)
/** Days before the due date the work order is created: an integer 0..30, or undefined. */
export const parseLead = (raw: string) => integerIn(raw, 0, PLAN_LIMITS.maxLead)
/** Days sent as `intervalDays` and the fewest days between repeats, or undefined when no valid repeat is set. */
function repeatDays(values: Pick<ScheduleValues, 'repeatUnit' | 'intervalDays'>): { days: number; shortest: number; unit?: RepeatUnit } | undefined {
  const option = repeatOption(values.repeatUnit)
  if (option) return { days: option.days, shortest: SHORTEST_DAYS[option.value], unit: option.value }
  if (values.repeatUnit) return undefined
  const days = parseInterval(values.intervalDays)
  return days === undefined ? undefined : { days, shortest: days }
}
const TIME = /^([01]\d|2[0-3]):[0-5]\d$/
const PRIORITIES: readonly WorkOrderPriority[] = ['LOW', 'NORMAL', 'HIGH', 'URGENT']

/**
 * Client-side checks before POST / PATCH (the server checks again): machine (create), title, interval 1..365, lead 0..30
 * and below the interval, time HH:mm, a due day from today on (an unchanged one may already be past when editing).
 */
export function validateSchedule(values: ScheduleValues, now = Date.now(), current?: MaintenancePlan): Record<string, string> {
  const errors: Record<string, string> = {}
  if (!current && !uuidParam(values.machineId)) errors.machineId = 'Chọn máy cần bảo trì.'
  const title = values.title.trim()
  if (!title) errors.title = 'Nhập tên công việc bảo trì, ví dụ “Vệ sinh khay nhả hàng”.'
  else if (title.length > PLAN_LIMITS.title) errors.title = `Tối đa ${PLAN_LIMITS.title} ký tự.`
  if (values.instructions.trim().length > PLAN_LIMITS.instructions) errors.instructions = `Tối đa ${PLAN_LIMITS.instructions} ký tự.`
  const repeat = repeatDays(values)
  if (repeat === undefined) errors.repeatUnit = 'Chọn chu kỳ: hàng ngày, hàng tuần, hàng tháng hoặc hàng năm.'
  const lead = parseLead(values.leadDays)
  if (lead === undefined) errors.leadDays = `Nhập số ngày nguyên từ 0 đến ${PLAN_LIMITS.maxLead}.`
  else if (repeat !== undefined && lead >= repeat.shortest) errors.leadDays = repeat.shortest === 1 ? 'Lịch hàng ngày chỉ tạo phiếu đúng ngày (0).' : `Phải nhỏ hơn ${repeat.shortest} ngày.`
  if (!TIME.test(values.dueTime)) errors.dueTime = 'Chọn giờ hạn dạng HH:mm.'
  if (values.priority && !PRIORITIES.includes(values.priority)) errors.priority = 'Chọn mức ưu tiên.'
  // Backend #101: every plan has a default assignee (400 DEFAULT_ASSIGNEE_REQUIRED); it can be changed, not cleared.
  if (!values.defaultAssigneeId) errors.defaultAssigneeId = 'Chọn nhân viên nhận phiếu tạo từ lịch.'
  else if (!uuidParam(values.defaultAssigneeId)) errors.defaultAssigneeId = 'Chọn lại nhân viên nhận việc.'
  const unchanged = !!current && values.dueDate === current.nextDueDate
  if (current && !values.dueDate) errors.dueDate = 'Chọn ngày đến hạn kế tiếp.'
  else if (values.dueDate && !unchanged) {
    if (!isDateString(values.dueDate)) errors.dueDate = 'Ngày không hợp lệ.'
    else if (values.dueDate < vietnamDate(now)) errors.dueDate = 'Chọn từ hôm nay trở đi.'
  }
  return errors
}

/** Body of POST /maintenance-plans: required fields, optional ones only when filled in. */
export function createScheduleBody(values: ScheduleValues): CreateMaintenancePlanBody {
  const repeat = repeatDays(values)
  const body: CreateMaintenancePlanBody = { machineId: values.machineId, title: values.title.trim(), intervalDays: repeat?.days ?? 0, defaultAssigneeId: values.defaultAssigneeId }
  if (repeat?.unit) body.repeatUnit = repeat.unit
  const instructions = values.instructions.trim()
  if (instructions) body.instructions = instructions
  const lead = parseLead(values.leadDays)
  if (lead !== undefined) body.leadDays = lead
  if (TIME.test(values.dueTime)) body.dueTime = values.dueTime
  if (values.priority) body.priority = values.priority
  if (isDateString(values.dueDate)) body.firstDueDate = values.dueDate
  return body
}

/**
 * Body of PATCH /maintenance-plans/{id}: the version and only what changed (the machine never does). Cleared instructions
 * are sent as "", a removed default assignee as clearDefaultAssignee: true. `undefined` when nothing changed.
 */
export function updateScheduleBody(plan: MaintenancePlan, values: ScheduleValues): UpdateMaintenancePlanBody | undefined {
  const body: UpdateMaintenancePlanBody = { version: plan.version ?? 0 }
  const title = values.title.trim()
  if (title && title !== plan.title) body.title = title
  const instructions = values.instructions.trim()
  if (instructions !== (plan.instructions ?? '').trim()) body.instructions = instructions
  const repeat = repeatDays(values)
  if (repeat?.unit && repeat.unit !== repeatUnitOf(plan)) body.repeatUnit = repeat.unit
  if (repeat && repeat.days !== plan.intervalDays) body.intervalDays = repeat.days
  const lead = parseLead(values.leadDays)
  if (lead !== undefined && lead !== plan.leadDays) body.leadDays = lead
  if (TIME.test(values.dueTime) && values.dueTime !== plan.dueTime?.slice(0, 5)) body.dueTime = values.dueTime
  if (values.priority && values.priority !== plan.priority) body.priority = values.priority
  const assignee = uuidParam(values.defaultAssigneeId)
  if (assignee && assignee !== plan.defaultAssignee?.id) body.defaultAssigneeId = assignee
  if (isDateString(values.dueDate) && values.dueDate !== plan.nextDueDate) body.nextDueDate = values.dueDate
  return Object.keys(body).length > 1 ? body : undefined
}

/**
 * "Đến hạn" while typing a new plan: the chosen first due day, else today + interval (the server's default), and the day
 * its work order is created (due − lead). Undefined until the interval is valid.
 */
export function previewFirstDue(values: Pick<ScheduleValues, 'repeatUnit' | 'intervalDays' | 'leadDays' | 'dueDate'>, now = Date.now()): { due: string; createdOn: string; days: number } | undefined {
  const repeat = repeatDays(values)
  if (repeat === undefined) return undefined
  const today = vietnamDate(now)
  const due = isDateString(values.dueDate) ? values.dueDate : repeat.unit ? addPeriod(today, repeat.unit) : addDays(today, repeat.days)
  const lead = parseLead(values.leadDays) ?? 0
  const createdOn = addDays(due, -lead)
  return { due, createdOn: createdOn < today ? today : createdOn, days: daysBetween(today, due) }
}

// ---- errors

export type ScheduleAction = 'create' | 'update' | 'deactivate' | 'activate' | 'generate'
export const PLAN_STALE = 'Lịch này vừa được người khác sửa. Danh sách đã được tải lại; mở lại lịch để xem nội dung mới nhất rồi sửa lại.'
const CONFLICTS: Readonly<Record<string, string>> = {
  STALE_VERSION: PLAN_STALE,
  MACHINE_INACTIVE: 'Máy đang Ngừng hoạt động nên không đặt lịch hay tạo phiếu được. Bật máy (Hoạt động hoặc Bảo trì) rồi thử lại.',
  MAINTENANCE_PLAN_INACTIVE: 'Lịch đang tắt nên không tạo phiếu được. Bật lại lịch trước.',
  PLAN_HAS_OPEN_WORK_ORDER: 'Lịch đang có phiếu bảo trì chưa xong. Hoàn tất hoặc hủy phiếu đó trước khi tạo phiếu mới.',
  // Issue #134 (X5): a cancelled work order no longer holds the occurrence (generate-now re-creates it).
  OCCURRENCE_ALREADY_GENERATED: 'Lần đến hạn này đã có phiếu (đang làm hoặc đã xong). Lần sau hệ thống sẽ tự tạo phiếu.',
}

/** Vietnamese explanation of a 409 with the next step; a missing endpoint is explained; other errors keep their message. */
export function scheduleActionError(error: unknown, action: ScheduleAction): unknown {
  if (schedulesAvailability(error) === 'missing' && error instanceof ApiError && action !== 'generate') return new ApiError(error.status, SCHEDULES_MISSING)
  if (!(error instanceof ApiError) || error.status !== 409) return error
  const code = errorCode(error)
  if (code && CONFLICTS[code]) return new ApiError(409, CONFLICTS[code], error.fieldErrors)
  return new ApiError(409, 'Lịch vừa thay đổi ở nơi khác. Danh sách đã được tải lại; xem trạng thái mới nhất rồi thử lại.', error.fieldErrors)
}
/** Errors after which retrying the same dialog cannot help: close it and reload. */
export function isStaleSchedule(error: unknown, action: ScheduleAction): boolean {
  if (!(error instanceof ApiError) || error.status !== 409) return false
  const code = errorCode(error)
  return code === 'STALE_VERSION' || action === 'deactivate' || action === 'activate' || action === 'generate'
}

// ---- checklist template (backend #82, PUT /maintenance-plans/{id}/checklist)
// Replaces the whole template: 0..30 items in order, each `label` (≤ 200), `required` (default true) and `photoRequired`
// (default false). Every work order the plan generates from then on gets a copy; work orders already generated keep theirs.

export const CHECKLIST_LIMITS = { items: 30, label: 200 } as const

/** One row of the template editor; `key` only keeps React rows stable while moving them (never sent). */
export interface ChecklistDraftItem { key: string; label: string; required: boolean; photoRequired: boolean }

let draftKeys = 0
const nextKey = () => `item-${++draftKeys}`
export function newChecklistItem(): ChecklistDraftItem {
  return { key: nextKey(), label: '', required: true, photoRequired: false }
}
/** The plan's template in server order (by `position`), as editor rows. */
export function checklistDraft(items: readonly PlanChecklistItem[] | null | undefined): ChecklistDraftItem[] {
  return [...(items ?? [])]
    .sort((a, b) => (a.position ?? 0) - (b.position ?? 0))
    .map(item => ({ key: item.id ? `saved-${item.id}` : nextKey(), label: item.label ?? '', required: item.required ?? true, photoRequired: item.photoRequired ?? false }))
}

/** `items` moved one place up (-1) or down (+1); unchanged at the ends. */
export function moveChecklistItem<T>(items: readonly T[], index: number, delta: -1 | 1): T[] {
  const target = index + delta
  if (index < 0 || index >= items.length || target < 0 || target >= items.length) return [...items]
  const next = [...items]
  ;[next[index], next[target]] = [next[target], next[index]]
  return next
}

/** Field key of an item's label error (`checklist.<index>`), the same shape the server's list field errors take. */
export const checklistField = (index: number) => `checklist.${index}`

/** Client checks before the PUT: at most 30 items, each label not blank and at most 200 characters. */
export function validateChecklist(items: readonly Pick<ChecklistDraftItem, 'label'>[]): Record<string, string> {
  const errors: Record<string, string> = {}
  if (items.length > CHECKLIST_LIMITS.items) errors.checklist = `Tối đa ${CHECKLIST_LIMITS.items} mục; hãy bỏ bớt ${items.length - CHECKLIST_LIMITS.items} mục.`
  items.forEach((item, index) => {
    const label = item.label.trim()
    if (!label) errors[checklistField(index)] = `Nhập nội dung mục ${index + 1}, hoặc bỏ mục này.`
    else if (label.length > CHECKLIST_LIMITS.label) errors[checklistField(index)] = `Tối đa ${CHECKLIST_LIMITS.label} ký tự.`
  })
  return errors
}

/** Body of PUT /maintenance-plans/{id}/checklist: the items in order with label (trimmed), required and photoRequired only. */
export function checklistBody(items: readonly ChecklistDraftItem[]): { items: ChecklistItemInput[] } {
  return { items: items.map(item => ({ label: item.label.trim(), required: item.required, photoRequired: item.photoRequired })) }
}

/** Whether the edited template differs from the saved one (order, text, flags); an unchanged template is not sent. */
export function checklistChanged(saved: readonly PlanChecklistItem[] | null | undefined, items: readonly ChecklistDraftItem[]): boolean {
  return JSON.stringify(checklistBody(checklistDraft(saved)).items) !== JSON.stringify(checklistBody(items).items)
}

// ---- checklist of the work order generated in the same save
// The server generates the due work order inside POST / PATCH (Issue #101, `generatedWorkOrder`), before the sheet sends
// PUT /checklist; that work order would start without the template (later generations copy it). Until the check-in
// the sheet gives it the same items with PUT /work-orders/{id}/checklist.

const BEFORE_CHECK_IN = ['OPEN', 'ASSIGNED', 'ACCEPTED']

/** Id of the work order this save generated, while its checklist can still be replaced (before the check-in). */
export function generatedBeforeCheckIn(plan: Pick<MaintenancePlan, 'generatedWorkOrder'> | null | undefined): string | undefined {
  const order = plan?.generatedWorkOrder
  return order?.id && BEFORE_CHECK_IN.includes(order.status ?? '') ? order.id : undefined
}

export interface WorkOrderChecklistApi {
  get: (workOrderId: string) => Promise<WorkOrder>
  replaceChecklist: (workOrderId: string, body: ReplaceChecklistBody) => Promise<WorkOrder>
}

/**
 * Gives the work order the template's items (with its version) when it still differs and is before the check-in:
 * 'copied', 'same' (already has them) or 'started' (checked in meanwhile, left as it is).
 */
export async function copyChecklistToWorkOrder(api: WorkOrderChecklistApi, workOrderId: string, items: readonly ChecklistItemInput[]): Promise<'copied' | 'same' | 'started'> {
  const order = await api.get(workOrderId)
  if (!BEFORE_CHECK_IN.includes(order.status ?? '')) return 'started'
  const current = [...(order.checklist ?? [])].sort((a, b) => (a.position ?? 0) - (b.position ?? 0))
    .map(item => ({ label: (item.label ?? '').trim(), required: item.required ?? true, photoRequired: item.photoRequired ?? false }))
  if (JSON.stringify(current) === JSON.stringify(items)) return 'same'
  await api.replaceChecklist(workOrderId, { version: order.version!, items: [...items] })
  return 'copied'
}

/** Short summary of a plan's template for the list: "Chưa có checklist", "3 mục · 1 cần ảnh". */
export function checklistSummary(items: readonly Pick<PlanChecklistItem, 'photoRequired'>[] | null | undefined): string {
  const count = items?.length ?? 0
  if (!count) return 'Chưa có checklist'
  const photos = items!.filter(item => item.photoRequired).length
  return `${count} mục${photos ? ` · ${photos} cần ảnh` : ''}`
}

/** A 400 of the checklist PUT: field errors such as `items[2].label` go to that row (`checklist.2`). */
export function checklistFieldErrors(fieldErrors: Record<string, string>): Record<string, string> {
  const shown: Record<string, string> = {}
  for (const [field, message] of Object.entries(fieldErrors)) {
    const row = /^items\[(\d+)\]/.exec(field) ?? /^items\.(\d+)/.exec(field)
    if (row) shown[checklistField(Number(row[1]))] = /size|length|200/i.test(message) ? `Tối đa ${CHECKLIST_LIMITS.label} ký tự.` : /blank|empty|required|null/i.test(message) ? 'Nhập nội dung mục này.' : message
    else if (field === 'items') shown.checklist = /size|30/i.test(message) ? `Tối đa ${CHECKLIST_LIMITS.items} mục.` : message
  }
  return shown
}

/**
 * BE #164 (PLAN-1): the whole plan (fields, checklist and column tasks) is saved in one create / PATCH. Its errors: a
 * checklist row (`checklist[i].label`) goes beside that row, a column task code gets its sentence, the rest as before.
 */
export function planSaveError(error: unknown, action: 'create' | 'update', taskText?: (code: string) => string | undefined): unknown {
  if (error instanceof ApiError && error.status === 400) {
    const renamed = Object.fromEntries(Object.entries(error.fieldErrors).map(([field, message]) => [field.replace(/^checklist(?=[[.]|$)/, 'items'), message]))
    const rows = checklistFieldErrors(renamed)
    if (Object.keys(rows).length) return new ValidationError(rows)
  }
  const code = errorCode(error)
  const text = code ? taskText?.(code) : undefined
  if (text && error instanceof ApiError) return new ApiError(error.status, text)
  return scheduleActionError(error, action)
}

/**
 * Vietnamese explanation of a failed checklist PUT: a 400 naming items goes beside those rows (ValidationError), other
 * 400s get the limits, 403/404 the next step. 401 and network errors keep the client's message.
 */
export function describeChecklistError(error: unknown): unknown {
  if (!(error instanceof ApiError)) return error
  if (error.status === 400) {
    const rows = checklistFieldErrors(error.fieldErrors)
    if (Object.keys(rows).length) return new ValidationError(rows)
    return new ApiError(400, `Máy chủ không nhận checklist này: tối đa ${CHECKLIST_LIMITS.items} mục, mỗi mục 1–${CHECKLIST_LIMITS.label} ký tự. Kiểm tra lại rồi lưu lần nữa.`)
  }
  if (error.status === 403) return new ApiError(403, 'Tài khoản của bạn không có quyền sửa checklist của lịch bảo trì. Chỉ Quản trị viên được sửa.')
  if (error.status === 404) return new ApiError(404, 'Không tìm thấy lịch này nữa, hoặc máy chủ chưa hỗ trợ checklist mẫu. Tải lại danh sách rồi thử lại.')
  return scheduleActionError(error, 'update')
}
