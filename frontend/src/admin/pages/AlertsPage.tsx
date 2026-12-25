// O2 Cảnh báo (FE 6.3): alerts raised by the backend for the machines, in the backend's order (CRITICAL, WARNING, INFO,
// then newest first; GET /alerts has no sort), with server-side filters kept on the URL. Without a status the list shows
// the alerts not closed yet (backend default OPEN + ACKNOWLEDGED); closed ones are listed with status RESOLVED. Staff and
// admins acknowledge an alert when they take it on and close it when it is fixed; both steps record who and when.
// No delete. On a backend without /alerts (404) the screen says there is no data yet. Refreshes every 30 s like the bell.
import { Check, CircleCheck } from 'lucide-react'
import { ApiError } from '../../api/client.ts'
import { alertsApi } from '../../api/resources.ts'
import type { Alert } from '../../api/resources.ts'
import { Button } from '../../components/ui/button.tsx'
import { FilterBar } from '../../components/ui/filter-bar.tsx'
import { formatDateTime } from '../../lib/format.ts'
import { useQueryParams } from '../../lib/router.ts'
import { activeFilterCount, clearFiltersPatch } from '../../lib/table-query.ts'
import { AcknowledgeDialog, HandledBy, ResolveSheet } from '../alert-parts.tsx'
import {
  ALERTS_MISSING, ALERT_DEFAULT_STATUS_LABEL, ALERT_FILTER_KEYS, ALERT_SEVERITIES, ALERT_STATUSES, ALERT_TYPES, ALERT_TYPE_LABELS, BELL_POLL_MS,
  alertHeadline, alertListQuery, alertPath, alertRangeInvalid, alertTypeLabel, alertsAvailability, canAcknowledge, canResolve, readAlertFilters,
} from '../alerts.ts'
import { Badge, DataTable, DateFilter, OpenButton, PAGE_SIZE, RowActionStack, PageHead, Pagination, SelectFilter, enumOptions, useDialog } from '../kit.tsx'
import type { Column } from '../kit.tsx'
import { useMachineOptions } from '../options.ts'
import { useApi } from '../useApi.ts'
import { useSession } from '../useSession.ts'

type Action = { kind: 'acknowledge' | 'resolve'; alert: Alert }
const isMissing = (error: unknown) => alertsAvailability(error) === 'missing'
const TYPE_OPTIONS = ALERT_TYPES.map(type => ({ value: type, label: ALERT_TYPE_LABELS[type] }))

function AlertsPage() {
  const { params, update } = useQueryParams()
  const filters = readAlertFilters(params)
  const { can } = useSession()
  const canWrite = can('ALERT_MANAGE')
  const machines = useMachineOptions()
  // A backend without /alerts answers 404: polling ends on that answer itself (no extra request), the screen explains.
  const state = useApi(signal => alertsApi.list(alertListQuery(filters, PAGE_SIZE), signal), params.toString(), { pollMs: BELL_POLL_MS, stopOn: isMissing })
  const missing = !state.data && !!state.error && isMissing(state.error)
  const action = useDialog<Action>()
  const rows = state.data?.content
  const forbidden = state.error instanceof ApiError && state.error.status === 403 && !rows
  const openOnly = filters.status === 'OPEN' && !filters.severity
  const criticalOpen = filters.status === 'OPEN' && filters.severity === 'CRITICAL'

  const columns: Column<Alert>[] = [
    { head: 'Mức độ', cell: alert => <Badge domain="alertSeverity" value={alert.severity} /> },
    { head: 'Cảnh báo', cell: alert => <span className="block max-w-[46ch] min-w-40 font-medium">{alertHeadline(alert)}</span> },
    { head: 'Máy · ngăn', cell: alert => <span className="grid gap-0.5 text-[13px]">
      <span className="font-mono">{alert.machineCode}</span>
      {alert.slotCode && <span>Ngăn {alert.slotCode}</span>}
      {alert.errorCode && <span className="font-mono text-xs text-muted-foreground break-all">{alert.errorCode}</span>}
    </span> },
    { head: 'Trạng thái', cell: alert => <span className="grid gap-1"><Badge domain="alert" value={alert.status} /><HandledBy alert={alert} />
      {alert.workOrderId && <span className="text-xs text-muted-foreground">Phiếu {alert.workOrderCode || 'công việc'}</span>}</span> },
    { head: 'Phát sinh lúc', nowrap: true, secondary: true, cell: alert => formatDateTime(alert.triggeredAt) },
    { head: 'Thao tác', cell: alert => {
      const what = `${alertTypeLabel(alert.type)} máy ${alert.machineCode}`
      return <RowActionStack>
        <OpenButton to={alertPath(alert.id)} label={`Chi tiết cảnh báo ${what}`}>Chi tiết</OpenButton>
        {canWrite && canResolve(alert) && canAcknowledge(alert) && <Button type="button" size="sm" variant="edit" className="max-sm:h-11" aria-label={`Xác nhận cảnh báo ${what}`}
          onClick={() => action.open({ kind: 'acknowledge', alert })}><Check aria-hidden="true" />Xác nhận</Button>}
        {canWrite && canResolve(alert) && <Button type="button" size="sm" variant="confirm" className="max-sm:h-11" aria-label={`Đóng cảnh báo ${what}`}
          onClick={() => action.open({ kind: 'resolve', alert })}><CircleCheck aria-hidden="true" />Đóng</Button>}
      </RowActionStack>
    } },
  ]

  const rangeInvalid = alertRangeInvalid(filters)
  if (missing) return <>
    <PageHead title="Cảnh báo" />
    <p role="status" className="rounded-lg border bg-muted/40 px-4 py-6 text-center text-muted-foreground">{ALERTS_MISSING}</p>
  </>

  return <>
    <PageHead title="Cảnh báo" />
    {!forbidden && <>
      <div className="mb-3 flex flex-wrap items-center gap-2 text-[13px]">
        <span id="alerts-quick" className="text-muted-foreground">Lọc nhanh</span>
        <div role="group" aria-labelledby="alerts-quick" className="flex flex-wrap gap-2">
          <Button type="button" size="sm" variant={openOnly ? 'default' : 'outline'} aria-pressed={openOnly} className="max-sm:h-11"
            onClick={() => update({ status: openOnly ? undefined : 'OPEN', severity: undefined })}>Đang mở, chưa ai tiếp nhận</Button>
          <Button type="button" size="sm" variant={criticalOpen ? 'default' : 'outline'} aria-pressed={criticalOpen} className="max-sm:h-11"
            onClick={() => update(criticalOpen ? { status: undefined, severity: undefined } : { status: 'OPEN', severity: 'CRITICAL' })}>Nghiêm trọng đang mở</Button>
        </div>
      </div>
      <FilterBar activeCount={activeFilterCount(ALERT_FILTER_KEYS.map(key => filters[key]))} onClear={() => update(clearFiltersPatch(ALERT_FILTER_KEYS))}>
        <SelectFilter label="Trạng thái" value={filters.status} empty={ALERT_DEFAULT_STATUS_LABEL} onChange={value => update({ status: value })} options={enumOptions('alert', ALERT_STATUSES)} />
        <SelectFilter label="Mức độ" value={filters.severity} onChange={value => update({ severity: value })} options={enumOptions('alertSeverity', ALERT_SEVERITIES)} />
        <SelectFilter label="Loại" value={filters.type} onChange={value => update({ type: value })} options={TYPE_OPTIONS} />
        <SelectFilter label="Máy" value={filters.machineId} onChange={value => update({ machineId: value })} options={machines} />
        <DateFilter label="Từ ngày" value={filters.from} onChange={value => update({ from: value })} />
        <DateFilter label="Đến ngày" value={filters.to} onChange={value => update({ to: value })} />
      </FilterBar>
      {rangeInvalid && <p role="alert" className="mb-3! text-[13px] text-destructive">“Đến ngày” đang trước “Từ ngày” nên chưa áp dụng ngày kết thúc. Hãy chọn lại.</p>}
    </>}
    <DataTable state={state} rows={rows} rowKey={alert => alert.id} caption="Danh sách cảnh báo"
      empty={activeFilterCount(ALERT_FILTER_KEYS.map(key => filters[key]))
        ? 'Không có cảnh báo khớp bộ lọc. Hãy đổi hoặc xóa bộ lọc.'
        : 'Không có cảnh báo nào đang xử lý. Hệ thống tạo cảnh báo khi nhiệt độ, kết nối, phần cứng hoặc hàng trong ngăn bất thường.'}
      columns={columns} />
    {state.data && <Pagination page={state.data.page} totalPages={state.data.totalPages} totalElements={state.data.totalElements} onPage={next => update({ page: String(next) })} />}
    {action.value?.kind === 'acknowledge' && <AcknowledgeDialog alert={action.value.alert} close={action.close} changed={state.reload} />}
    {action.value?.kind === 'resolve' && <ResolveSheet alert={action.value.alert} close={action.close} changed={state.reload} />}
  </>
}

export default AlertsPage
