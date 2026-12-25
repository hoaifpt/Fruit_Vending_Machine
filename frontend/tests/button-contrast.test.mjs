// Buttons never show text in (nearly) the colour of their own background. Two ways that went wrong before:
// a token pair too close (or a hover that fades the fill), and a container rule (DataTable `[&_a]:text-primary`)
// recolouring a link rendered as a Button, which made "Xem và duyệt" green on green.
import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { webFile } from './monorepo.mjs'

const read = path => readFileSync(webFile(path), 'utf8')
const css = read('src/styles/app.css')
const BLOCKS = { light: [css.match(/:root\s*\{([\s\S]*?)\n\}/)[1]], dark: [css.match(/\.dark\s*\{([\s\S]*?)\n\}/)[1], css.match(/:root\s*\{([\s\S]*?)\n\}/)[1]] }

/** Value of --ui-<name> in a theme (dark falls back to :root), following var(--ui-…) references. */
function token(theme, name) {
  for (const block of BLOCKS[theme]) {
    const found = block.match(new RegExp(`--ui-${name}:\\s*([^;]+);`))
    if (!found) continue
    const value = found[1].trim()
    const ref = value.match(/^var\(--ui-([a-z-]+)\)$/)
    return ref ? token(theme, ref[1]) : value
  }
  assert.fail(`thiếu token --ui-${name} (${theme})`)
}

/** WCAG relative luminance of an opaque `oklch(L C H)` colour, via OKLab and linear sRGB. */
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

// [background, text] of every button variant, at rest and on hover, plus the text links next to them.
const PAIRS = {
  'default': ['primary', 'primary-foreground'],
  'default:hover': ['primary-hover', 'primary-foreground'],
  'destructive': ['destructive', 'destructive-foreground'],
  'destructive:hover': ['destructive-hover', 'destructive-foreground'],
  'accent': ['highlight', 'highlight-foreground'],
  'accent:hover': ['highlight-hover', 'highlight-foreground'],
  'outline/secondary': ['accent', 'accent-foreground'],
  'outline:hover, confirm': ['status-success', 'status-success-foreground'],
  'ghost:hover': ['accent', 'accent-foreground'],
  'view': ['status-info', 'status-info-foreground'],
  'edit': ['status-warning', 'status-warning-foreground'],
  'ghost with words': ['status-neutral', 'status-neutral-foreground'],
  'destructive-ghost': ['background', 'destructive'],
  'destructive-outline': ['status-danger', 'status-danger-foreground'],
  'ghost': ['background', 'muted-foreground'],
  'ghost on card': ['card', 'muted-foreground'],
  'subtle text': ['background', 'subtle-foreground'],
  'subtle text on card': ['card', 'subtle-foreground'],
  'sidebar group': ['sidebar', 'subtle-foreground'],
  'body text': ['background', 'foreground'],
  'link': ['background', 'primary'],
  'link on card': ['card', 'primary'],
  'muted text': ['background', 'muted-foreground'],
  'muted text on muted': ['muted', 'muted-foreground'],
  'sidebar item at rest': ['sidebar', 'sidebar-foreground'],
  'sidebar current item': ['sidebar-active', 'sidebar-active-foreground'],
  'sidebar item': ['sidebar-accent', 'sidebar-foreground'],
}

test('every button variant keeps at least 4.5:1 text contrast, at rest and on hover, in light and dark', () => {
  for (const theme of ['light', 'dark']) {
    for (const [name, [bg, fg]] of Object.entries(PAIRS)) {
      const ratio = contrast(token(theme, bg), token(theme, fg))
      assert.ok(ratio >= 4.5, `${theme}/${name}: ${bg} + ${fg} chỉ ${ratio.toFixed(2)}:1`)
    }
  }
})

test('a filled button gets darker contrast on hover, never a faded fill', () => {
  for (const theme of ['light', 'dark']) {
    for (const fill of ['primary', 'destructive']) {
      const rest = contrast(token(theme, fill), token(theme, `${fill}-foreground`))
      const hover = contrast(token(theme, `${fill}-hover`), token(theme, `${fill}-foreground`))
      assert.ok(hover >= rest, `${theme}/${fill}: hover ${hover.toFixed(2)}:1 thấp hơn lúc thường ${rest.toFixed(2)}:1`)
    }
  }
})

test('each button variant names its own text colour and has no shadow or faded hover', () => {
  const source = read('src/components/ui/button.tsx')
  const variants = source.match(/variant:\s*\{([\s\S]*?)\n\s*\},/)[1]
  const entries = [...variants.matchAll(/^\s*'?([\w-]+)'?:\s*'([^']*)'/gm)]
  assert.ok(entries.length >= 6)
  for (const [, name, classes] of entries) {
    assert.match(classes, /(^|\s)text-(?!sm|xs|base|lg)[a-z-]+/, `${name}: thiếu màu chữ riêng`)
    assert.doesNotMatch(classes, /shadow-/, `${name}: nút phẳng, không đổ bóng`)
    assert.doesNotMatch(classes, /hover:bg-[a-z-]+\/\d+(\s|$)/, `${name}: hover làm nhạt nền, dùng token *-hover`)
  }
})

test('containers that colour plain links leave button-links alone, and Link keeps the button slot', () => {
  const table = read('src/components/ui/data-table.tsx')
  assert.doesNotMatch(table, /\[&_a\]:text-/, 'DataTable hộp màu mọi <a>, kể cả nút dạng liên kết')
  assert.match(table, /\[&_a:not\(\[data-slot\]\)\]:text-primary/)
  const kit = read('src/admin/kit.tsx')
  const link = kit.match(/export function Link\([\s\S]*?\n\}/)[0]
  assert.match(link, /\.\.\.rest/, 'Link phải chuyển tiếp data-slot từ Button asChild')
  assert.match(link, /<a \{\.\.\.rest\}/)
})

test('red buttons use the destructive variants instead of recolouring outline or ghost', () => {
  const offenders = []
  for (const file of ['src/admin/media-parts.tsx', 'src/admin/pages/CustomerReportDetailPage.tsx', 'src/admin/pages/MachineDetailPage.tsx', 'src/admin/pages/MachineKioskPairing.tsx', 'src/admin/pages/MaintenanceSchedulesPage.tsx']) {
    if (/variant="(outline|ghost)" className="[^"]*text-destructive/.test(read(file))) offenders.push(file)
  }
  assert.deepEqual(offenders, [])
})
