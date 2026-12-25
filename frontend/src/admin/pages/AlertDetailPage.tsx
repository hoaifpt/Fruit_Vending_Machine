// O2 Chi tiết cảnh báo (FE 6.3): what happened (type, error code), where (machine, slot: one click each), what to do
// next, and who acknowledged and closed it, with the note. Acknowledge / close from here too; "Mở phiếu" opens a work
// order with POST /alerts/{alertId}/work-orders, and a work order already handling the alert is one click away.
// API: GET /alerts/{id} of api-contract/api.yaml (ALERT_READ).
import { Server } from 'lucide-react'
import { ApiError } from '../../api/client.ts'
import { alertsApi } from '../../api/resources.ts'
import { Button } from '../../components/ui/button.tsx'
import { formatDateTime } from '../../lib/format.ts'
import { AcknowledgeDialog, AlertWorkOrderButton, HandledBy, OpenTicketButton, ResolveSheet } from '../alert-parts.tsx'
import type { DetailFailure } from '../alerts.ts'
import { ALERTS_MISSING, ALERTS_PATH, ALERT_NOT_FOUND, alertDetailText, alertText, alertTypeHint, detailFailure, alertTypeLabel, canAcknowledge, canResolve, machinePath } from '../alerts.ts'
import { Badge, ErrorState, Link, Loading, OpenButton, PageHead, useDialog } from '../kit.tsx'
import { inventoryMapPath } from '../order-detail.ts'
import { FAULT_CODES, describeFault } from '../telemetry.ts'
import { HEADING, HINT, PANEL } from '../payment-parts.tsx'
import { useApi } from '../useApi.ts'
import { newRestockPath } from '../tickets.ts'
import { useSession } from '../useSession.ts'

const BACK = { to: ALERTS_PATH, label: 'Danh sách cảnh báo' }

/** The alert could not be shown: unknown id, or no alerts endpoint at all (see detailFailure). */
class AlertUnavailable extends Error {
  readonly kind: DetailFailure
  constructor(kind: DetailFailure) { super(kind === 'missing' ? ALERTS_MISSING : ALERT_NOT_FOUND); this.kind = kind }
}

/** GET /alerts/{id}; on 404 one GET /alerts?size=1 tells an unknown id from a backend without the alerts path. */
async function loadAlert(alertId: string, signal: AbortSignal) {
  try { return await alertsApi.get(alertId, signal) } catch (error) {
    const code = error instanceof ApiError ? error.status : undefined
    if (code === 405 || code === 501) throw new AlertUnavailable('missing')
    if (code === 400) throw new AlertUnavailable('not-found')
    if (code !== 404) throw error
    let probe: unknown
    try { await alertsApi.list({ page: 0, size: 1 }, signal) } catch (listError) { probe = listError }
    throw new AlertUnavailable(detailFailure(probe))
  }
}

function AlertDetailPage({ alertId }: { alertId: string }) {
  const { can } = useSession()
  const canWrite = can('ALERT_MANAGE'), canMachines = can('MACHINE_READ'), canInventory = can('INVENTORY_READ'), canTicket = can('WORK_ORDER_MANAGE')
  const state = useApi(signal => loadAlert(alertId, signal), alertId)
  const action = useDialog<'acknowledge' | 'resolve'>()
  const alert = state.data

  if (state.error && !alert) {
    if (state.error instanceof AlertUnavailable) return <>
      <PageHead title={state.error.kind === 'missing' ? 'Chưa có dữ liệu cảnh báo' : 'Không tìm thấy cảnh báo'} back={BACK} />
      <div role="alert" className="px-4 py-10 text-center text-muted-foreground">
        <p>{state.error.message}</p>
        <p className="mt-3!"><Button asChild variant="outline" size="sm"><Link to={BACK.to}>Về danh sách cảnh báo</Link></Button></p>
      </div>
    </>
    return <><PageHead title="Cảnh báo" back={BACK} /><ErrorState error={state.error} retry={state.reload} /></>
  }
  if (!alert) return <><PageHead title="Cảnh báo" back={BACK} /><Loading label="Đang tải cảnh báo…" rows={6} /></>

  const machine = machinePath(alert.machineId)
  const knownCode = alert.errorCode && Object.hasOwn(FAULT_CODES, alert.errorCode) ? describeFault(alert.errorCode).title : ''
  return <>
    <PageHead title={`${alertTypeLabel(alert.type)} · máy ${alert.machineCode}`} back={BACK}
      status={<><Badge domain="alertSeverity" value={alert.severity} /><Badge domain="alert" value={alert.status} /></>}
      subtitle={<>{alertDetailText(alert) ? <>{alertDetailText(alert)} · </> : null}Phát sinh {formatDateTime(alert.triggeredAt)}</>}
      actions={<>
        {canWrite && canResolve(alert) && <Button type="button" onClick={() => action.open('resolve')}>Đóng cảnh báo</Button>}
        {canWrite && canResolve(alert) && canAcknowledge(alert) && <Button type="button" variant="outline" onClick={() => action.open('acknowledge')}>Xác nhận</Button>}
        {canMachines && machine && <Button asChild variant="outline"><Link to={machine}><Server aria-hidden="true" />Mở máy</Link></Button>}
      </>} />
    <div className="grid gap-x-5 lg:grid-cols-2">
      <section className={PANEL} aria-labelledby="alert-info">
        <h2 id="alert-info" className={HEADING}>Thông tin cảnh báo</h2>
        <dl className="grid grid-cols-[minmax(0,auto)_minmax(0,1fr)] gap-x-4 gap-y-2.5 text-[14px] [&_dt]:text-muted-foreground">
          {/* Severity, status, type, machine and time are in the head. */}
          {alert.errorCode && <><dt>Mã lỗi</dt><dd><span className="font-mono break-all">{alert.errorCode}</span>{knownCode ? <span className="block text-[13px] text-muted-foreground">{knownCode}</span> : null}</dd></>}
          <dt>Chi tiết</dt><dd className="whitespace-pre-wrap break-words">{alertText(alert.message) || '—'}</dd>
          {alert.slotCode && <><dt>Ngăn</dt><dd>Ngăn {alert.slotCode}</dd></>}
          {/* While open, the handling card names the work order. */}
          {alert.workOrderId && alert.status === 'RESOLVED' && <><dt>Phiếu công việc</dt><dd>{alert.workOrderCode || '—'}</dd></>}
        </dl>
        {((alert.slotCode && canInventory) || (alert.workOrderId && alert.status === 'RESOLVED')) && <div className="mt-4 flex flex-wrap gap-2">
          {alert.slotCode && canInventory && <OpenButton to={inventoryMapPath(alert.machineId, alert.slotId ?? undefined)} label={`Xem ngăn ${alert.slotCode} trên sơ đồ`}>Xem ngăn</OpenButton>}
          {alert.status === 'RESOLVED' && <AlertWorkOrderButton alert={alert} />}
        </div>}
      </section>
      <section className={PANEL} aria-labelledby="alert-handling">
        <h2 id="alert-handling" className={HEADING}>Xử lý</h2>
        {alert.status !== 'RESOLVED' && <p className={HINT}><strong className="font-medium text-foreground">Việc cần làm: </strong>{alertTypeHint(alert.type)}</p>}
        <HandledBy alert={alert} withNote className="mb-4 text-[14px]!" />
        {!canWrite && alert.status !== 'RESOLVED' && <p className={HINT}>Tài khoản của bạn chỉ xem được cảnh báo, không xác nhận hay đóng được. Hãy báo quản trị viên.</p>}
        {alert.type === 'LOW_STOCK' && alert.status !== 'RESOLVED' && alert.details && <div className="mb-4 rounded-lg border border-dashed p-3 text-[14px]" data-figure="low-stock-suggestion">
          <p className="mb-1!">Còn <strong>{alert.details.sellable}</strong> hộp bán được, ngưỡng cảnh báo {alert.details.threshold}.</p>
          <p className="mb-2!">Gợi ý nạp: <strong>{alert.details.suggestedQty}</strong> hộp{alert.details.batchCode ? <> từ lô <span className="font-mono">{alert.details.batchCode}</span> (hết hạn sớm nhất trước)</> : ''}.</p>
          {canTicket && !alert.workOrderId && <Button asChild size="sm" className="max-sm:h-11"><Link to={newRestockPath(alert.machineId, alert.id!)}>Tạo việc nạp hàng</Link></Button>}
        </div>}
        {alert.status !== 'RESOLVED' && <OpenTicketButton alert={alert} changed={state.reload} />}
      </section>
    </div>
    {action.value === 'acknowledge' && <AcknowledgeDialog alert={alert} close={action.close} changed={state.reload} screen="detail" />}
    {action.value === 'resolve' && <ResolveSheet alert={alert} close={action.close} changed={state.reload} screen="detail" />}
  </>
}

export default AlertDetailPage
