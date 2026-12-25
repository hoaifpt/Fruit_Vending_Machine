// Which screens the realtime channel concerns. A screen does not list its topics: useApi remembers the API paths its loader
// read (client.ts readsOf) and the table below says which changes touch them, so a new screen is live without extra code.
// Topics and who is told: api-contract/realtime.md §4.
import type { ApiRead } from '../api/client.ts'
import type { Change, RealtimeStatus } from '../api/realtime.ts'

export type LiveSignal = { type: 'changed'; change: Change } | { type: 'resync' }

let status: RealtimeStatus = 'off'
const listeners = new Set<(signal: LiveSignal) => void>()
export function onLive(listener: (signal: LiveSignal) => void): () => void {
  listeners.add(listener)
  return () => { listeners.delete(listener) }
}
export function emitLive(signal: LiveSignal): void { for (const listener of [...listeners]) listener(signal) }
export function liveStatus(): RealtimeStatus { return status }
export function setLiveStatus(next: RealtimeStatus): void { status = next }

/** One kind of change that touches a read; `id` / `machineId`: only that record / machine. */
interface Interest { topic: string; id?: string; machineId?: string }
type Rule = [path: RegExp, interests: (read: ApiRead, match: RegExpExecArray) => Interest[]]
const topics = (...names: string[]) => () => names.map(topic => ({ topic }))

const RULES: Rule[] = [
  // Choices of a combobox or a form: never changed under the user's hands.
  [/\/options$|\/restock-suggestions$/, () => []],
  [/^\/dashboard\/overview$/, topics('ORDER', 'PAYMENT', 'REFUND', 'ALERT', 'WORK_ORDER', 'MACHINE', 'INVENTORY', 'CUSTOMER_REPORT')],
  [/^\/reports\/sales\//, topics('ORDER', 'REFUND')],
  [/^\/orders$/, ({ machineId }) => [{ topic: 'ORDER', machineId }]],
  [/^\/orders\/([^/]+)$/, (_, [, id]) => [{ topic: 'ORDER', id }]],
  [/^\/payments$/, topics('PAYMENT')],
  [/^\/payments\/([^/]+)$/, (_, [, id]) => [{ topic: 'PAYMENT', id }]],
  [/^\/payment-webhook-logs$/, topics('WEBHOOK_LOG')],
  [/^\/refunds/, topics('REFUND')],
  [/^\/alerts$/, topics('ALERT')],
  // The alert names its work order and that work order's state.
  [/^\/alerts\/([^/]+)$/, (_, [, id]) => [{ topic: 'ALERT', id }, { topic: 'WORK_ORDER' }]],
  [/^\/notifications\/me/, topics('NOTIFICATION')],
  [/^\/work-orders(\/me)?$/, topics('WORK_ORDER')],
  [/^\/work-orders\/([^/]+)\/restock$/, (_, [, id]) => [{ topic: 'WORK_ORDER', id }, { topic: 'INVENTORY' }]],
  [/^\/work-orders\/([^/]+)/, (_, [, id]) => [{ topic: 'WORK_ORDER', id }]],
  // A plan shows its current work order.
  [/^\/maintenance-plans(\/upcoming)?$/, topics('MAINTENANCE_PLAN', 'WORK_ORDER')],
  [/^\/maintenance-plans\/([^/]+)/, (_, [, id]) => [{ topic: 'MAINTENANCE_PLAN', id }, { topic: 'WORK_ORDER' }]],
  [/^\/maintenance-commands/, ({ machineId }) => [{ topic: 'MAINTENANCE_COMMAND', machineId }]],
  [/^\/customer-reports$/, topics('CUSTOMER_REPORT')],
  [/^\/customer-reports\/([^/]+)$/, (_, [, id]) => [{ topic: 'CUSTOMER_REPORT', id }]],
  [/^\/machines$/, topics('MACHINE')],
  [/^\/machines\/([^/]+)$/, (_, [, id]) => [{ topic: 'MACHINE', id }]],
  [/^\/machines\/([^/]+)\/slots\/([^/]+)\/inventory\/summary$/, (_, [, machine, slot]) => [{ topic: 'INVENTORY', id: slot }, { topic: 'MACHINE', id: machine }]],
  [/^\/machines\/([^/]+)\/(slots|stock-map)$/, (_, [, id]) => [{ topic: 'MACHINE', id }, { topic: 'INVENTORY', machineId: id }]],
  [/^\/machines\/([^/]+)\/events$/, (_, [, id]) => [{ topic: 'MACHINE', id }, { topic: 'MAINTENANCE_COMMAND', machineId: id }]],
  [/^\/inventory(\/|$)/, ({ machineId }) => [{ topic: 'INVENTORY', machineId }]],
  // A batch shows its product's name and SKU, and how many of its boxes are loaded.
  [/^\/product-batches$/, topics('BATCH', 'PRODUCT', 'INVENTORY')],
  [/^\/products$/, topics('PRODUCT')],
  [/^\/users$/, topics('USER')],
  [/^\/audit-logs$/, topics('AUDIT_LOG')],
]

export function interestsOf(read: ApiRead): Interest[] {
  for (const [path, interests] of RULES) {
    const match = path.exec(read.path)
    if (match) return interests(read, match)
  }
  return []
}

/** Whether `change` may have touched one of the reads. A message without id or machineId means "any of them". */
export function concerns(change: Change, reads: readonly ApiRead[]): boolean {
  return reads.some(read => interestsOf(read).some(interest => interest.topic === change.topic
    && (!interest.id || !change.id || interest.id === change.id)
    && (!interest.machineId || !change.machineId || interest.machineId === change.machineId)))
}

/** Figures the server adds up from many rows (Tổng quan, Báo cáo doanh thu) are read at most every 10 s. */
const HEAVY = /^\/(dashboard|reports)\//
export const LIVE_GAP_MS = 1000
export const HEAVY_GAP_MS = 10_000
export function gapFor(reads: readonly ApiRead[]): number {
  return reads.some(read => HEAVY.test(read.path)) ? HEAVY_GAP_MS : LIVE_GAP_MS
}
