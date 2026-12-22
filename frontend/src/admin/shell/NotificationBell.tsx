// Đợt 2 (ĐX-8): notification bell of the top bar for every signed-in account (Admin and Staff). The number of unread
// notifications (GET /notifications/me/unread-count every 30 s, ../notification-bell.ts); opening it lists the newest
// (GET /notifications/me, "Chưa đọc" / "Tất cả", more pages on demand). Clicking one marks it read (POST
// /notifications/{id}/read) and opens the page that handles it (actionPath of the backend, ../notifications.ts).
// "Xem tất cả" opens the Thông báo page (every notification, filters), for the Admin.
// Requests are background ones (no top progress bar). Hidden for good when the endpoint is missing, on 401 or 403.
import { Bell, CheckCheck } from 'lucide-react'
import { useCallback, useEffect, useId, useRef, useState } from 'react'
import { markBackground } from '../../api/client.ts'
import { alertsApi, notificationsApi } from '../../api/resources.ts'
import type { Notification } from '../../api/resources.ts'
import { Button } from '../../components/ui/button.tsx'
import { Popover, PopoverContent, PopoverTrigger } from '../../components/ui/popover.tsx'
import { StatusBadge } from '../../components/ui/status-badge.tsx'
import { Tooltip, TooltipContent, TooltipTrigger } from '../../components/ui/tooltip.tsx'
import { cn } from '../../lib/cn.ts'
import { documentVisibility } from '../../lib/poller.ts'
import { navigate } from '../../lib/router.ts'
import { onAlertsChanged } from '../alert-bell.ts'
import { createNotificationBell } from '../notification-bell.ts'
import { settleNotifications } from '../notification-settle.ts'
import type { NotificationBell as Controller, NotificationBellSnapshot } from '../notification-bell.ts'
import {
  NOTIFICATIONS_PATH, NOTIFICATION_POLL_MS, notificationHint, notificationWorkOrderLine, notificationBadge, notificationBellLabel, notificationQuery, notificationTarget, notificationTime,
  notificationTypeLabel,
} from '../notifications.ts'
import { canOpen } from '../routes.ts'
import { errorMessage } from '../useApi.ts'
import { useSession } from '../useSession.ts'

const ANNOUNCE_DELAY_MS = 120
const settle = (signal: AbortSignal) => settleNotifications({ mine: notificationsApi.mine, read: notificationsApi.read, alert: alertsApi.get }, markBackground(signal))
/** The unread count once the notifications of finished work are out of it. */
async function loadUnread(signal: AbortSignal): Promise<{ unread: number }> {
  const { unread } = await notificationsApi.unreadCount(markBackground(signal))
  return { unread: unread > 0 ? Math.max(0, unread - await settle(signal)) : unread }
}

interface ListState { rows: Notification[]; page: number; totalPages: number; loading: boolean; error?: unknown }
const EMPTY_LIST: ListState = { rows: [], page: 0, totalPages: 0, loading: false }

export function NotificationBell() {
  const [snapshot, setSnapshot] = useState<NotificationBellSnapshot>({ status: 'loading', announcement: '', announcementSeq: 0 })
  const [open, setOpen] = useState(false)
  const [unreadOnly, setUnreadOnly] = useState(true)
  const [list, setList] = useState<ListState>(EMPTY_LIST)
  const controller = useRef<Controller | null>(null)
  const live = useRef<HTMLSpanElement>(null)
  const headingId = useId()
  const [now, setNow] = useState(() => Date.now())
  // "Xem tất cả" opens the Thông báo page, for whoever may open it (Admin).
  const { subject } = useSession()
  const canSeeAll = canOpen(subject, { page: 'notifications', permission: 'ALERT_READ' })

  useEffect(() => {
    const bell = createNotificationBell({
      load: loadUnread,
      intervalMs: NOTIFICATION_POLL_MS, onChange: setSnapshot, visibility: documentVisibility(),
    })
    controller.current = bell
    bell.start()
    const stop = onAlertsChanged(() => bell.refresh())
    return () => { stop(); bell.dispose(); controller.current = null }
  }, [])

  const { announcement, announcementSeq } = snapshot
  useEffect(() => {
    const region = live.current
    if (!region || !announcementSeq) return
    region.textContent = ''
    const timer = setTimeout(() => { region.textContent = announcement }, ANNOUNCE_DELAY_MS)
    return () => clearTimeout(timer)
  }, [announcement, announcementSeq])

  const load = useCallback(async (page: number, onlyUnread: boolean, append: boolean) => {
    setList(previous => ({ ...(append ? previous : EMPTY_LIST), loading: true, error: undefined }))
    try {
      const signal = new AbortController().signal
      if (page === 0 && onlyUnread) await settle(signal)
      const result = await notificationsApi.mine(notificationQuery(onlyUnread, page), markBackground(signal))
      setList(previous => ({ rows: append ? [...previous.rows, ...result.content] : result.content, page: result.page, totalPages: result.totalPages, loading: false }))
      setNow(Date.now())
    } catch (error) {
      setList(previous => ({ ...previous, loading: false, error }))
    }
  }, [])
  useEffect(() => { if (open) void load(0, unreadOnly, false) }, [open, unreadOnly, load])

  if (snapshot.status === 'off') return null
  const unread = snapshot.unread
  const label = notificationBellLabel(unread)

  async function go(notification: Notification) {
    const target = notificationTarget(notification)
    if (!notification.read) {
      setList(previous => ({ ...previous, rows: previous.rows.map(row => row.id === notification.id ? { ...row, read: true } : row) }))
      controller.current?.setUnread((unread ?? 1) - 1)
      notificationsApi.read(notification.id).then(() => controller.current?.refresh(), () => controller.current?.refresh())
    }
    setOpen(false)
    if (target) navigate(target)
  }
  async function readAll() {
    try {
      await notificationsApi.readAll()
      controller.current?.setUnread(0)
      void load(0, unreadOnly, false)
    } catch (error) {
      setList(previous => ({ ...previous, error }))
    }
  }

  return <>
    <span ref={live} className="sr-only" role="status" aria-live="polite" aria-atomic="true" />
    <Popover open={open} onOpenChange={setOpen}>
      <Tooltip>
        <TooltipTrigger asChild>
          <PopoverTrigger asChild>
            <Button variant="ghost" size="icon-sm" className="relative" aria-label={label} data-unread={unread ?? ''}>
              <Bell />
              {!!unread && <span aria-hidden="true" className="absolute -top-1 -right-1 grid h-4.5 min-w-4.5 place-items-center rounded-full bg-destructive px-1 text-[11px] leading-none font-semibold text-destructive-foreground tabular-nums">{notificationBadge(unread)}</span>}
            </Button>
          </PopoverTrigger>
        </TooltipTrigger>
        <TooltipContent>{label}</TooltipContent>
      </Tooltip>
      <PopoverContent aria-labelledby={headingId} className="w-96 max-w-[calc(100vw-1rem)]">
        <header className="flex items-center justify-between gap-3 border-b px-4 py-2.5">
          <h2 id={headingId} className="text-sm font-semibold">Thông báo</h2>
          <div className="flex items-center gap-1" role="group" aria-label="Lọc thông báo">
            {([true, false] as const).map(value => <Button key={String(value)} type="button" size="sm" variant={unreadOnly === value ? 'secondary' : 'ghost'} className="h-7 px-2 text-xs"
              aria-pressed={unreadOnly === value} onClick={() => setUnreadOnly(value)}>{value ? 'Chưa đọc' : 'Tất cả'}</Button>)}
          </div>
        </header>
        <div className="max-h-[min(60vh,440px)] overflow-y-auto px-2 py-2 text-[13px]">
          {list.error !== undefined && <p className="mx-2 mb-2! text-destructive" role="alert">
            Không tải được thông báo ({errorMessage(list.error)}).{' '}
            <Button type="button" variant="link" className="h-auto p-0 text-[13px]" onClick={() => void load(0, unreadOnly, false)}>Thử lại</Button>
          </p>}
          {list.loading && !list.rows.length && <p className="mx-2 text-muted-foreground">Đang tải thông báo…</p>}
          {!list.loading && list.error === undefined && !list.rows.length && <p className="mx-2 py-2 text-muted-foreground">
            {unreadOnly ? 'Không có thông báo chưa đọc.' : 'Chưa có thông báo nào.'}</p>}
          {list.rows.length > 0 && <ul className="grid gap-1" aria-label="Thông báo mới nhất">
            {list.rows.map(notification => {
              const target = notificationTarget(notification)
              const hint = notificationHint(notification)
              const workOrder = notificationWorkOrderLine(notification)
              return <li key={notification.id}>
                <button type="button" onClick={() => void go(notification)} disabled={!target && notification.read}
                  className={cn('grid w-full gap-0.5 rounded-md px-2.5 py-2 text-left hover:bg-muted focus-visible:outline-2 focus-visible:outline-ring disabled:cursor-default disabled:hover:bg-transparent', !notification.read && 'bg-primary/5')}
                  aria-label={`${notification.read ? '' : 'Chưa đọc. '}${notificationTypeLabel(notification)}: ${notification.title}.${hint ? ` ${hint}.` : ''}`}>
                  <span className="flex flex-wrap items-center gap-1.5 text-xs text-muted-foreground">
                    {!notification.read && <span aria-hidden="true" className="size-2 rounded-full bg-primary" />}
                    <span className="font-medium text-foreground">{notificationTypeLabel(notification)}</span>
                    {notification.severity !== 'INFO' && <StatusBadge domain="alertSeverity" value={notification.severity} />}
                    <span>· {notificationTime(notification.createdAt, now)}</span>
                  </span>
                  <span className={cn('break-words', !notification.read && 'font-medium')}>{notification.title}</span>
                  {notification.message && <span className="line-clamp-2 text-xs text-muted-foreground">{notification.message}</span>}
                  {workOrder && <span className="text-xs text-muted-foreground">{workOrder}</span>}
                  {hint && target && <span className="text-xs text-primary">{hint} →</span>}
                </button>
              </li>
            })}
          </ul>}
          {list.page + 1 < list.totalPages && <Button type="button" variant="link" className="mx-2 h-auto p-0 text-[13px]" disabled={list.loading}
            onClick={() => void load(list.page + 1, unreadOnly, true)}>{list.loading ? 'Đang tải…' : 'Xem thêm'}</Button>}
        </div>
        <footer className="flex items-center justify-between gap-2 border-t px-4 py-2 text-[13px]">
          {canSeeAll
            ? <Button type="button" variant="link" className="h-auto p-0 text-xs" onClick={() => { setOpen(false); navigate(NOTIFICATIONS_PATH) }}>
              Xem tất cả{unread ? ` · ${unread} chưa đọc` : ''}</Button>
            : <span className="text-xs text-muted-foreground">{unread === undefined ? '' : `${unread} chưa đọc`}</span>}
          <Button type="button" variant="ghost" size="sm" className="h-7 px-2 text-xs" disabled={!unread} onClick={() => void readAll()}><CheckCheck aria-hidden="true" />Đánh dấu đã đọc hết</Button>
        </footer>
      </PopoverContent>
    </Popover>
  </>
}
