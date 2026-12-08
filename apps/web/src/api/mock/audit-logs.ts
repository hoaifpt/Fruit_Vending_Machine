// Mock of the backend audit log (GET /audit-logs, AUDIT_LOG_READ): a few seeded rows of the kinds the services write, read
// with the backend's rules (exact action / entityType, UUID entityId / userId, from inclusive / to exclusive and after
// from, newest first, size 1..200). Validation messages are English with the code first, as the backend sends them.
import { MockHttpError, fixedPage, ok } from './http.ts'
import type { Route } from './handlers.ts'
import type { MockStore } from './seed.ts'
import type { components } from '../schema'

export type MockAuditLog = components['schemas']['AuditLogResponse']

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i
const auditId = (n: number) => `a0d17000-0000-4000-8000-${String(n).padStart(12, '0')}`

/** Seed rows, newest first once sorted: a role change, a plan created, a refund, an image, and two system changes. */
export function seedAuditLogs(nowMs: number, store: Pick<MockStore, 'users' | 'machines' | 'payments' | 'maintenancePlans' | 'products'>): MockAuditLog[] {
  const iso = (hours: number) => new Date(nowMs - hours * 3_600_000).toISOString()
  const admin = store.users[0]
  const by = { userId: admin.id, userEmail: admin.email, actor: admin.email, ipAddress: '203.0.113.10' }
  const system = { userId: null, userEmail: null, actor: 'system', ipAddress: null }
  const machine = store.machines[0]
  const payment = store.payments.find(candidate => candidate.status === 'REFUNDED') ?? store.payments[0]
  const plan = store.maintenancePlans[0]
  const product = store.products[0]
  const rows: MockAuditLog[] = [
    { id: auditId(1), action: 'ROLE_PERMISSIONS_CHANGED', entityType: 'Role', entityId: '10000000-0000-4000-8000-000000000002', ...by,
      oldValue: { permissions: ['INVENTORY_READ', 'MACHINE_READ'] }, newValue: { permissions: ['DASHBOARD_READ', 'INVENTORY_READ', 'MACHINE_READ'] }, createdAt: iso(2) },
    { id: auditId(2), action: 'MACHINE_MAINTENANCE_AUTO', entityType: 'Machine', entityId: machine.id!, ...system,
      oldValue: { status: 'ACTIVE' }, newValue: { status: 'MAINTENANCE', reason: 'DISPENSE_FAILED' }, createdAt: iso(5) },
    { id: auditId(3), action: 'PRICING_NEAR_EXPIRY_UPDATED', entityType: 'PRICING_SETTINGS', entityId: 'b0000000-0000-4000-8000-000000000001', ...by,
      oldValue: { enabled: false, percent: 30 }, newValue: { enabled: true, percent: 50 }, createdAt: iso(30) },
    { id: auditId(4), action: 'PRODUCT_IMAGE_UPDATED', entityType: 'Product', entityId: product.id!, ...by,
      oldValue: null, newValue: { contentType: 'image/jpeg', size: 182_340 }, createdAt: iso(50) },
  ]
  if (plan) rows.push({ id: auditId(5), action: 'MAINTENANCE_PLAN_CREATED', entityType: 'MAINTENANCE_PLAN', entityId: plan.id, ...by,
    oldValue: null, newValue: { title: plan.title, intervalDays: plan.intervalDays }, createdAt: iso(72) })
  if (payment) rows.push({ id: auditId(6), action: 'PAYMENT_LATE', entityType: 'Payment', entityId: payment.id!, ...system,
    oldValue: { status: 'PENDING' }, newValue: { status: 'SUCCESS', orderStatus: 'CANCELLED' }, createdAt: iso(96) })
  return rows
}

function instant(query: URLSearchParams, name: string): number | undefined {
  const value = query.get(name)
  if (!value) return undefined
  const at = Date.parse(value)
  if (Number.isNaN(at)) throw new MockHttpError(400, 'Dữ liệu gửi lên chưa hợp lệ.', { [name]: 'Must be an ISO-8601 instant' })
  return at
}

const pattern = (template: string) => new RegExp(`^${template}/?$`)

export const auditLogRoutes: Route[] = [
  { method: 'GET', pattern: pattern('/audit-logs'), policy: { permission: 'AUDIT_LOG_READ' }, handle: ctx => {
    const { query } = ctx
    for (const name of ['entityId', 'userId']) {
      const value = query.get(name)
      if (value && !UUID.test(value)) throw new MockHttpError(400, 'Dữ liệu gửi lên chưa hợp lệ.', { [name]: 'Must be a UUID' })
    }
    const from = instant(query, 'from')
    const to = instant(query, 'to')
    if (from !== undefined && to !== undefined && to <= from) throw new MockHttpError(400, 'INVALID_TIME_RANGE: to must be after from', { to: 'Must be after from' })
    const same = (name: string, value: string | null | undefined) => !query.get(name) || query.get(name) === value
    const rows = ctx.store.auditLogs
      .filter(log => same('action', log.action) && same('entityType', log.entityType) && same('entityId', log.entityId) && same('userId', log.userId))
      .filter(log => { const at = Date.parse(log.createdAt); return (from === undefined || at >= from) && (to === undefined || at < to) })
      .sort((a, b) => b.createdAt.localeCompare(a.createdAt) || b.id.localeCompare(a.id))
    return ok(fixedPage(rows, query, { defaultSize: 50, maxSize: 200 }))
  } },
]
