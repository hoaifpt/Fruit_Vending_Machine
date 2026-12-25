// O3 Chi tiết phiếu công việc (FE 7.1): what to do and where (machine, linked alerts, plan: one click each), who is on it,
// what happens next, and the append-only history (GET /work-orders/{id}/events) with notes, result or cancel reason.
// The header only offers the valid next steps for this account and status, plus "Sửa phiếu" (WORK_ORDER_MANAGE) and
// "Thêm ghi chú" (assignee or manager) while unfinished. API: GET /work-orders/{id} of api.yaml (backend #66); someone
// else's work order without WORK_ORDER_READ_ALL is a 404, shown as "not found". An INCIDENT work order lists the
// customer reports attached to it (linkedReports: code, type, verdict, status; never the reporter's contact), each one
// click away from its detail (CUSTOMER_REPORT_READ), where the refund of its order is recorded.
// V33 (ĐX-3): the assignee accepts or declines, checks in with a photo, ticks the checklist, checks out with photos; no
// review. "Hồ sơ làm việc" keeps what was done (times, photos, commands, bowls per column) for the admin to check later.
// Managers edit the checklist until the check-in.
// V33 (ĐX-9): the history is paged (GET /work-orders/{id}/events?page&size, newest first, 20 a page).
import { useState } from 'react'
import { workOrdersApi } from '../../api/resources.ts'
import type { WorkOrder } from '../../api/resources.ts'
import { Button } from '../../components/ui/button.tsx'
import { formatDate, formatDateTime } from '../../lib/format.ts'
import { alertHeadline, alertPath, machinePath } from '../alerts.ts'
import { Badge, ErrorState, Link, Loading, OpenButton, PageHead, Pagination, useDialog } from '../kit.tsx'
import { HEADING, HINT, PANEL } from '../payment-parts.tsx'
import { DueText, PriorityText, TicketActionButtons, TicketActionDialog, TicketHistory } from '../ticket-parts.tsx'
import type { TicketActionState } from '../ticket-parts.tsx'
import { restockPath, restockSummaryText } from '../restock.ts'
import { workPath } from '../ticket-work.ts'
import { SCHEDULES_PATH } from '../maintenance-schedules.ts'
import {
  TICKETS_PATH, actionLabel, assigneeText, creatorText, incidentTypeLabel, isClosed, isOverdue, isRestock, mayExecute,
  mayNote, nextActions, nextStepText, sourceLabel, ticketNotFoundText, ticketTypeLabel,
} from '../tickets.ts'
import type { TicketViewer } from '../tickets.ts'
import { useApi } from '../useApi.ts'
import { TicketUnavailable, loadTicket } from '../work-order-load.ts'
import { useSession } from '../useSession.ts'
import { ChecklistPanel } from '../work-order-evidence-parts.tsx'
import { useAttachments, useEvidenceViewer } from '../work-order-evidence-hooks.ts'
import { WorkLogPanel } from '../work-log-parts.tsx'
import { customerReportPath, verdictLabel } from '../customer-reports.ts'
import { TasksPanel } from '../work-order-tasks-parts.tsx'

const HISTORY_PAGE_SIZE = 20

const BACK = { to: TICKETS_PATH, label: 'Danh sách phiếu công việc' }

function TicketDetailPage({ ticketId }: { ticketId: string }) {
  const viewer = useEvidenceViewer()
  const { can } = useSession()
  const canMachines = can('MACHINE_READ'), canAlerts = can('ALERT_READ'), canPlans = can('MAINTENANCE_PLAN_READ'), canReports = can('CUSTOMER_REPORT_READ')
  const state = useApi(signal => loadTicket(ticketId, signal), ticketId)
  const ticket = state.data
  const [historyPage, setHistoryPage] = useState(0)
  const events = useApi(signal => ticket ? workOrdersApi.eventsPage(ticketId, { page: historyPage, size: HISTORY_PAGE_SIZE }, signal) : Promise.resolve(undefined),
    `${ticketId}|events|${historyPage}|${ticket?.version ?? ''}|${ticket?.updatedAt ?? ''}`)
  const action = useDialog<TicketActionState>()
  const attachments = useAttachments(ticket)

  if (state.error && !ticket) {
    if (state.error instanceof TicketUnavailable) return <>
      <PageHead title={state.error.kind === 'missing' ? 'Chưa có dữ liệu phiếu công việc' : 'Không tìm thấy phiếu'} back={BACK} />
      <div role="alert" className="px-4 py-10 text-center text-muted-foreground">
        <p>{state.error.kind === 'not-found' ? ticketNotFoundText(can('WORK_ORDER_READ_ALL')) : state.error.message}</p>
        <p className="mt-3!"><Button asChild variant="outline" size="sm"><Link to={BACK.to}>Về danh sách phiếu</Link></Button></p>
      </div>
    </>
    return <><PageHead title="Phiếu công việc" back={BACK} /><ErrorState error={state.error} retry={state.reload} /></>
  }
  if (!ticket) return <><PageHead title="Phiếu công việc" back={BACK} /><Loading label="Đang tải phiếu…" rows={6} /></>

  const machine = machinePath(ticket.machineId)
  const changed = () => { state.reload(); events.reload(); attachments.reload() }
  const open = !isClosed(ticket)
  const extra = <>
    {viewer.canWrite && open && <Button type="button" variant="outline" className="max-sm:h-11" data-focus-key={`ticket-edit-${ticket.id}`} onClick={() => action.open({ action: 'edit', ticket })}>{actionLabel('edit', ticket)}</Button>}
    {mayNote(ticket, viewer) && open && <Button type="button" variant="outline" className="max-sm:h-11" data-focus-key={`ticket-note-${ticket.id}`} onClick={() => action.open({ action: 'note', ticket })}>{actionLabel('note', ticket)}</Button>}
  </>
  const hasActions = nextActions(ticket, viewer).length > 0 || (open && mayNote(ticket, viewer))
  return <>
    <PageHead title={ticket.title ?? 'Phiếu công việc'} back={BACK} subtitle={`${ticket.code ?? ''} · ${ticketTypeLabel(ticket.type)}`}
      status={<><Badge domain="ticket" value={ticket.status} /><PriorityText priority={ticket.priority} /></>}
      actions={hasActions ? <span className="flex flex-wrap gap-1.5"><TicketActionButtons ticket={ticket} viewer={viewer} open={action.open} where="detail" />{extra}</span> : undefined} />
    <div className="grid gap-x-5 lg:grid-cols-2">
      <section className={PANEL} aria-labelledby="ticket-info">
        <h2 id="ticket-info" className={HEADING}>Thông tin phiếu</h2>
        <dl className="grid grid-cols-[minmax(0,auto)_minmax(0,1fr)] gap-x-4 gap-y-2.5 text-[14px] [&_dt]:text-muted-foreground">
          {/* Code, type, status and priority are in the head; the history has every time. */}
          <dt>Nguồn</dt><dd>{sourceLabel(ticket.source)}</dd>
          <dt>Người phụ trách</dt><dd>{assigneeText(ticket, viewer)}</dd>
          <dt>Máy</dt><dd><span className="font-mono">{ticket.machineCode}</span>{ticket.machineName ? ` · ${ticket.machineName}` : ''}</dd>
          <dt>Hạn</dt><dd><DueText ticket={ticket} overdue={isOverdue(ticket)} /></dd>
          {ticket.maintenancePlan?.id && <><dt>Lịch bảo trì</dt><dd>{ticket.maintenancePlan.title}{ticket.scheduledFor ? ` · lần ${formatDate(ticket.scheduledFor)}` : ''}</dd></>}
          <dt>Tạo bởi</dt><dd>{creatorText(ticket)} · {formatDateTime(ticket.createdAt)}</dd>
          {ticket.description?.trim() && <><dt>Mô tả</dt><dd className="whitespace-pre-wrap break-words">{ticket.description}</dd></>}
          {ticket.status === 'DONE' && <><dt>Kết quả</dt><dd className="whitespace-pre-wrap break-words">{ticket.resultNote || '—'}<span className="block text-xs text-muted-foreground">{ticket.completedBy?.fullName ?? ''} · {formatDateTime(ticket.checkedOutAt ?? ticket.completedAt)}</span></dd></>}
          {ticket.status === 'CANCELLED' && <><dt>Lý do hủy</dt><dd className="whitespace-pre-wrap break-words">{ticket.cancelReason || '—'}<span className="block text-xs text-muted-foreground">{ticket.cancelledBy?.fullName ?? ''} · {formatDateTime(ticket.cancelledAt)}</span></dd></>}
        </dl>
        {((canMachines && machine) || (canPlans && ticket.maintenancePlan?.id)) && <div className="mt-4 flex flex-wrap gap-2">
          {canMachines && machine && <OpenButton to={machine} label={`Chi tiết máy ${ticket.machineCode ?? ''}`}>Chi tiết máy</OpenButton>}
          {canPlans && ticket.maintenancePlan?.id && <OpenButton to={SCHEDULES_PATH}>Lịch bảo trì</OpenButton>}
        </div>}
      </section>
      <section className={PANEL} aria-labelledby="ticket-progress">
        <h2 id="ticket-progress" className={HEADING}>Tiến trình</h2>
        <p className={HINT}><strong className="font-medium text-foreground">Bước tiếp theo: </strong>{nextStepText(ticket, viewer)}</p>
        {isRestock(ticket) ? <RestockEntry ticket={ticket} viewer={viewer} /> : <WorkEntry ticket={ticket} viewer={viewer} />}
        {events.error && !events.data ? <ErrorState error={events.error} retry={events.reload} />
          : !events.data ? <Loading label="Đang tải lịch sử phiếu…" rows={3} />
          : <>
            <TicketHistory events={events.data.content} />
            {events.data.totalPages > 1 && <Pagination page={events.data.page} totalPages={events.data.totalPages} totalElements={events.data.totalElements} onPage={setHistoryPage} />}
          </>}
      </section>
      {/* Backend #93: the per-column tasks (Admin plans them, the assignee works them). */}
      <div className="min-w-0 empty:hidden lg:col-span-2"><TasksPanel ticket={ticket} viewer={viewer} changed={changed} /></div>
      <div className="min-w-0 empty:hidden lg:col-span-2"><ChecklistPanel ticket={ticket} viewer={viewer} attachments={attachments} changed={changed} /></div>
      <div className="min-w-0 empty:hidden lg:col-span-2"><WorkLogPanel ticket={ticket} /></div>
      {(ticket.linkedAlerts?.length ?? 0) > 0 && <section className={PANEL} aria-labelledby="ticket-alerts">
        <h2 id="ticket-alerts" className={HEADING}>Cảnh báo gắn với phiếu</h2>
        <ul className="grid gap-2 text-[14px]">
          {ticket.linkedAlerts!.map(alert => <li key={alert.id} className="flex flex-wrap items-center gap-2">
            <Badge domain="alert" value={alert.status} />
            <span>{alertHeadline(alert)}</span>
            {canAlerts && alert.id && <OpenButton to={alertPath(alert.id)} label={`Chi tiết cảnh báo: ${alertHeadline(alert)}`} className="ml-auto">Chi tiết</OpenButton>}
          </li>)}
        </ul>
        {open && <p className={`${HINT} mt-3!`}>Khi check-out, các cảnh báo còn mở ở đây được đóng (có thể bỏ chọn lúc check-out).</p>}
      </section>}
      {(ticket.linkedReports?.length ?? 0) > 0 && <section className={PANEL} aria-labelledby="ticket-reports">
        <h2 id="ticket-reports" className={HEADING}>Phản ánh của khách</h2>
        <ul className="grid gap-2 text-[14px]">
          {ticket.linkedReports!.map(report => <li key={report.id ?? report.code} className="flex flex-wrap items-center gap-2">
            {report.status && <Badge domain="customerReport" value={report.status} />}
            <span className="font-mono">{report.code}</span>
            <span>· {incidentTypeLabel(report.type)}{report.verdict ? ` · ${verdictLabel(report.verdict)}` : ''}</span>
            {canReports && report.id && <OpenButton to={customerReportPath(report.id)} label={`Chi tiết phản ánh ${report.code ?? ''}`} className="ml-auto">Chi tiết</OpenButton>}
          </li>)}
        </ul>
        <p className={`${HINT} mt-3!`}>Check-out phiếu không tự hoàn tiền và không đổi trạng thái đơn. Mở phản ánh để xem chi tiết; quản trị viên ghi nhận hoàn tiền từ đó (lần hoàn tiền được ghi chú vào phiếu này).</p>
      </section>}
    </div>
    <TicketActionDialog state={action.value} close={action.close} changed={changed} screen="detail" />
  </>
}

/** FE 7.2: a RESTOCK work order is carried out step by step on its own screen (made for a phone). */
function RestockEntry({ ticket, viewer }: { ticket: WorkOrder; viewer: TicketViewer }) {
  const summary = ticket.restockSummary
  const closed = isClosed(ticket)
  // The step-by-step restock opens only once the assignee has accepted (Nhận việc): while the work order waits for
  // them (ASSIGNED) or went back to OPEN after Từ chối, staff do not see it; managers still see the plan/progress link.
  const accepted = ticket.status === 'ACCEPTED' || ticket.status === 'IN_PROGRESS'
  if (!closed && !accepted && !viewer.canWrite) return null
  const executes = mayExecute(ticket, viewer) && !!ticket.assignee && accepted
  const label = closed ? 'Xem đối chiếu nạp hàng' : executes ? 'Thực hiện nạp hàng từng bước' : 'Xem tiến độ nạp hàng'
  return <div className="mb-4 grid gap-2 rounded-lg border bg-muted/40 px-3.5 py-3 text-[13px]">
    <p>{restockSummaryText(summary, closed)}
      {executes && !closed ? ' Màn nạp hàng dẫn bạn qua từng bước: check-in, thao tác 6 nút của ngăn, nhập số hộp đã nạp, đối chiếu và check-out.' : ''}</p>
    <p><Button asChild variant={executes && !closed ? 'default' : 'outline'} className="h-11 max-sm:w-full"><Link to={restockPath(ticket.id!)}>{label}</Link></Button></p>
  </div>
}

/** ko 19/12/2026: a MAINTENANCE / INCIDENT work order is carried out step by step too, on its own screen. */
function WorkEntry({ ticket, viewer }: { ticket: WorkOrder; viewer: TicketViewer }) {
  const closed = isClosed(ticket)
  const accepted = ticket.status === 'ACCEPTED' || ticket.status === 'IN_PROGRESS'
  if (!closed && !accepted) return null
  const executes = mayExecute(ticket, viewer) && !!ticket.assignee && accepted
  const label = closed ? 'Xem kết quả từng việc' : executes ? 'Thực hiện phiếu từng bước' : 'Xem tiến độ thực hiện'
  return <div className="mb-4 grid gap-2 rounded-lg border bg-muted/40 px-3.5 py-3 text-[13px]">
    {executes && !closed && <p>Màn thực hiện dẫn bạn qua 4 bước: check-in, thao tác 6 nút của ngăn, nhập kết quả từng việc, đối chiếu và check-out.</p>}
    <p><Button asChild variant={executes && !closed ? 'default' : 'outline'} className="h-11 max-sm:w-full"><Link to={workPath(ticket.id!)}>{label}</Link></Button></p>
  </div>
}

export default TicketDetailPage
