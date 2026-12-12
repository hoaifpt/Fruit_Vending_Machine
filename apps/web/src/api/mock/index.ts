// Single switch for the mock API. Loaded through a dynamic import from main.tsx, only when VITE_API_MOCK is set.
// What the tester enters is kept in this browser (IndexedDB, ./persist.ts) and read back on the next visit;
// "Đặt lại dữ liệu thử" (corner button, or window.__fvMock.resetData()) starts again from the seed.
import { configureClient } from '../client.ts'
import { createMockFetcher, isMockEnabled, parseSelection } from './fetcher.ts'
import type { MockControl, MockOptions, MockSelection } from './fetcher.ts'
import { clearSavedStore, createSaver, loadSavedStore } from './persist.ts'

function sessionStorageOrNull(): Storage | null {
  try { return window.sessionStorage } catch { return null }
}

/** Small corner badge: the data is fake and kept in this browser, with a reset. */
function showBadge(reset: () => Promise<void>, restored: boolean) {
  if (typeof document === 'undefined' || document.getElementById('fv-mock-badge')) return
  const badge = document.createElement('div')
  badge.id = 'fv-mock-badge'
  badge.setAttribute('role', 'note')
  badge.style.cssText = 'position:fixed;left:8px;bottom:8px;z-index:2147483000;display:flex;gap:6px;align-items:center;padding:4px 6px 4px 10px;'
    + 'border-radius:999px;background:rgba(30,30,30,.85);color:#fff;font:12px/1.4 system-ui,sans-serif;box-shadow:0 2px 8px rgba(0,0,0,.25)'
  const label = document.createElement('span')
  label.textContent = restored ? 'Dữ liệu thử (đã lưu trên trình duyệt)' : 'Dữ liệu thử (lưu trên trình duyệt)'
  const button = document.createElement('button')
  button.type = 'button'
  button.textContent = 'Đặt lại'
  button.title = 'Xoá dữ liệu đã nhập và quay về dữ liệu mẫu ban đầu'
  button.style.cssText = 'border:0;border-radius:999px;padding:2px 8px;background:#fff;color:#111;font:inherit;cursor:pointer'
  button.addEventListener('click', () => {
    if (!window.confirm('Xoá toàn bộ dữ liệu thử đã nhập và quay về dữ liệu mẫu ban đầu?')) return
    void reset()
  })
  badge.append(label, button)
  const attach = () => document.body.append(badge)
  if (document.body) attach()
  else window.addEventListener('DOMContentLoaded', attach, { once: true })
}

/** Plugs the mock into the API client. Returns the selection, or null when VITE_API_MOCK selects nothing. */
export async function installMock(raw: string | undefined, overrides: Partial<MockOptions> = {}): Promise<MockSelection | null> {
  const selection = parseSelection(raw)
  if (selection.unknown.length) console.warn(`[mock] Bỏ qua nhóm không hợp lệ: ${selection.unknown.join(', ')}`)
  if (!isMockEnabled(selection)) return null
  const browser = typeof window !== 'undefined'
  const saved = browser ? await loadSavedStore() : null
  let schedule = () => {}
  const fetcher = createMockFetcher(selection, {
    getSearch: () => (browser ? window.location.search : ''),
    storage: browser ? sessionStorageOrNull() : null,
    latencyMs: 150,
    initialStore: saved,
    afterRequest: () => schedule(),
    ...overrides,
  })
  const saver = createSaver(fetcher.store)
  schedule = saver.schedule
  const resetData = async () => {
    saver.stop()
    await clearSavedStore()
    try { window.sessionStorage.clear() } catch { /* no session storage */ }
    window.location.reload()
  }
  configureClient({ fetcher })
  if (browser) {
    // Save what is pending before the tab goes away.
    window.addEventListener('pagehide', () => void saver.flush())
    // Test controls change the data outside a request: save after them too.
    for (const [name, value] of Object.entries(fetcher.control)) {
      if (typeof value === 'function') (fetcher.control as unknown as Record<string, unknown>)[name] = (...args: unknown[]) => { const result = value(...args); saver.schedule(); return result }
    }
    document.addEventListener('visibilitychange', () => { if (document.visibilityState === 'hidden') void saver.flush() })
    const control = Object.assign(fetcher.control, { resetData })
    // Mock-only controls for e2e tests and demos, e.g. `window.__fvMock.raiseAlert()` makes a machine raise a new alert.
    ;(window as unknown as { __fvMock?: MockControl & { resetData: () => Promise<void> } }).__fvMock = control
    ;(window as typeof window & { __freshvendMock?: Pick<MockControl, 'payKioskOrder'> }).__freshvendMock = fetcher.control
    showBadge(resetData, !!saved)
  }
  console.info(`[mock] API giả đang bật: ${selection.all ? 'tất cả nhóm' : selection.groups.join(', ')}. ${saved ? 'Đã nạp lại dữ liệu thử lưu trên trình duyệt.' : 'Dữ liệu mẫu mới.'} Dữ liệu nhập vào được lưu trên trình duyệt (IndexedDB).`)
  return selection
}
