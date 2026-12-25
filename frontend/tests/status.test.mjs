import test from 'node:test'
import assert from 'node:assert/strict'
import { globSync, readFileSync } from 'node:fs'
import { MONOREPO_ROOT, needsMonorepo, readMonorepoFile, webFile } from './monorepo.mjs'
import { STATUS_CATALOG, statusMeta } from '../src/lib/status.ts'

const enumsRoot = 'backend/src/main/java/com/fruitmachine/backend/'
const read = path => readMonorepoFile(path)
const readWeb = path => readFileSync(webFile(path), 'utf8')

/** Constant names of a Java enum, in declaration order. */
function javaEnum(path, name) {
  const body = read(path).match(new RegExp(`enum\\s+${name}\\s*\\{([^}]*)\\}`))
  assert.ok(body, `không tìm thấy enum ${name} trong ${path}`)
  return body[1].split(';')[0].replace(/\/\/.*$|\/\*[\s\S]*?\*\//gm, '').split(',').map(item => item.trim()).filter(Boolean)
}

const JAVA_SOURCES = {
  machine: ['machine/enums/MachineStatus.java', 'MachineStatus'],
  box: ['inventory/enums/InventoryStatus.java', 'InventoryStatus'],
  order: ['order/enums/OrderStatus.java', 'OrderStatus'],
  payment: ['payment/enums/PaymentStatus.java', 'PaymentStatus'],
  dispense: ['dispense/enums/DispenseStatus.java', 'DispenseStatus'],
  alert: ['alert/enums/AlertStatus.java', 'AlertStatus'],
  alertSeverity: ['alert/enums/AlertSeverity.java', 'AlertSeverity'],
  slot: ['machine/enums/SlotStatus.java', 'SlotStatus'],
  product: ['product/enums/ProductStatus.java', 'ProductStatus'],
  user: ['user/enums/UserStatus.java', 'UserStatus'],
  kioskCredential: ['machine/kiosk/enums/KioskCredentialStatus.java', 'KioskCredentialStatus'],
  allocation: ['order/enums/AllocationStatus.java', 'AllocationStatus'],
  inventoryTransactionType: ['inventory/enums/InventoryTransactionType.java', 'InventoryTransactionType'],
  maintenanceCommand: ['maintenance/enums/MaintenanceCommandStatus.java', 'MaintenanceCommandStatus'],
  customerReport: ['customerreport/enums/ReportStatus.java', 'ReportStatus'],
}
const keys = domain => Object.keys(STATUS_CATALOG[domain])

for (const [domain, [path, name]] of Object.entries(JAVA_SOURCES)) {
  test(`${domain} badges match backend enum ${name} exactly`, needsMonorepo(enumsRoot + path), () => {
    assert.deepEqual([...keys(domain)].sort(), javaEnum(enumsRoot + path, name).sort())
  })
}

test('connection badges match the connectivity values of docs/machine-health.md', needsMonorepo('docs/machine-health.md'), () => {
  // The "Kết nối (tính ra, không lưu)" block: one rule per line, the value after the condition (two spaces or more).
  const block = read('docs/machine-health.md').replaceAll('\r\n', '\n').match(/## Kết nối[^\n]*\n+```text\n([\s\S]*?)```/)
  assert.ok(block, 'docs/machine-health.md không còn mô tả các giá trị kết nối')
  const values = [...new Set(block[1].split('\n').map(line => line.match(/\s{2,}([A-Z][A-Z_]+)\b/)?.[1]).filter(Boolean))].sort()
  assert.deepEqual(values, ['NEVER_SEEN', 'OFFLINE', 'ONLINE', 'WARNING'])
  assert.deepEqual([...keys('connection')].sort(), values)
})

test('ticket badges match WorkOrderStatus, or the SRS vocabulary until that enum exists', () => {
  // Without the monorepo the SRS vocabulary is the reference, like a backend without the enum.
  const found = MONOREPO_ROOT ? globSync('**/WorkOrderStatus.java', { cwd: `${MONOREPO_ROOT}/${enumsRoot}` }) : []
  const expected = found.length
    ? javaEnum(enumsRoot + found[0].replaceAll('\\', '/'), 'WorkOrderStatus')
    : ['OPEN', 'ASSIGNED', 'ACCEPTED', 'IN_PROGRESS', 'PENDING_REVIEW', 'DONE', 'CANCELLED']
  // V33 (drafts/work-order-flow.d.ts) adds ACCEPTED; until the backend enum has it the FE goes ahead with it.
  const withV33 = new Set([...expected, 'ACCEPTED'])
  assert.deepEqual([...keys('ticket')].sort(), [...withV33].sort())
})

test('kiosk pairing code badges match the statuses KioskPairingService computes (#78)', needsMonorepo(enumsRoot + 'machine/kiosk/service/KioskPairingService.java'), () => {
  const source = read(enumsRoot + 'machine/kiosk/service/KioskPairingService.java')
  const line = source.split(/\r?\n/).find(text => /String status = /.test(text)) ?? ''
  const computed = [...line.matchAll(/"([A-Z_]+)"/g)].map(match => match[1])
  assert.deepEqual([...keys('kioskPairingCode')].sort(), [...new Set(computed)].sort())
})

test('the catalog covers exactly the agreed domains', () => {
  assert.deepEqual(Object.keys(STATUS_CATALOG).sort(), [...Object.keys(JAVA_SOURCES), 'connection', 'ticket', 'kioskPairingCode', 'slotState'].sort())
})

test('every status has a Vietnamese label, a mapped icon and a full explanation', () => {
  const component = readWeb('src/components/ui/status-badge.tsx')
  const iconMap = component.match(/const ICONS[^{]*\{([\s\S]*?)\n\}/)[1]
  for (const [domain, values] of Object.entries(STATUS_CATALOG)) {
    const labels = Object.values(values).map(meta => meta.label)
    assert.equal(new Set(labels).size, labels.length, `${domain}: hai trạng thái trùng nhãn`)
    for (const [value, meta] of Object.entries(values)) {
      assert.notEqual(meta.label, value, `${domain}.${value}: nhãn chưa dịch`)
      assert.match(iconMap, new RegExp(`\\b${meta.icon}:`), `${domain}.${value}: icon ${meta.icon} chưa được ánh xạ`)
      assert.match(meta.description, /^\p{Lu}.*\.$/u, `${domain}.${value}: câu giải thích phải là câu hoàn chỉnh`)
    }
  }
})

test('the same value is read in its own domain', () => {
  assert.equal(statusMeta('dispense', 'ACKNOWLEDGED').label, 'Máy đã nhận')
  assert.equal(statusMeta('alert', 'ACKNOWLEDGED').label, 'Đã tiếp nhận')
  assert.notEqual(statusMeta('box', 'DISPENSE_FAILED').description, statusMeta('order', 'DISPENSE_FAILED').description)
})

test('values the portal does not know are shown raw, in a neutral tone', () => {
  for (const value of ['NEW_STATE', 'constructor', '__proto__']) {
    const meta = statusMeta('order', value)
    assert.equal(meta.label, value)
    assert.equal(meta.tone, 'neutral')
    assert.equal(meta.icon, 'help')
  }
})

/** WCAG contrast of two `oklch(L C H)` colours, via OKLab and linear sRGB. */
function luminance(color) {
  const [l, c, h] = color.match(/oklch\(([^)]+)\)/)[1].trim().split(/\s+/).map(Number)
  const a = c * Math.cos(h * Math.PI / 180), b = c * Math.sin(h * Math.PI / 180)
  const cube = value => value ** 3
  const L = cube(l + 0.3963377774 * a + 0.2158037573 * b)
  const M = cube(l - 0.1055613458 * a - 0.0638541728 * b)
  const S = cube(l - 0.0894841775 * a - 1.291485548 * b)
  const clamp = value => Math.min(1, Math.max(0, value))
  return 0.2126 * clamp(4.0767416621 * L - 3.3077115913 * M + 0.2309699292 * S)
    + 0.7152 * clamp(-1.2684380046 * L + 2.6097574011 * M - 0.3413193965 * S)
    + 0.0722 * clamp(-0.0041960863 * L - 0.7034186147 * M + 1.707614701 * S)
}
const contrast = (x, y) => {
  const [hi, lo] = [luminance(x), luminance(y)].sort((p, q) => q - p)
  return (hi + 0.05) / (lo + 0.05)
}

test('every tone keeps at least 4.5:1 contrast in light and dark themes', () => {
  const css = readWeb('src/styles/app.css')
  const blocks = { light: css.match(/:root\s*\{([\s\S]*?)\n\}/)[1], dark: css.match(/\.dark\s*\{([\s\S]*?)\n\}/)[1] }
  const token = (block, name) => {
    const found = block.match(new RegExp(`--ui-status-${name}:\\s*(oklch\\([^)]+\\))`))
    assert.ok(found, `thiếu token --ui-status-${name}`)
    return found[1]
  }
  const tones = new Set(Object.values(STATUS_CATALOG).flatMap(values => Object.values(values).map(meta => meta.tone)))
  tones.add('neutral')
  for (const [theme, block] of Object.entries(blocks)) {
    for (const tone of tones) {
      const ratio = contrast(token(block, tone), token(block, `${tone}-foreground`))
      assert.ok(ratio >= 4.5, `${theme}/${tone}: tương phản ${ratio.toFixed(2)}:1`)
    }
  }
})

test('box wording: taking a box out is "Rút hộp" everywhere, a failed dispense is taken out through an incident work order', () => {
  assert.equal(statusMeta('box', 'REMOVED').label, 'Đã rút')
  assert.equal(statusMeta('inventoryTransactionType', 'REMOVE').label, 'Rút hộp')
  assert.match(statusMeta('box', 'DISPENSE_FAILED').description, /Tạo phiếu sự cố có việc “Rút hộp kẹt”/)
  assert.doesNotMatch(statusMeta('box', 'DISPENSE_FAILED').description, /gỡ hộp|rút hộp\./i)
  assert.doesNotMatch(statusMeta('inventoryTransactionType', 'ADJUSTMENT').description, /thủ công/)
  for (const domain of ['box', 'inventoryTransactionType']) {
    for (const meta of Object.values(STATUS_CATALOG[domain])) assert.doesNotMatch(`${meta.label} ${meta.description}`, /gỡ/i)
  }
})
