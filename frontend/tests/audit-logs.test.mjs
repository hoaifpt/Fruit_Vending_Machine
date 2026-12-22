// A4 Nhật ký thao tác (GET /audit-logs, AUDIT_LOG_READ): URL filters and query (contract parameters only, Vietnam days,
// `to` exclusive), labels, links, before / after text, and the mock that plays the backend (ADMIN reads, STAFF 403,
// exact filters, newest first, 400 on a bad range).
import test from 'node:test'
import assert from 'node:assert/strict'
import { ApiError, configureClient } from '../src/api/client.ts'
import { auditLogsApi, authApi } from '../src/api/resources.ts'
import { createMockFetcher, parseSelection } from '../src/api/mock/fetcher.ts'
import { MOCK_ACCOUNTS, MOCK_PASSWORDS } from '../src/api/mock/seed.ts'
import {
  auditActionLabel, auditActorText, auditChangedKeys, auditEntityLabel, auditEntityPath, auditListQuery, auditOptions, auditRangeProblem,
  auditValueText, readAuditFilters, AUDIT_ACTION_LABELS, AUDIT_ENTITY_LABELS,
} from '../src/admin/audit-logs.ts'

const ID = '20000000-0000-0000-0000-000000000001'
const NOW = Date.parse('2026-12-08T03:00:00Z')

test('filters: junk dropped, UUIDs and days kept; query sends only contract parameters with Vietnam days', () => {
  const filters = readAuditFilters(new URLSearchParams(`action=ROLE_PERMISSIONS_CHANGED&entityType=Role;drop&entityId=${ID}&userId=nope&from=2026-12-01&to=2026-12-07&page=2&sort=x`))
  assert.deepEqual(filters, { action: 'ROLE_PERMISSIONS_CHANGED', entityType: '', entityId: ID, userId: '', from: '2026-12-01', to: '2026-12-07', page: 2 })
  assert.deepEqual(auditListQuery(filters, 20), {
    page: 2, size: 20, action: 'ROLE_PERMISSIONS_CHANGED', entityType: undefined, entityId: ID, userId: undefined,
    from: '2026-11-30T17:00:00.000Z', to: '2026-12-07T17:00:00.000Z',
  })
  assert.equal(auditRangeProblem({ from: '2026-12-07', to: '2026-12-01' }), '“Đến ngày” phải bằng hoặc sau “Từ ngày”.')
  assert.equal(auditRangeProblem({ from: '2026-12-07', to: '2026-12-07' }), '')
})

test('labels, actor, links, options and recorded states', () => {
  assert.equal(auditActionLabel('ROLE_PERMISSIONS_CHANGED'), 'Đổi quyền của vai trò')
  assert.equal(auditActionLabel('SOMETHING_NEW'), 'SOMETHING_NEW')
  assert.equal(auditEntityLabel('MAINTENANCE_PLAN'), 'Lịch bảo trì')
  assert.equal(auditActorText({ userId: null, userEmail: null, actor: 'system' }), 'Hệ thống')
  assert.equal(auditActorText({ userId: ID, userEmail: 'a@b.vn', actor: 'a@b.vn' }), 'a@b.vn')
  assert.equal(auditEntityPath({ entityType: 'Machine', entityId: ID }), `/admin/machines/${ID}`)
  assert.equal(auditEntityPath({ entityType: 'DispenseCommand', entityId: ID }), undefined)
  const options = auditOptions(AUDIT_ACTION_LABELS, 'FROM_URL')
  assert.deepEqual(options[0], { value: 'FROM_URL', label: 'FROM_URL' })
  assert.equal(options.length, Object.keys(AUDIT_ACTION_LABELS).length + 1)
  assert.equal(auditValueText(null), null)
  assert.equal(auditValueText({ a: 1 }), '{\n  "a": 1\n}')
  assert.deepEqual(auditChangedKeys({ status: 'ACTIVE', name: 'x' }, { status: 'MAINTENANCE', name: 'x', reason: 'R' }), ['status', 'reason'])
  assert.deepEqual(auditChangedKeys(null, null), [])
})

test('mock: ADMIN reads newest first with exact filters; STAFF 403; bad range 400', async () => {
  const state = { token: null }
  const fetcher = createMockFetcher(parseSelection('all'), { now: () => NOW, getSearch: () => '', realFetch: async () => { throw new Error('no network') } })
  configureClient({ baseUrl: '', fetcher, getToken: () => state.token, onUnauthorized: () => {} })
  const signIn = async account => { state.token = (await authApi.login({ email: MOCK_ACCOUNTS[account], password: MOCK_PASSWORDS[account] })).accessToken }

  await signIn('staff')
  await assert.rejects(auditLogsApi.list({ page: 0, size: 20 }), error => error instanceof ApiError && error.status === 403)

  await signIn('admin')
  const all = await auditLogsApi.list({ page: 0, size: 20 })
  assert.ok(all.totalElements >= 4)
  const times = all.content.map(log => Date.parse(log.createdAt))
  assert.deepEqual(times, [...times].sort((a, b) => b - a))
  assert.ok(all.content.some(log => log.userId === null && log.actor === 'system'))

  const roles = await auditLogsApi.list({ page: 0, size: 20, action: 'ROLE_PERMISSIONS_CHANGED' })
  assert.ok(roles.content.length >= 1 && roles.content.every(log => log.action === 'ROLE_PERMISSIONS_CHANGED' && log.entityType === 'Role'))
  const machine = all.content.find(log => log.entityType === 'Machine')
  const byEntity = await auditLogsApi.list({ page: 0, size: 20, entityType: 'Machine', entityId: machine.entityId })
  assert.ok(byEntity.content.every(log => log.entityId === machine.entityId))
  const none = await auditLogsApi.list({ page: 0, size: 20, from: new Date(NOW + 3_600_000).toISOString() })
  assert.equal(none.totalElements, 0)

  await assert.rejects(auditLogsApi.list({ page: 0, size: 20, from: '2026-12-08T00:00:00Z', to: '2026-12-07T00:00:00Z' }), error => error instanceof ApiError && error.status === 400)
  await assert.rejects(auditLogsApi.list({ page: 0, size: 20, entityId: 'nope' }), error => error instanceof ApiError && error.status === 400)
})

test('BE #137: every AuditAction and AuditEntityType of the contract has a Vietnamese label; new records link to their screen', async () => {
  const { readFile } = await import('node:fs/promises')
  const schema = await readFile(new URL('../src/api/schema.d.ts', import.meta.url), 'utf8')
  const union = name => [...new RegExp(`\\b${name}: ([^;]+);`).exec(schema)[1].matchAll(/"([^"]+)"/g)].map(match => match[1])
  const actions = union('AuditAction'), types = union('AuditEntityType')
  assert.ok(actions.length > 50 && types.length > 10)
  assert.deepEqual(actions.filter(code => !AUDIT_ACTION_LABELS[code]), [])
  assert.deepEqual(types.filter(code => !AUDIT_ENTITY_LABELS[code]), [])
  const id = '11111111-1111-4111-8111-111111111111'
  assert.equal(auditEntityPath({ entityType: 'WorkOrder', entityId: id }), `/admin/tickets/${id}`)
  assert.equal(auditEntityPath({ entityType: 'Alert', entityId: id }), `/admin/alerts/${id}`)
  assert.equal(auditEntityPath({ entityType: 'ProductBatch', entityId: id }), '/admin/batches')
  assert.equal(auditEntityPath({ entityType: 'RestockLine', entityId: id }), undefined)
})
