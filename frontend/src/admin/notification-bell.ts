// Đợt 2 (ĐX-8): polling of the notification bell without React, tested with fake timers (tests/notifications.test.mjs).
// Polls GET /notifications/me/unread-count every 30 s while the tab is visible (one request at a time, createPoller);
// stopped for good on 401, 403 or a missing endpoint so it never spams a server that cannot answer. The list itself is
// read only when the bell is opened.
import { createPoller } from '../lib/poller.ts'
import type { Poller, Visibility } from '../lib/poller.ts'
import { alertsAvailability } from './alerts.ts'
import { unreadAnnouncement } from './notifications.ts'

export interface NotificationBellSnapshot {
  status: 'loading' | 'ready' | 'error' | 'off'
  unread?: number
  announcement: string
  announcementSeq: number
}
export interface NotificationBellOptions {
  load: (signal: AbortSignal) => Promise<{ unread: number }>
  intervalMs: number
  onChange: (snapshot: NotificationBellSnapshot) => void
  visibility?: Visibility
  setTimer?: (callback: () => void, ms: number) => unknown
  clearTimer?: (handle: unknown) => void
}
export interface NotificationBell {
  start(): void
  /** Count again now (after reading one, or when a screen changed something) and keep polling from there. */
  refresh(): void
  /** The count after the user read some: shown at once, without announcing. */
  setUnread(unread: number): void
  dispose(): void
  readonly snapshot: NotificationBellSnapshot
}

export function createNotificationBell(options: NotificationBellOptions): NotificationBell {
  let snapshot: NotificationBellSnapshot = { status: 'loading', announcement: '', announcementSeq: 0 }
  let poller: Poller | null = null
  let controller: AbortController | null = null
  let disposed = false
  const set = (next: NotificationBellSnapshot) => { snapshot = next; if (!disposed) options.onChange(next) }

  async function run(): Promise<boolean> {
    controller?.abort()
    const own = new AbortController()
    controller = own
    try {
      const { unread } = await options.load(own.signal)
      if (own.signal.aborted || disposed) return true
      const announcement = unreadAnnouncement(snapshot.unread, unread)
      set({ status: 'ready', unread, announcement: announcement || snapshot.announcement, announcementSeq: snapshot.announcementSeq + (announcement ? 1 : 0) })
      return true
    } catch (error) {
      if (own.signal.aborted || disposed) return true
      if (alertsAvailability(error) !== 'error') { set({ status: 'off', announcement: '', announcementSeq: snapshot.announcementSeq }); return false }
      set({ ...snapshot, status: 'error' })
      return true
    }
  }
  function startPoller() {
    poller?.dispose()
    poller = createPoller({ intervalMs: options.intervalMs, run, visibility: options.visibility, setTimer: options.setTimer, clearTimer: options.clearTimer })
    poller.start()
  }
  return {
    start() { if (!disposed && !poller) startPoller() },
    refresh() { if (!disposed && snapshot.status !== 'off') startPoller() },
    setUnread(unread) { if (!disposed && snapshot.status !== 'off') set({ ...snapshot, status: 'ready', unread: Math.max(0, unread) }) },
    dispose() { disposed = true; poller?.dispose(); controller?.abort() },
    get snapshot() { return snapshot },
  }
}
