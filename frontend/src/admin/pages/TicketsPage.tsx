// O3 Phiếu công việc (FE 7.1): restock, maintenance and incident jobs at a machine, server-side filters on the URL, in the
// server's order (URGENT first, then due time, then oldest); unfinished work orders only unless the status filter says otherwise. WORK_ORDER_READ_ALL reads GET /work-orders with every filter;
// everyone else reads GET /work-orders/me (status and overdue only). Managers (WORK_ORDER_MANAGE) create, assign and
// cancel; the assignee accepts or declines, then checks in and checks out (a manager reassigns, never acts for them) (V33, no review).
// Each row only offers the valid next step. No delete. API: /work-orders of api-contract/api.yaml (backend #66).
import { ClipboardPlus } from 'lucide-react'
import { ApiError } from '../../api/client.ts'
import { workOrdersApi } from '../../api/resources.ts'
import type { WorkOrder } from '../../api/resources.ts'
import { Button } from '../../components/ui/button.tsx'
import { FilterBar } from '../../components/ui/filter-bar.tsx'
import { formatDateTime } from '../../lib/format.ts'
import { useQueryParams } from '../../lib/router.ts'
import { activeFilterCount, clearFiltersPatch } from '../../lib/table-query.ts'
import { Badge, DataTable, OpenButton, PAGE_SIZE, RowActionStack, PageHead, Pagination, SelectFilter, useDialog } from '../kit.tsx'
import type { Column } from '../kit.tsx'
import { useMachineOptions, useStaffOptions } from '../options.ts'
import { CreateTicketSheet, DueText, PriorityText, TicketActionButtons, TicketActionDialog } from '../ticket-parts.tsx'
import type { TicketActionState } from '../ticket-parts.tsx'
import {
  PRIORITY_OPTIONS, SOURCE_OPTIONS, TICKETS_MISSING, TICKET_STATUS_ALL, TICKET_STATUS_DEFAULT_LABEL, ticketStatusFilterOptions, TICKET_TYPE_OPTIONS, assigneeText, isClosed, isOverdue, myTicketQuery, nextActions,
  NEW_TICKET_PARAM_KEYS, readNewTicket, readTicketFilters, ticketFilterKeys, ticketListQuery, ticketOrigin, ticketPath, ticketShortTitle, ticketTypeLabel, ticketsAvailability,
} from '../tickets.ts'
import { useApi } from '../useApi.ts'
import { useSession } from '../useSession.ts'
import { useTicketViewer } from '../useTicketViewer.ts'

const isMissing = (error: unknown) => ticketsAvailability(error) === 'missing'
const OVERDUE_OPTIONS = [{ value: 'true', label: 'Chỉ phiếu quá hạn' }]

function TicketsPage() {
  const { params, update } = useQueryParams()
  const filters = readTicketFilters(params)
  const viewer = useTicketViewer()
  const { can } = useSession()
  const readAll = viewer.canReadAll
  const machines = useMachineOptions()
  const staff = useStaffOptions(readAll && can('USER_READ'))
  const query = readAll ? ticketListQuery(filters, PAGE_SIZE) : myTicketQuery(filters, PAGE_SIZE)
  const state = useApi(signal => (readAll ? workOrdersApi.list(ticketListQuery(filters, PAGE_SIZE), signal) : workOrdersApi.mine(myTicketQuery(filters, PAGE_SIZE), signal)),
    `${readAll ? 'all' : 'me'}|${JSON.stringify(query)}`, { stopOn: isMissing })
  const missing = !state.data && !!state.error && isMissing(state.error)
  const action = useDialog<TicketActionState>()
  const create = useDialog()
  // `?new=restock&machineId=&alertId=` (a "Ngăn sắp hết" notification or alert) opens the sheet filled in; closing it drops the keys.
  const linked = viewer.canWrite ? readNewTicket(params) : null
  // The machine stays as the list filter, so the new job shows up under it.
  const closeLinked = () => update(Object.fromEntries(NEW_TICKET_PARAM_KEYS.map(key => [key, undefined])))
  const rows = state.data?.content
  const forbidden = state.error instanceof ApiError && state.error.status === 403 && !rows
  const keys = ticketFilterKeys(readAll)
  const filterCount = activeFilterCount(keys.map(key => filters[key]))
  const set = (key: string) => (value: string) => update({ [key]: value || undefined, page: undefined })

  const columns: Column<WorkOrder>[] = [
    { head: 'Phiếu', cell: ticket => <span className="grid max-w-[46ch] min-w-40 gap-0.5">
      <span className="font-medium">{ticketShortTitle(ticket)}</span>
      {ticket.machineCode && <span className="text-[13px] whitespace-nowrap">Máy {ticket.machineCode}</span>}
      <span className="font-mono text-xs text-muted-foreground">{ticket.code}</span>
      <span className="text-xs text-muted-foreground">{ticketTypeLabel(ticket.type)}{ticketOrigin(ticket) ? ` · ${ticketOrigin(ticket)}` : ''}</span>
    </span> },
    { head: 'Ưu tiên', secondary: true, cell: ticket => <PriorityText priority={ticket.priority} /> },
    ...(readAll ? [{ head: 'Phụ trách', cell: (ticket: WorkOrder) => <span className={ticket.assignee?.id ? '' : 'text-muted-foreground'}>{assigneeText(ticket, viewer)}</span> }] : []),
    { head: 'Trạng thái', cell: ticket => <Badge domain="ticket" value={ticket.status} /> },
    { head: 'Hạn', cell: ticket => <DueText ticket={ticket} overdue={isOverdue(ticket)} /> },
    { head: 'Tạo lúc', secondary: true, cell: ticket => formatDateTime(ticket.createdAt) },
    { head: 'Thao tác', cell: ticket => <RowActionStack>
      <OpenButton to={ticketPath(ticket.id)} label={`Chi tiết phiếu ${ticket.code ?? ''}: ${ticket.title ?? ''}`}>Chi tiết phiếu</OpenButton>
      {nextActions(ticket, viewer).length
        ? <TicketActionButtons ticket={ticket} viewer={viewer} open={action.open} where="list" />
        : <span className="text-xs text-muted-foreground">{isClosed(ticket) ? 'Không còn bước nào' : ticket.status === 'ASSIGNED' ? 'Chờ người phụ trách nhận việc' : 'Chờ người phụ trách'}</span>}
    </RowActionStack> },
  ]

  const head = <PageHead title="Phiếu công việc"
    actions={viewer.canWrite && !forbidden && !missing ? <Button type="button" data-focus-key="tickets-create" onClick={() => create.open()}><ClipboardPlus aria-hidden="true" />Tạo phiếu</Button> : undefined} />

  if (missing) return <>
    {head}
    <p role="status" className="rounded-lg border bg-muted/40 px-4 py-6 text-center text-muted-foreground">{TICKETS_MISSING}</p>
  </>

  const empty = filterCount
    ? <>Không có phiếu khớp bộ lọc. <Button type="button" variant="link" className="h-auto p-0" onClick={() => update(clearFiltersPatch(keys))}>Xóa bộ lọc</Button></>
    : <>{viewer.canWrite
      ? 'Không có phiếu nào chưa xong. Bấm “Tạo phiếu” để giao việc nạp hàng, bảo trì hoặc xử lý sự cố cho nhân viên.'
      : 'Bạn không có phiếu nào cần làm. Khi quản trị viên giao việc, phiếu sẽ hiện ở đây.'}
      {' '}<Button type="button" variant="link" className="h-auto p-0" onClick={() => update({ status: TICKET_STATUS_ALL, page: undefined })}>Xem cả phiếu đã hoàn tất, đã hủy</Button></>

  return <>
    {head}
    {!forbidden && <FilterBar activeCount={filterCount} onClear={() => update(clearFiltersPatch(keys))}>
      <SelectFilter label="Trạng thái" value={filters.status} onChange={set('status')} options={[...ticketStatusFilterOptions(readAll)]} empty={TICKET_STATUS_DEFAULT_LABEL} />
      {readAll && <SelectFilter label="Loại" value={filters.type} onChange={set('type')} options={TICKET_TYPE_OPTIONS} />}
      {readAll && <SelectFilter label="Ưu tiên" value={filters.priority} onChange={set('priority')} options={PRIORITY_OPTIONS} />}
      {readAll && <SelectFilter label="Nguồn" value={filters.source} onChange={set('source')} options={SOURCE_OPTIONS} />}
      {readAll && <SelectFilter label="Máy" value={filters.machineId} onChange={set('machineId')} options={machines} />}
      {readAll && <SelectFilter label="Người phụ trách" value={filters.assigneeId} onChange={set('assigneeId')} options={staff.options} />}
      <SelectFilter label="Hạn" value={filters.overdue} onChange={set('overdue')} options={OVERDUE_OPTIONS} empty="Mọi hạn" />
    </FilterBar>}
    <DataTable state={state} rows={rows} rowKey={ticket => ticket.id!} caption="Danh sách phiếu công việc" empty={empty} columns={columns} />
    {state.data && <Pagination page={state.data.page} totalPages={state.data.totalPages} totalElements={state.data.totalElements} onPage={next => update({ page: next ? String(next) : undefined })} />}
    <TicketActionDialog state={action.value} close={action.close} changed={state.reload} screen="list" />
    {create.value && <CreateTicketSheet close={create.close} created={() => state.reload()} />}
    {!create.value && linked && <CreateTicketSheet key={`${linked.initial.machineId}|${linked.alertId}`} initial={linked.initial} alertId={linked.alertId || undefined} close={closeLinked} created={() => state.reload()} />}
  </>
}

export default TicketsPage
