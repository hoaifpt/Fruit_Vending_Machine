// Thông báo: every notification of the signed-in admin on one page, newest first, paged, with filters kept in the URL
// ("Chưa đọc" / "Tất cả", type). The bell of the top bar stays as it is and links here ("Xem tất cả").
// Opening a row marks it read and goes to the page that handles it (same rules as the bell, ../notifications.ts).
// API: GET /notifications/me (unreadOnly, page, size; type: draft, BE spec 9f), POST /notifications/{id}/read,
// POST /notifications/me/read-all.
import { CheckCheck, X } from 'lucide-react'
import { useState } from 'react'
import { notificationsApi } from '../../api/resources.ts'
import type { Notification } from '../../api/resources.ts'
import { Button } from '../../components/ui/button.tsx'
import { NativeSelect } from '../../components/ui/input.tsx'
import { StatusBadge } from '../../components/ui/status-badge.tsx'
import { cn } from '../../lib/cn.ts'
import { formatDateTime } from '../../lib/format.ts'
import { navigate, useQueryParams } from '../../lib/router.ts'
import { activeFilterCount, clearFiltersPatch, sortParam } from '../../lib/table-query.ts'
import { notifyAlertsChanged } from '../alert-bell.ts'
import { DataTable, PAGE_SIZE, PageHead, Pagination } from '../kit.tsx'
import type { Column } from '../kit.tsx'
import {
  NOTIFICATION_FILTER_KEYS, NOTIFICATION_SORT_RULE, NOTIFICATION_TYPES, NOTIFICATION_TYPE_LABELS, notificationListQuery, notificationTarget,
  notificationHint, notificationTypeLabel, notificationWorkOrderLine, readNotificationFilters,
} from '../notifications.ts'
import { errorMessage, useApi } from '../useApi.ts'

const TYPE_OPTIONS = NOTIFICATION_TYPES.map(type => ({ value: type, label: NOTIFICATION_TYPE_LABELS[type] }))

function NotificationsPage() {
  const { params, update } = useQueryParams()
  const filters = readNotificationFilters(params)
  const state = useApi(signal => notificationsApi.mine(notificationListQuery(filters, PAGE_SIZE), signal), params.toString())
  const [readIds, setReadIds] = useState<ReadonlySet<string>>(new Set())
  const [problem, setProblem] = useState('')
  const rows = state.data?.content.map(row => (readIds.has(row.id ?? '') ? { ...row, read: true } : row))
  const filterCount = activeFilterCount([filters.type])
  const clear = () => update(clearFiltersPatch(NOTIFICATION_FILTER_KEYS.filter(key => key !== 'unread')))

  function open(notification: Notification) {
    const target = notificationTarget(notification)
    if (!notification.read && notification.id) {
      setReadIds(previous => new Set(previous).add(notification.id!))
      notificationsApi.read(notification.id).then(notifyAlertsChanged, notifyAlertsChanged)
    }
    if (target) navigate(target)
  }
  async function readAll() {
    setProblem('')
    try {
      await notificationsApi.readAll()
      notifyAlertsChanged()
      setReadIds(new Set())
      state.reload()
    } catch (error) {
      setProblem(`Không đánh dấu được (${errorMessage(error)}).`)
    }
  }

  const columns: Column<Notification>[] = [
    { head: 'Thông báo', cell: row => {
      const target = notificationTarget(row)
      const hint = notificationHint(row)
      const workOrder = notificationWorkOrderLine(row)
      return <button type="button" onClick={() => open(row)} disabled={!target && row.read}
        className="grid w-full gap-0.5 rounded-md text-left focus-visible:outline-2 focus-visible:outline-ring disabled:cursor-default"
        aria-label={`${row.read ? '' : 'Chưa đọc. '}${notificationTypeLabel(row)}: ${row.title}.${hint && target ? ` ${hint}.` : ''}`}>
        <span className={cn('flex items-start gap-2 break-words', row.read ? 'text-foreground' : 'font-semibold')}>
          <span aria-hidden="true" className={cn('mt-2 size-2 shrink-0 rounded-full', row.read ? 'bg-transparent' : 'bg-primary')} />{row.title}
        </span>
        {row.message && <span className="pl-4 text-[13px] text-muted-foreground">{row.message}</span>}
        {workOrder && <span className="pl-4 text-[13px] text-muted-foreground">{workOrder}</span>}
        {hint && target && <span className="pl-4 text-[13px] text-primary">{hint} →</span>}
      </button>
    } },
    { head: 'Loại', nowrap: true, cell: row => notificationTypeLabel(row) },
    { head: 'Mức độ', sortKey: 'severity', firstDirection: 'desc', cell: row => row.severity && row.severity !== 'INFO' ? <StatusBadge domain="alertSeverity" value={row.severity} /> : <span className="text-muted-foreground">Thông tin</span> },
    { head: 'Thời gian', sortKey: 'createdAt', firstDirection: 'desc', nowrap: true, cell: row => formatDateTime(row.createdAt) },
    { head: 'Đã đọc', nowrap: true, secondary: true, cell: row => row.read ? (row.readAt ? formatDateTime(row.readAt) : 'Đã đọc') : <span className="font-medium text-primary">Chưa đọc</span> },
  ]

  return <>
    <PageHead title="Thông báo"
      actions={<Button type="button" variant="outline" onClick={() => void readAll()}><CheckCheck aria-hidden="true" />Đánh dấu đã đọc hết</Button>} />
    {problem && <p role="alert" className="mb-3 text-[14px] text-destructive">{problem}</p>}
    <div role="group" aria-label="Bộ lọc" className="mb-4 flex flex-wrap items-center gap-x-5 gap-y-3 text-[13px]">
      <div className="flex items-center gap-2">
        <span id="notifications-quick" className="text-muted-foreground">Hiển thị</span>
        <div role="group" aria-labelledby="notifications-quick" className="flex gap-2">
          {([false, true] as const).map(value => <Button key={String(value)} type="button" size="sm" variant={filters.unread === value ? 'default' : 'outline'} aria-pressed={filters.unread === value}
            className="max-sm:h-11" onClick={() => update({ unread: value ? 'true' : undefined, page: undefined })}>{value ? 'Chưa đọc' : 'Tất cả'}</Button>)}
        </div>
      </div>
      <div className="flex items-center gap-2">
        <label htmlFor="notifications-type" className="text-muted-foreground">Loại</label>
        <NativeSelect id="notifications-type" value={filters.type} className="h-8 w-52 max-sm:h-11" onChange={event => update({ type: event.target.value, page: undefined })}>
          <option value="">Tất cả</option>
          {TYPE_OPTIONS.map(option => <option key={option.value} value={option.value}>{option.label}</option>)}
        </NativeSelect>
      </div>
      {filterCount > 0 && <Button type="button" variant="ghost" size="sm" className="max-sm:h-11" onClick={clear}><X aria-hidden="true" />Xóa bộ lọc ({filterCount})</Button>}
    </div>
    <DataTable state={state} rows={rows} rowKey={row => row.id ?? ''} caption="Danh sách thông báo"
      empty={filters.unread ? 'Không có thông báo chưa đọc khớp bộ lọc.' : filterCount ? 'Không có thông báo nào khớp bộ lọc. Hãy đổi hoặc xóa bộ lọc.' : 'Chưa có thông báo nào.'}
      sort={filters.sort} onSort={next => update({ sort: sortParam(next, NOTIFICATION_SORT_RULE), page: undefined })} columns={columns} />
    {state.data && <Pagination page={state.data.page} totalPages={state.data.totalPages} totalElements={state.data.totalElements} onPage={next => update({ page: String(next) })} />}
  </>
}

export default NotificationsPage
