// Decides when a screen reads its data again after the server said something changed, without React (tested with fake timers).
// Many changes in a row become few loads: one at a time, `gapMs` apart, and the last change is never lost.

export interface LiveTriggerOptions {
  /** One load. Resolve false when it failed and should be tried again. Must not reject. */
  run: () => Promise<boolean>
  /** Shortest time between the end of a load and the next one. */
  gapMs: () => number
  /** While true nothing is loaded (hidden tab, a dialog being filled in); looked at again every second. */
  blocked?: () => boolean
  now?: () => number
  setTimer?: (callback: () => void, ms: number) => unknown
  clearTimer?: (handle: unknown) => void
}
export interface LiveTrigger { poke(): void; dispose(): void }

/** Changes of one action arrive together (order, payment, stock): wait this long for the others. */
export const SETTLE_MS = 150
export const BLOCKED_RETRY_MS = 1000
export const FAILED_RETRY_MS = 5000
const MAX_RETRIES = 3

export function createLiveTrigger(options: LiveTriggerOptions): LiveTrigger {
  const now = options.now ?? (() => Date.now())
  const setTimer = options.setTimer ?? ((callback, ms) => setTimeout(callback, ms))
  const clearTimer = options.clearTimer ?? (handle => clearTimeout(handle as ReturnType<typeof setTimeout>))
  let timer: unknown = null
  let dirty = false
  let running = false
  let disposed = false
  let retries = 0
  let lastEnd = -Infinity

  function schedule(ms: number) {
    if (timer !== null || disposed) return
    timer = setTimer(() => { timer = null; void fire() }, ms)
  }
  const next = () => schedule(Math.max(SETTLE_MS, lastEnd + options.gapMs() - now()))
  async function fire() {
    if (disposed || running || !dirty) return
    if (options.blocked?.()) { schedule(BLOCKED_RETRY_MS); return }
    dirty = false; running = true
    const ok = await options.run().catch(() => false)
    running = false; lastEnd = now()
    if (disposed) return
    if (ok) retries = 0
    else if (retries < MAX_RETRIES) { retries += 1; dirty = true; schedule(FAILED_RETRY_MS); return }
    if (dirty) next()
  }
  return {
    poke() { retries = 0; dirty = true; if (!running) next() },
    dispose() { disposed = true; if (timer !== null) clearTimer(timer); timer = null },
  }
}
