import test from 'node:test'
import assert from 'node:assert/strict'
import { existsSync, readFileSync, readdirSync } from 'node:fs'
import { MONOREPO_ROOT } from './monorepo.mjs'
import { PERMISSIONS, ROLE_PERMISSIONS, can, permissionsOf, rolesWith } from '../src/admin/permissions.ts'
import { NAV, canOpen, homeFor, matchRoute, navFor } from '../src/admin/routes.ts'

const ADMIN_ONLY_ACTIONS = ['USER_READ', 'USER_WRITE', 'PERMISSION_MANAGE', 'PRODUCT_WRITE', 'MACHINE_WRITE', 'KIOSK_CREDENTIAL_MANAGE', 'PAYMENT_READ', 'PAYMENT_WEBHOOK_LOG_READ', 'PAYMENT_REFUND', 'REFUND_READ', 'REPORT_SALES_READ', 'WORK_ORDER_MANAGE', 'INVENTORY_LOAD_DIRECT', 'KIOSK_PAIRING_MANAGE', 'WORK_ORDER_REVIEW']
const STAFF_ACTIONS = ['PRODUCT_READ', 'MACHINE_READ', 'BATCH_READ', 'INVENTORY_READ', 'ORDER_READ']

const MIGRATIONS = 'backend/src/main/resources/db/migration/'
const ADMIN_ROLE_ID = '10000000-0000-0000-0000-000000000001'
const STAFF_ROLE_ID = '10000000-0000-0000-0000-000000000002'

/** SQL statements without comments; a semicolon inside a quoted text does not end one. */
function statements(sql) {
  return (sql.replaceAll(/'(?:[^']|'')*'|--[^\n]*/g, part => (part.startsWith('--') ? '' : part)).match(/(?:'(?:[^']|'')*'|[^';])+/g) ?? [])
    .map(statement => statement.trim()).filter(Boolean)
}

/**
 * Codes and role grants after every backend migration, replayed in version order: grants and revocations (V30, V34, V42, V43, V47).
 * A statement on role_permissions this does not understand fails the test. Null when the backend is not in the working tree.
 */
function backendSeed() {
  if (!MONOREPO_ROOT) return null
  const dir = `${MONOREPO_ROOT}/${MIGRATIONS}`
  if (!existsSync(dir)) return null
  const version = name => Number(name.match(/^V(\d+)__/)[1])
  const files = readdirSync(dir).filter(name => /^V\d+__.*\.sql$/.test(name)).sort((a, b) => version(a) - version(b))
  const byId = new Map()
  const granted = { [ADMIN_ROLE_ID]: new Set(), [STAFF_ROLE_ID]: new Set() }
  for (const file of files) {
    for (const statement of statements(readFileSync(dir + file, 'utf8'))) {
      if (/^INSERT INTO permissions\b/i.test(statement)) {
        for (const [, id, code] of statement.matchAll(/'(2000[0-9-]+)',\s*'([A-Z_]+)'/g)) byId.set(id, code)
        continue
      }
      const change = statement.match(/^(INSERT INTO|DELETE FROM) role_permissions\b/i)
      if (!change) continue
      const inserts = change[1].toUpperCase() === 'INSERT INTO'
      const pairs = [...statement.matchAll(/\(\s*'(1000[0-9-]+)',\s*'(2000[0-9-]+)'\s*\)/g)]
      if (inserts && pairs.length) {
        for (const [, role, id] of pairs) granted[role].add(byId.get(id))
        continue
      }
      // One role, and the codes named by IN (...) or = '...'; an INSERT ... SELECT without codes grants every permission.
      const roles = [...new Set(statement.match(/1000[0-9-]{32}/g))]
      const named = statement.match(/\bcode\s*(?:IN\s*\(([^)]*)\)|=\s*('[A-Z_]+'))/i)
      const codes = named ? (named[1] ?? named[2]).match(/[A-Z_]+/g) : inserts ? [...byId.values()] : null
      assert.ok(roles.length === 1 && granted[roles[0]] && codes, `${file}: unknown role_permissions statement: ${statement.slice(0, 120)}`)
      for (const code of codes) if (inserts) granted[roles[0]].add(code); else granted[roles[0]].delete(code)
    }
  }
  return { codes: [...byId.values()], admin: [...granted[ADMIN_ROLE_ID]], staff: [...granted[STAFF_ROLE_ID]] }
}

test('the codes are the UPPER_SNAKE permission codes of the backend migrations, STAFF grants included', () => {
  assert.equal(PERMISSIONS.length, 44, 'V30 adds INVENTORY_REMOVE_EXECUTE (#89)')
  for (const code of PERMISSIONS) assert.match(code, /^[A-Z][A-Z0-9_]{2,63}$/)
  for (const code of [...ADMIN_ONLY_ACTIONS, ...STAFF_ACTIONS]) assert.ok(PERMISSIONS.includes(code), code)
  const seed = backendSeed()
  if (seed) {
    assert.deepEqual([...PERMISSIONS].sort(), [...seed.codes].sort())
    assert.deepEqual([...ROLE_PERMISSIONS.STAFF].sort(), [...seed.staff].sort())
    assert.deepEqual([...ROLE_PERMISSIONS.ADMIN].sort(), [...seed.admin].sort())
  }
})
test('STAFF holds none of the ADMIN-only actions; ADMIN holds them all', () => {
  for (const action of ADMIN_ONLY_ACTIONS) {
    assert.equal(can(['STAFF'], action), false, `STAFF must not ${action}`)
    assert.equal(can(['ADMIN'], action), true, `ADMIN must ${action}`)
  }
})
test('STAFF reads products, machines and batches (creating one is ADMIN only), reads and changes inventory, reads orders', () => {
  for (const action of STAFF_ACTIONS) {
    assert.equal(can(['STAFF'], action), true, action)
    assert.equal(can(['ADMIN'], action), true, action)
  }
  assert.equal(can(['STAFF'], 'BATCH_CREATE'), false)
  assert.equal(can(['ADMIN'], 'BATCH_CREATE'), true)
})
test('a write code does not imply its read code, and no role means no permission', () => {
  assert.equal(can({ roles: ['ADMIN'], permissions: ['PRODUCT_WRITE'] }, 'PRODUCT_READ'), false)
  assert.equal(can({ roles: ['ADMIN'], permissions: ['INVENTORY_WRITE'] }, 'INVENTORY_READ'), false)
  assert.equal(permissionsOf([]).size, 0)
  assert.equal(can([], 'ORDER_READ'), false)
})
test('explicit permissions (future GET /auth/me) replace the role table and ignore unknown or old-style names', () => {
  const subject = { roles: ['ADMIN'], permissions: ['ORDER_READ', 'REPORT_READ', 'orders:read', 'users:manage'] }
  assert.equal(can(subject, 'ORDER_READ'), true)
  assert.equal(can(subject, 'USER_READ'), false)
  assert.deepEqual([...permissionsOf(subject)], ['ORDER_READ'])
})
test('rolesWith lists roles in a stable order', () => {
  assert.deepEqual(rolesWith('ORDER_READ'), ['ADMIN', 'STAFF'])
  assert.deepEqual(rolesWith('PAYMENT_READ'), ['ADMIN'])
})
test('route guard: STAFF typing an ADMIN URL is refused before the screen (and its API call) mounts', () => {
  for (const path of ['/admin/users', '/admin/payments', '/admin/payments/p-1', '/admin/webhook-logs', '/admin/webhook-logs/w-1']) {
    const route = matchRoute(path)
    assert.equal(canOpen(['STAFF'], route), false, path)
    assert.equal(canOpen(['ADMIN'], route), true, path)
  }
  // X4 (decided 2026-12-15): STAFF reads Tồn kho again (read-only, the machines of its open work orders).
  for (const path of ['/admin/machines', '/admin/machines/m-1', '/admin/products', '/admin/batches', '/admin/tickets', '/admin/tickets/t-1', '/admin/maintenance-schedules', '/admin/my-work', '/admin/inventory', '/admin/inventory/history']) {
    assert.equal(canOpen(['STAFF'], matchRoute(path)), true, path)
  }
  // Đợt 4: orders, alerts and customer reports are Admin screens; STAFF cannot open them even by link.
  for (const path of ['/admin/orders', '/admin/orders/o-1', '/admin/alerts', '/admin/alerts/a-1', '/admin/customer-reports', '/admin/customer-reports/r-1', '/admin/overview']) {
    assert.equal(canOpen(['STAFF'], matchRoute(path)), false, path)
    assert.equal(canOpen(['ADMIN'], matchRoute(path)), true, path)
  }
})
test('every nav item is governed by a held permission; nav and home follow the subject', () => {
  for (const item of NAV) assert.ok(rolesWith(item.permission).length > 0, item.to)
  assert.deepEqual(navFor({ roles: ['STAFF'], permissions: ['ORDER_READ'] }).map(item => item.to), ['/admin/orders'])
  assert.equal(homeFor({ roles: ['STAFF'], permissions: [] }), '/login')
  assert.equal(homeFor(['ADMIN']), '/admin/overview')
  // Without DASHBOARD_READ the overview is not offered: home is the first screen the account may open.
  assert.equal(homeFor({ roles: ['STAFF'], permissions: ['ORDER_READ'] }), '/admin/orders')
})

test('after sign-in, next is used only when the new account may open it', async () => {
  const { landingFor } = await import('../src/admin/routes.ts')
  assert.equal(landingFor(['ADMIN'], '/admin/payments?status=PAID'), '/admin/payments?status=PAID')
  // Someone else's ADMIN page left in next: a STAFF account lands on its own first screen, not on a 403.
  assert.equal(landingFor(['STAFF'], '/admin/payments?status=PAID'), '/admin/my-work')
  assert.equal(landingFor(['STAFF'], '/admin/users'), '/admin/my-work')
  assert.equal(landingFor(['STAFF'], '/admin/orders/o-1?tab=items'), '/admin/my-work')
  assert.equal(landingFor(['STAFF'], '/admin/tickets/t-1'), '/admin/tickets/t-1')
  // No route to check (alias, home, unknown screen): kept, AdminApp redirects or explains.
  assert.equal(landingFor(['STAFF'], '/staff'), '/staff')
  assert.equal(landingFor(['STAFF'], '/admin'), '/admin')
  assert.equal(landingFor(['STAFF'], null), '/admin/my-work')
  assert.equal(landingFor(['ADMIN'], null), '/admin/overview')
})
