// Việc của tôi (STAFF home): what an admin assigned to me and what to do at my machines.
// - Phiếu cần làm: GET /work-orders/me (ASSIGNED, IN_PROGRESS), under way first, then overdue, priority, due time; each
//   card says the next step and opens the work order (RESTOCK: "Thực hiện nạp hàng").
// - Việc tại máy: for every machine of those work orders, its stock map (GET /inventory etc., ../inventory-map.ts) reduced
//   to the slots that need someone: a jammed head (DISPENSE_FAILED) → "Rút hộp kẹt" (maintenance command REMOVE_ITEM,
//   ../head-remove-parts.tsx, locked with why while the machine is not in MAINTENANCE or offline) and expired boxes →
//   "Dọn ngăn hết hạn" (every expired box of the slot recorded as taken out, ../inventory-remove-parts.tsx).
// - Đã gửi, chờ duyệt: PENDING_REVIEW work orders, waiting on the admin.
// Everything reloads every 30 s. Rules: ../my-work.ts.
import { useId, useState } from 'react'
import { CircleCheck, ClipboardList, PackageX, RefreshCw, TriangleAlert } from 'lucide-react'
import type { InventoryItem, WorkOrder } from '../../api/resources.ts'
import { Button, buttonVariants } from '../../components/ui/button.tsx'
import { StatusBadge } from '../../components/ui/status-badge.tsx'
import { cn } from '../../lib/cn.ts'
import { formatDateTime } from '../../lib/format.ts'
import { alertTypeLabel } from '../alerts.ts'
import { HeadRemoveCommand } from '../head-remove-parts.tsx'
import { useHeadCommandEnv } from '../head-remove.ts'
import { loadMachineMap, mapColumns } from '../inventory-map.ts'
import { ClearExpiredSheet } from '../inventory-remove-parts.tsx'
import { ErrorState, Link, Loading, PageHead } from '../kit.tsx'
import { MY_WORK_POLL_MS, loadMyWork, slotChores, splitTasks, taskFlags, taskMachines } from '../my-work.ts'
import type { Chore, TaskMachine } from '../my-work.ts'
import { inventoryPath } from '../overview.ts'
import { LINK } from '../payment-parts.tsx'
import { restockPath } from '../restock.ts'
import { isRestock, nextStepText, priorityLabel, ticketPath, ticketTypeLabel } from '../tickets.ts'
import { errorMessage, useApi } from '../useApi.ts'
import { useSession } from '../useSession.ts'
import { useTicketViewer } from '../useTicketViewer.ts'

const CARD = 'flex min-w-0 flex-col gap-3 rounded-xl border bg-card p-4'

function MyWorkPage() {
  const [tick, setTick] = useState(0)
  const state = useApi(signal => loadMyWork(signal), `my-work|${tick}`, { pollMs: MY_WORK_POLL_MS })
  const busy = state.loading || state.refreshing
  const head = <PageHead title="Việc của tôi"
    subtitle="Phiếu quản trị viên giao cho bạn và việc cần làm tại các máy đó: rút hộp kẹt, dọn hộp hết hạn. Tự làm mới mỗi 30 giây."
    actions={<Button type="button" variant="outline" onClick={() => { state.reload(); setTick(value => value + 1) }} disabled={busy} className="max-sm:h-11">
      <RefreshCw aria-hidden="true" className={cn(busy && 'motion-safe:animate-spin')} />Làm mới
    </Button>} />
  if (!state.data) return <>
    {head}
    {state.error && !state.loading ? <ErrorState error={state.error} retry={state.reload} /> : <Loading label="Đang tải việc của bạn…" rows={6} />}
  </>

  const { todo, waiting } = splitTasks(state.data.content)
  const machines = taskMachines(todo)
  return <>
    {head}
    {state.error && <p role="status" className="-mt-2 mb-4 text-xs text-destructive">Chưa làm mới được ({errorMessage(state.error)}); đang hiện danh sách lần trước.</p>}
    <div className="grid gap-6">
      <section aria-labelledby="my-work-todo" className="grid gap-3">
        <h2 id="my-work-todo" className="text-base font-semibold">Phiếu cần làm <span className="font-normal text-muted-foreground tabular-nums">({todo.length})</span></h2>
        {todo.length
          ? <ul className="grid gap-3 md:grid-cols-2" aria-label="Phiếu cần làm">{todo.map(task => <li key={task.id} className="flex min-w-0"><TaskCard task={task} /></li>)}</ul>
          : <p className="flex items-start gap-2 rounded-xl border bg-card p-4 text-[13px]"><CircleCheck aria-hidden="true" className="mt-0.5 size-4 shrink-0 text-status-success-foreground" />Chưa có phiếu nào giao cho bạn. Khi quản trị viên giao việc, phiếu sẽ hiện ở đây.</p>}
        {state.data.totalElements > state.data.content.length && <Link to="/admin/tickets" className={cn(LINK, 'text-[13px]')}>Xem tất cả {state.data.totalElements} phiếu của bạn</Link>}
      </section>

      {machines.length > 0 && <section aria-labelledby="my-work-machines" className="grid gap-3">
        <div>
          <h2 id="my-work-machines" className="text-base font-semibold">Việc tại máy</h2>
          <p className="mt-0.5! text-xs text-muted-foreground">Ngăn có hộp kẹt (nhả hàng thất bại) hoặc hộp hết hạn trên các máy của phiếu bạn đang giữ.</p>
        </div>
        <ul className="grid gap-3 md:grid-cols-2" aria-label="Máy của các phiếu">{machines.map(machine => <li key={machine.machineId} className="flex min-w-0"><MachineChores machine={machine} refresh={tick} /></li>)}</ul>
      </section>}

      {waiting.length > 0 && <section aria-labelledby="my-work-waiting" className="grid gap-2">
        <h2 id="my-work-waiting" className="text-base font-semibold">Đã gửi, chờ duyệt <span className="font-normal text-muted-foreground tabular-nums">({waiting.length})</span></h2>
        <ul className="grid divide-y rounded-xl border bg-card px-4" aria-label="Phiếu chờ duyệt">
          {waiting.map(task => <li key={task.id} className="grid gap-0.5 py-2.5">
            <Link to={ticketPath(task.id)} className={LINK}><span className="font-mono">{task.code}</span> · {task.title}</Link>
            <span className="text-xs text-muted-foreground">{ticketTypeLabel(task.type)} · <span className="font-mono">{task.machineCode}</span>{task.submittedAt ? ` · Gửi lúc ${formatDateTime(task.submittedAt)}` : ''} · Chờ quản trị viên duyệt</span>
          </li>)}
        </ul>
      </section>}
    </div>
  </>
}

/** One assigned work order: what, where, by when, the next step and the one button that does it. */
function TaskCard({ task }: { task: WorkOrder }) {
  const viewer = useTicketViewer()
  const flags = taskFlags(task)
  const restock = isRestock(task)
  const action = restock ? { to: restockPath(task.id ?? ''), label: 'Thực hiện nạp hàng' } : { to: ticketPath(task.id), label: task.status === 'IN_PROGRESS' ? 'Tiếp tục phiếu' : 'Mở phiếu để bắt đầu' }
  const urgent = task.priority === 'URGENT' || task.priority === 'HIGH'
  return <article data-task={task.code} className={cn(CARD, 'w-full', task.overdue && 'border-destructive/50')}>
    <header className="flex items-start gap-3">
      <span aria-hidden="true" className={cn('grid size-9 shrink-0 place-items-center rounded-lg', task.overdue ? 'bg-status-danger text-status-danger-foreground' : 'bg-muted text-muted-foreground')}><ClipboardList className="size-4.5" /></span>
      <div className="grid min-w-0 flex-1 gap-0.5">
        <h3 className="text-[15px] font-semibold break-words"><Link to={ticketPath(task.id)} className={LINK}>{task.title}</Link></h3>
        <p className="text-xs text-muted-foreground"><span className="font-mono">{task.code}</span> · {ticketTypeLabel(task.type)} · <span className={cn(urgent && 'font-medium text-destructive')}>Ưu tiên {priorityLabel(task.priority).toLowerCase()}</span></p>
      </div>
      <StatusBadge domain="ticket" value={task.status} describe={false} />
    </header>
    <dl className="grid grid-cols-[auto_1fr] gap-x-3 gap-y-1 text-[13px]">
      <dt className="text-muted-foreground">Máy</dt><dd className="min-w-0 break-words"><span className="font-mono">{task.machineCode}</span> · {task.machineName}</dd>
      <dt className="text-muted-foreground">Hạn</dt><dd className={cn(task.overdue && 'font-medium text-destructive')}>{task.dueAt ? formatDateTime(task.dueAt) : 'Không đặt hạn'}</dd>
      {!!task.linkedAlerts?.length && <><dt className="text-muted-foreground">Cảnh báo</dt><dd>{task.linkedAlerts.map(alert => alertTypeLabel(alert.type)).join(', ')}</dd></>}
    </dl>
    {flags.length > 0 && <p className="flex items-start gap-1.5 text-xs font-medium text-destructive"><TriangleAlert aria-hidden="true" className="mt-px size-3.5 shrink-0" />{flags.join(' · ')}</p>}
    {task.status === 'IN_PROGRESS' && task.reviewNote && (task.rejectionCount ?? 0) > 0 && <p className="rounded-md bg-muted px-2.5 py-1.5 text-xs">Lý do trả lại: {task.reviewNote}</p>}
    <p className="text-xs text-muted-foreground">{nextStepText(task, viewer)}</p>
    <Link to={action.to} className={cn(buttonVariants({ size: 'sm' }), 'mt-auto w-fit no-underline max-sm:h-11')}>{action.label}</Link>
  </article>
}

/** One machine of my work orders: its slots with a jammed head or expired boxes, each with the action that fixes it. */
function MachineChores({ machine, refresh }: { machine: TaskMachine; refresh: number }) {
  const { can } = useSession()
  const canMaintain = can('MAINTENANCE_COMMAND_EXECUTE'), canRemove = can('INVENTORY_REMOVE_EXECUTE')
  const state = useApi(signal => loadMachineMap(machine.machineId, signal), `my-work-map|${machine.machineId}|${refresh}`, { pollMs: MY_WORK_POLL_MS })
  const data = state.data?.machine.id === machine.machineId ? state.data : undefined
  const chores = data ? slotChores(mapColumns(data)) : []
  const headCommand = useHeadCommandEnv(data?.machine, canMaintain && chores.some(chore => chore.kind === 'jammed'), state.reload, data?.asOf, data?.slots)
  const [clearing, setClearing] = useState<{ slotCode: string; items: InventoryItem[] } | null>(null)
  const label = `${machine.code} · ${machine.name}`

  let body
  if (!data) body = state.error && !state.loading
    ? <div role="alert" className="grid justify-items-start gap-2 text-[13px] text-destructive"><p>Không tải được ngăn của máy: {errorMessage(state.error)}</p>
      <Button type="button" variant="outline" size="sm" className="max-sm:h-11" onClick={state.reload}>Thử lại</Button></div>
    : <Loading label={`Đang tải ngăn của máy ${machine.code}…`} rows={3} />
  else if (!chores.length) body = <p className="flex items-start gap-2 text-[13px]"><CircleCheck aria-hidden="true" className="mt-0.5 size-4 shrink-0 text-status-success-foreground" />Không có hộp kẹt hay hộp hết hạn ở máy này.</p>
  else body = <ul className="grid divide-y" aria-label={`Ngăn cần xử lý của máy ${machine.code}`}>
    {chores.map(chore => <li key={`${chore.kind}-${chore.column.slot.id}`} className="py-2.5 first:pt-0 last:pb-0">
      <ChoreRow chore={chore} headCommand={headCommand} canRemove={canRemove} clear={items => setClearing({ slotCode: chore.column.slot.slotCode, items })} />
    </li>)}
  </ul>

  return <article aria-label={`Máy ${label}`} className={cn(CARD, 'w-full')}>
    <header className="flex flex-wrap items-start justify-between gap-2">
      <div className="min-w-0">
        <h3 className="text-[15px] font-semibold break-words"><span className="font-mono">{machine.code}</span> · {machine.name}</h3>
        <p className="text-xs text-muted-foreground">{machine.tasks.map(task => task.code).join(', ')}{data?.machine.status ? ' · ' : ''}{data?.machine.status && <StatusBadge domain="machine" value={data.machine.status} describe={false} className="align-middle" />}</p>
      </div>
      <Link to={inventoryPath(machine.machineId)} className={cn(LINK, 'text-[13px]')}>Sơ đồ ngăn</Link>
    </header>
    {body}
    {data && state.error && <p role="status" className="text-xs text-destructive">Chưa làm mới được ({errorMessage(state.error)}); đang hiện số liệu lần trước.</p>}
    {clearing && <ClearExpiredSheet slotCode={clearing.slotCode} machineLabel={label} items={clearing.items} close={() => setClearing(null)}
      done={state.reload} stale={state.reload} />}
  </article>
}

function ChoreRow({ chore, headCommand, canRemove, clear }: {
  chore: Chore; headCommand: ReturnType<typeof useHeadCommandEnv>; canRemove: boolean; clear: (items: InventoryItem[]) => void
}) {
  const describedBy = useId()
  const { column } = chore
  if (chore.kind === 'jammed') return <div data-chore="jammed" className="grid gap-1.5">
    <p id={describedBy} className="text-[13px]"><PackageX aria-hidden="true" className="mr-1 inline size-4 align-text-bottom text-destructive" />
      <strong>Ngăn <span className="font-mono">{column.slot.slotCode}</span>: hộp kẹt</strong> (nhả hàng thất bại) · {chore.item.productName}. Ngăn không bán được cho tới khi rút hộp này.</p>
    {headCommand
      ? <HeadRemoveCommand env={headCommand} slot={column.slot} item={chore.item} describedBy={describedBy}
        reservedInSlot={column.summary?.reservedCount ?? column.boxes.filter(box => box.status === 'RESERVED').length} />
      : <p className="text-xs text-muted-foreground">Tài khoản của bạn chưa có quyền gửi lệnh bảo trì cho máy. Liên hệ quản trị viên.</p>}
  </div>
  const count = chore.items.length
  return <div data-chore="expired" className="grid gap-1.5">
    <p id={describedBy} className="text-[13px]"><TriangleAlert aria-hidden="true" className="mr-1 inline size-4 align-text-bottom text-status-warning-foreground" />
      <strong>Ngăn <span className="font-mono">{column.slot.slotCode}</span>: {count} hộp hết hạn</strong>{column.state.kind === 'blocked' && column.state.reason === 'expired' ? ' · đang chặn ngăn' : ''}.
      {' '}Lấy các hộp này ra khỏi máy rồi xác nhận.</p>
    {canRemove
      ? <Button type="button" size="sm" variant="destructive" className="w-fit max-sm:h-11" aria-describedby={describedBy} onClick={() => clear(chore.items)}>Dọn ngăn hết hạn</Button>
      : <p className="text-xs text-muted-foreground">Tài khoản của bạn chưa có quyền rút hộp. Liên hệ quản trị viên.</p>}
  </div>
}

export default MyWorkPage
