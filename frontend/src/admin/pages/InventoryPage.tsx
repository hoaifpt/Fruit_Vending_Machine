// I2/I3 Tồn kho: map of a machine (`?machineId=`, default view) where each slot is a column of stacked boxes, the bottom
// one (the head) being the box sold next. A head that is expired or failed to dispense blocks the slot and says why.
// `?view=list` keeps the list of boxes with its filters. Đợt 4 (ĐX-5): the page only shows stock; loading and taking
// bowls out are done with the gate buttons inside the worker's IN_PROGRESS work order of the machine (restock steps, or
// the column tasks of the ticket): a column links there ("Nạp tô", "Lấy tô hết hạn", "Gỡ tô kẹt"). A box whose batch expires today
// carries "Giảm giá hôm nay" (discountEligibleToday, backend #61). Rules: ../inventory-map.ts. Each slot links to its
// history and a blocking head to the history of that box (screen I4, ./InventoryHistoryPage.tsx).
// Connectivity (FE 6.4): the machine picker and the map header show "Trực tuyến" / "Mất kết nối (OFFLINE)" (180 s rule of
// ../connection.ts), reloaded every 30 s, with a warning on the map while the machine is OFFLINE.
import { useId, useState } from 'react'
import { ArrowDownToLine, CircleAlert, Lock, PackageMinus, RefreshCw, TriangleAlert } from 'lucide-react'
import { ApiError } from '../../api/client.ts'
import { inventoryApi, machinesApi, slotsApi } from '../../api/resources.ts'
import type { InventoryItem, WorkOrder } from '../../api/resources.ts'
import { Button } from '../../components/ui/button.tsx'
import { FilterBar } from '../../components/ui/filter-bar.tsx'
import { Skeleton } from '../../components/ui/skeleton.tsx'
import { StatusBadge } from '../../components/ui/status-badge.tsx'
import { cn } from '../../lib/cn.ts'
import { formatDateTime } from '../../lib/format.ts'
import { linkHandler, useQueryParams } from '../../lib/router.ts'
import { statusMeta } from '../../lib/status.ts'
import {
  ITEM_STATUSES, LIST_FILTER_KEYS, LIST_PARAM_LABELS, LIST_SORT, REMOVE_LOCKED, blockedText, boxDescription, boxStatusText, columnLabel, columnSaleText, lowStockText,
  headLabel, listApiQuery, listFilterCount, loadMachineMap, lockedNextStep, mapColumns, mapOverview, overviewText,
  readListQuery, readMapQuery,
} from '../inventory-map.ts'
import type { InventoryView, MachineMap, SlotColumn } from '../inventory-map.ts'
import { Badge, DataTable, ErrorState, Link, Loading, PAGE_SIZE, PageHead, Pagination, SelectFilter, enumOptions, pageParam } from '../kit.tsx'
import { useBatchOptions, useStockMachineOptions, useSlotOptions } from '../options.ts'
import { ConnectionStatus, OfflineNotice } from '../connection-parts.tsx'
import { CONNECTION_POLL_MS } from '../connection.ts'
import type { Connectivity } from '../connection.ts'
import { useApi } from '../useApi.ts'
import { useLiveLastSeen } from '../useConnection.ts'
import { isRestock, newRestockPath, ticketPath } from '../tickets.ts'
import { restockPath } from '../restock.ts'
import { ON_SITE_NO_MACHINE, ON_SITE_OTHER_MACHINE, ON_SITE_STOCK_NOTE, useMachineWork, useOnSiteMachines } from '../machine-work.ts'
import { worksOnSite } from '../permissions.ts'
import { useSession } from '../useSession.ts'
import { DiscountSetting } from '../pricing-parts.tsx'
import { LowStockSetting } from '../stock-settings-parts.tsx'
import { DISCOUNT_TODAY } from '../pricing.ts'
import { columnOpenText } from '../maintenance-commands.ts'

/** Đợt 4: where the caller's gate buttons for this machine are: the restock steps, or the tasks of the work order. */
const workPathOf = (order: WorkOrder | undefined) => (!order ? undefined : isRestock(order) ? restockPath(order.id ?? '') : `${ticketPath(order.id)}#ticket-tasks`)

const SORTS = [{ value: 'loadedAt,desc', label: 'Nạp gần nhất' }, { value: 'updatedAt,desc', label: 'Cập nhật gần nhất' }, { value: 'status,asc', label: 'Trạng thái' }]
const VIEW_LABELS: Record<InventoryView, string> = { map: 'Sơ đồ ngăn', list: 'Danh sách hộp' }

const TAB = 'inline-flex min-h-8 items-center rounded-[7px] px-3 text-[13px] font-medium text-muted-foreground no-underline transition-colors duration-150 ease-out hover:text-foreground'
const TAB_CURRENT = 'bg-card text-foreground shadow-[0_1px_3px_oklch(0_0_0/0.1)]'

export function InventoryTabs({ current }: { current: 'items' | 'batches' | 'history' }) {
  return <nav className="mb-5 inline-flex flex-wrap gap-0.5 rounded-[10px] bg-muted p-[3px]" aria-label="Tồn kho">
    <Link to="/admin/inventory" className={cn(TAB, current === 'items' && TAB_CURRENT)}>Hộp hàng</Link>
    <Link to="/admin/inventory/batches" className={cn(TAB, current === 'batches' && TAB_CURRENT)}>Kho lô hàng</Link>
    <Link to="/admin/inventory/history" className={cn(TAB, current === 'history' && TAB_CURRENT)}>Lịch sử</Link>
  </nav>
}

/** History screen (I4) filtered to one slot of a machine, or to one box. */
const slotHistoryPath = (machineId: string | undefined, slotId: string | undefined) => `/admin/inventory/history?machineId=${machineId ?? ''}&slotId=${slotId ?? ''}`
const boxHistoryPath = (itemId: string | undefined) => `/admin/inventory/history?inventoryItemId=${itemId ?? ''}`

/** X4: the machines field work may look at (undefined for an Admin, who sees every machine). */
type OnSiteScope = ReturnType<typeof useOnSiteMachines>
/** Whether `machineId` is outside the scope (false while it loads, and for an Admin). */
const outsideScope = (scope: OnSiteScope | undefined, machineId: string) => !!scope?.machines && !!machineId && !scope.machines.some(machine => machine.value === machineId)

function InventoryPage() {
  const { params, update } = useQueryParams()
  const { view } = readMapQuery(params)
  const { can, subject } = useSession()
  const canMaintain = can('MAINTENANCE_COMMAND_EXECUTE')
  // X4 (decided 2026-12-15): STAFF reads the stock of the machines of its open work orders, nothing else, and changes nothing here.
  const onSite = worksOnSite(subject)
  const onSiteScope = useOnSiteMachines(onSite)
  const scope = onSite ? onSiteScope : undefined

  return <>
    <PageHead title="Tồn kho" />
    <InventoryTabs current="items" />
    <DiscountSetting />
    <LowStockSetting />
    {onSite && <p role="note" className="mb-4 rounded-lg border bg-muted/40 px-3.5 py-2.5 text-[13px]">{ON_SITE_STOCK_NOTE}</p>}
    <div className="mb-4 flex flex-wrap items-center gap-2">
      <span id="inventory-view-label" className="text-[13px] text-muted-foreground">Cách xem</span>
      <div role="group" aria-labelledby="inventory-view-label" className="inline-flex gap-1 rounded-lg border bg-muted p-1">
        {(Object.keys(VIEW_LABELS) as InventoryView[]).map(name => <Button key={name} type="button" size="sm" variant={view === name ? 'outline' : 'ghost'} aria-pressed={view === name}
          className={cn(view === name ? 'shadow-xs' : 'border border-transparent text-muted-foreground')}
          onClick={() => update({ view: name === 'map' ? undefined : name })}>{VIEW_LABELS[name]}</Button>)}
      </div>
    </div>
    {view === 'map' ? <MapView canMaintain={canMaintain} scope={scope} /> : <ListView scope={scope} />}
  </>
}

// ---- map

function MapView({ canMaintain, scope }: { canMaintain: boolean; scope?: OnSiteScope }) {
  const { params, update } = useQueryParams()
  const { machineId, slotId } = readMapQuery(params)
  const allMachines = useStockMachineOptions()
  const machines = scope ? scope.machines ?? [] : allMachines
  const outside = outsideScope(scope, machineId)
  const readable = !!machineId && (!scope || !!scope.machines) && !outside
  const work = useMachineWork(machineId, canMaintain)
  const workPath = workPathOf(work.selected)
  const state = useApi(signal => readable ? loadMachineMap(machineId, signal) : Promise.resolve(undefined), `${machineId}|${readable}`)
  // While another machine loads, the previous one's map (and its slots in the Ngăn filter) is not shown.
  const data = machineId && state.data?.machine.id === machineId ? state.data : undefined
  const forbidden = state.error instanceof ApiError && state.error.status === 403
  const slotOptions = (data?.slots ?? []).map(slot => ({ value: slot.id, label: `Ngăn ${slot.slotCode}` }))
  return <>
    {!forbidden && <FilterBar activeCount={slotId ? 1 : 0} onClear={() => update({ slotId: undefined })}>
      <SelectFilter label="Máy" value={machineId} empty="Chọn máy…" onChange={value => update({ machineId: value || undefined, slotId: undefined })} options={machines} />
      {machineId && <SelectFilter label="Ngăn" value={slotId} empty="Tất cả ngăn" onChange={value => update({ slotId: value || undefined })} options={slotOptions} />}
    </FilterBar>}
    {!machineId
      ? scope ? <OnSitePicker scope={scope} choose={id => update({ machineId: id })} /> : <MachinePicker choose={id => update({ machineId: id })} />
      : outside ? <p role="alert" className="rounded-xl border px-4 py-8 text-center text-muted-foreground">{ON_SITE_OTHER_MACHINE}</p>
      : scope && !scope.machines ? <OnSitePicker scope={scope} choose={id => update({ machineId: id })} />
      : <MapBody state={state} data={data} slotId={slotId} canMaintain={canMaintain} workPath={workPath} showAll={() => update({ slotId: undefined })} />}
  </>
}

/** X4: field work chooses among the machines of its open work orders. */
function OnSitePicker({ scope, choose }: { scope: OnSiteScope; choose: (machineId: string) => void }) {
  const titleId = useId()
  if (scope.error && !scope.machines) return <ErrorState error={scope.error} retry={scope.reload} />
  if (!scope.machines) return <Loading label="Đang tải máy của phiếu công việc…" rows={2} />
  return <section aria-labelledby={titleId} className="rounded-xl border bg-card p-5 shadow-xs max-[680px]:p-4">
    <h2 id={titleId}>Chọn máy để xem tồn kho</h2>
    {scope.machines.length
      ? <ul className="mt-4 grid grid-cols-[repeat(auto-fill,minmax(15rem,1fr))] gap-2">
        {scope.machines.map(machine => <li key={machine.value}>
          <Button type="button" variant="outline" className="h-auto min-h-11 w-full justify-start px-3 py-2.5 text-left whitespace-normal" onClick={() => choose(machine.value)}>
            <span className="grid min-w-0 gap-0.5"><span className="font-medium">{machine.name}</span>{machine.code && machine.code !== machine.name && <span className="font-mono text-xs text-muted-foreground">{machine.code}</span>}</span>
          </Button>
        </li>)}
      </ul>
      : <p className="mt-1! text-[13px] text-muted-foreground">{ON_SITE_NO_MACHINE}</p>}
  </section>
}

/** No machine in the URL yet: the machines to choose from, as buttons. */
function MachinePicker({ choose }: { choose: (machineId: string) => void }) {
  // ĐX-9: one page of 20 machines at a time (no list of 100).
  const [page, setPage] = useState(0)
  const state = useApi(signal => machinesApi.list({ page, size: 20, sort: 'name,asc' }, signal), `inventory-machines|${page}`, { pollMs: CONNECTION_POLL_MS })
  const titleId = useId()
  if (state.error && !state.data) return <ErrorState error={state.error} retry={state.reload} />
  if (!state.data) return <Loading label="Đang tải danh sách máy…" rows={3} />
  const machines = state.data.content
  return <section aria-labelledby={titleId} className="rounded-xl border bg-card p-5 shadow-xs max-[680px]:p-4">
    <h2 id={titleId}>Chọn máy để xem sơ đồ ngăn</h2>
    {machines.length
      ? <>
        <ul className="mt-4 grid grid-cols-[repeat(auto-fill,minmax(15rem,1fr))] gap-2">
          {machines.map(machine => <li key={machine.id}>
            <Button type="button" variant="outline" className="h-auto w-full justify-between gap-3 px-3 py-2.5 text-left whitespace-normal" onClick={() => choose(machine.id)}>
              <span className="grid min-w-0 gap-0.5"><span className="font-medium">{machine.name}</span><span className="font-mono text-xs text-muted-foreground">{machine.code}</span></span>
              <span className="grid justify-items-end gap-1">
                <StatusBadge domain="machine" value={machine.status} describe={false} />
                <ConnectionStatus lastSeenAt={machine.lastSeenAt} connectivity={machine.connectivity} source={state} detail={false} className="justify-items-end" />
              </span>
            </Button>
          </li>)}
        </ul>
        <Pagination page={state.data.page} totalPages={state.data.totalPages} totalElements={state.data.totalElements} onPage={setPage} />
      </>
      : <p className="mt-1! text-[13px] text-muted-foreground">Chưa có máy nào. Quản trị viên đăng ký máy và thêm ngăn ở mục Máy bán hàng trước khi nạp hộp.</p>}
  </section>
}

function MapBody({ state, data, slotId, canMaintain, workPath, showAll }: {
  state: { loading: boolean; refreshing: boolean; error?: unknown; updatedAt?: number; reload: () => void }
  data?: MachineMap; slotId: string; canMaintain: boolean; workPath?: string; showAll: () => void
}) {
  if (state.error && !data) {
    const status = state.error instanceof ApiError ? state.error.status : undefined
    if (status === 404 || status === 400) return <div role="alert" className="px-4 py-10 text-center text-muted-foreground">
      <p>Không tìm thấy máy này. Máy có thể đã sai đường dẫn; hãy chọn lại máy ở ô Máy phía trên.</p>
    </div>
    return <ErrorState error={state.error} retry={state.reload} />
  }
  if (!data) return <MapSkeleton />
  const all = mapColumns(data)
  const columns = slotId ? all.filter(column => column.slot.id === slotId) : all
  const overview = mapOverview(all)
  const machineMeta = statusMeta('machine', data.machine.status)
  return <section aria-labelledby="map-title" aria-busy={state.loading || state.refreshing} data-updated-at={state.updatedAt}>
    <div className="mb-3 flex flex-wrap items-end justify-between gap-3">
      <div className="min-w-0">
        <h2 id="map-title">Sơ đồ ngăn · {data.machine.name} <span className="font-mono text-[13px] font-normal text-muted-foreground">({data.machine.code})</span></h2>
        <p className="mt-1! text-[13px] text-muted-foreground">
          {all.length ? <>{overviewText(overview)}{' · '}</> : null}Cập nhật {formatDateTime(new Date(data.asOf).toISOString())}
        </p>
      </div>
      <Button type="button" variant="outline" size="sm" disabled={state.loading} onClick={state.reload}>
        <RefreshCw aria-hidden="true" className={cn(state.loading && 'motion-safe:animate-spin')} />{state.loading ? 'Đang tải…' : 'Tải lại'}
      </Button>
    </div>
    <MapConnection machineId={data.machine.id} lastSeenAt={data.machine.lastSeenAt} connectivity={data.machine.connectivity} />
    {state.error ? <p role="alert" className="mb-3 rounded-lg border border-destructive/30 bg-destructive/8 px-3.5 py-2.5 text-[13px] text-destructive">Không tải lại được sơ đồ; đang hiện dữ liệu cũ. Bấm Tải lại để thử lần nữa.</p> : null}
    {data.machine.status !== 'ACTIVE' && <p role="note" className="mb-3 rounded-lg border border-status-warning-foreground/30 bg-status-warning px-3.5 py-2.5 text-[13px] text-status-warning-foreground">
      Máy đang ở trạng thái <strong>{machineMeta.label}</strong>: kiosk không bán hộp nào, kể cả ở ngăn có hộp đáy sẵn sàng.
    </p>}
    {data.incomplete && <p role="note" className="mb-3 text-[13px] text-muted-foreground">Máy có quá nhiều ngăn hoặc hộp để hiện hết; sơ đồ có thể thiếu một phần. Dùng “Danh sách hộp” để lọc chi tiết.</p>}
    {all.length > 0 && <Legend />}
    {!all.length
      ? <div className="rounded-xl border border-dashed px-4 py-10 text-center text-muted-foreground">
        <p>Máy chưa có ngăn nào nên chưa có hộp để hiện.</p>
        <p className="mt-3!"><Button asChild variant="outline" size="sm"><Link to={`/admin/machines/${data.machine.id}?tab=slots`}>Mở danh sách ngăn của máy</Link></Button></p>
      </div>
      : !columns.length
        ? <div className="rounded-xl border border-dashed px-4 py-10 text-center text-muted-foreground">
          <p>Ngăn đã chọn không thuộc máy này. <Button type="button" variant="link" className="h-auto p-0" onClick={showAll}>Xem tất cả ngăn</Button></p>
        </div>
        // Columns of a row stretch to the same height and stack from the bottom, so the heads share one floor line.
        : <ul aria-label="Các ngăn của máy" className="grid grid-cols-[repeat(auto-fill,minmax(14rem,1fr))] items-stretch gap-3">
          {columns.map(column => <li key={column.slot.id} className="flex min-w-0"><Column column={column} canMaintain={canMaintain} workPath={workPath} /></li>)}
        </ul>}
  </section>
}

/** Connectivity of the machine on the map: its own 30 s reload, since the map itself is not polled. */
function MapConnection({ machineId, lastSeenAt, connectivity }: { machineId: string; lastSeenAt: string | null | undefined; connectivity?: Connectivity | null }) {
  const { lastSeenAt: seen, connectivity: reported, source } = useLiveLastSeen(machineId, lastSeenAt, connectivity)
  return <>
    <div className="mb-3 flex flex-wrap items-start gap-x-2 gap-y-1 text-[13px]">
      <span className="text-muted-foreground">Kết nối của máy:</span>
      <ConnectionStatus lastSeenAt={seen} connectivity={reported} source={source} />
    </div>
    <OfflineNotice lastSeenAt={seen} connectivity={reported} source={source} className="mb-0 [&>p]:mb-3" />
  </>
}

function Legend() {
  return <p className="mb-3 flex flex-wrap items-center gap-x-4 gap-y-1.5 text-xs text-muted-foreground">
    <span className="inline-flex items-center gap-1.5"><span aria-hidden="true" className="size-3 rounded-sm border-2 border-primary bg-primary/10" />Hộp đáy (bán tiếp theo)</span>
    <span className="inline-flex items-center gap-1.5"><span aria-hidden="true" className="size-3 rounded-sm border-2 border-destructive bg-destructive/10" />Đang chặn ngăn</span>
    <span className="inline-flex items-center gap-1.5"><span aria-hidden="true" className="size-3 rounded-sm border border-status-warning-foreground/40 bg-status-warning" />Đang giữ cho đơn</span>
    <span className="inline-flex items-center gap-1.5"><span aria-hidden="true" className="size-3 rounded-sm border border-dashed border-muted-foreground/50" />Chỗ trống</span>
  </p>
}

function MapSkeleton() {
  return <div role="status" className="grid grid-cols-[repeat(auto-fill,minmax(14rem,1fr))] gap-3">
    <span className="sr-only">Đang tải sơ đồ ngăn…</span>
    {Array.from({ length: 3 }, (_, column) => <div key={column} className="grid gap-2 rounded-xl border bg-card p-3">
      <Skeleton className="h-5 w-24" /><Skeleton className="h-3 w-40" />
      {Array.from({ length: 5 }, (_, row) => <Skeleton key={row} className="h-11" style={{ opacity: 1 - row * 0.15 }} />)}
    </div>)}
  </div>
}

const SALE_TONE: Record<SlotColumn['state']['kind'], string> = {
  ready: 'text-muted-foreground', empty: 'text-muted-foreground', reserved: 'text-status-warning-foreground', blocked: 'font-medium text-destructive',
}

/**
 * One slot: code, fill, whether it sells, then its boxes stacked bottom-up (the head at the bottom). "Nạp hộp" opens the
 * load Sheet for this slot when it can take boxes (slot ACTIVE, machine not INACTIVE, free places), with the batch of
 * the newest box suggested when it can still be loaded.
 */
function Column({ column, canMaintain, workPath }: { column: SlotColumn; canMaintain: boolean; workPath?: string }) {
  const titleId = useId()
  const { slot, summary } = column
  const inactive = slot.status !== 'ACTIVE'
  const loadable = !!workPath && canMaintain && !inactive && column.machineStatus !== 'INACTIVE' && column.free > 0
  const canTicket = useSession().can('WORK_ORDER_MANAGE')
  const low = lowStockText(column)
  return <section aria-labelledby={titleId} tabIndex={-1} data-focus-key={`slot-${slot.id}`} data-slot-column={slot.slotCode}
    className={cn('flex w-full flex-col gap-2 rounded-xl border bg-card p-3 shadow-xs outline-none focus-visible:ring-3 focus-visible:ring-ring/40', column.state.kind === 'blocked' && !inactive ? 'border-destructive/50' : low && 'border-status-warning-foreground/60 bg-status-warning/10')}
    data-low-stock={low ? 'true' : undefined}>
    <header className="grid gap-1">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <h3 id={titleId} className="text-[15px] font-semibold"><span className="sr-only">Ngăn </span><span className="font-mono">{slot.slotCode}</span></h3>
        <span className="flex items-center gap-2">
          <span className="text-[13px] tabular-nums text-muted-foreground">{column.occupied}/{slot.capacity} hộp</span>
          {loadable && <Button asChild size="sm" variant="outline" className="max-sm:h-11">
            <a href={workPath} onClick={linkHandler(workPath!)} aria-label={`Nạp hộp vào ngăn ${slot.slotCode}: mở phiếu đang làm`} className="no-underline">
              <ArrowDownToLine aria-hidden="true" />Nạp hộp</a>
          </Button>}
        </span>
      </div>
      {inactive && <StatusBadge domain="slot" value={slot.status} />}
      {slot.lowerOpen && slot.upperOpen && <p className="flex items-start gap-1.5 text-[13px] font-medium text-status-warning-foreground"><CircleAlert aria-hidden="true" className="mt-0.5 size-3.5 shrink-0" />{columnOpenText(true)}</p>}
      <p className={cn('flex items-start gap-1.5 text-[13px]', inactive ? 'text-muted-foreground' : SALE_TONE[column.state.kind], column.state.kind === 'ready' && !column.selling && 'font-medium text-foreground')}>
        {column.state.kind === 'blocked' && !inactive && <CircleAlert aria-hidden="true" className="mt-0.5 size-3.5 shrink-0" />}
        {column.state.kind === 'reserved' && !inactive && <Lock aria-hidden="true" className="mt-0.5 size-3.5 shrink-0" />}
        <span>{columnSaleText(column)}</span>
      </p>
      {low && <div className="grid gap-1.5 rounded-md border border-dashed border-status-warning-foreground/50 p-2 text-[13px] font-medium text-status-warning-foreground">
        <p className="flex items-start gap-1.5"><TriangleAlert aria-hidden="true" className="mt-0.5 size-3.5 shrink-0" />{low}</p>
        {canTicket && <Button asChild size="sm" variant="outline" className="w-fit max-sm:h-11"><a href={newRestockPath(slot.machineId)} onClick={linkHandler(newRestockPath(slot.machineId))}>Tạo việc nạp hàng</a></Button>}
      </div>}
      {summary && <p className="text-xs text-muted-foreground">Bán được {summary.sellableCount ?? 0}{summary.expiredCount ? ` · hết hạn ${summary.expiredCount}` : ''}{summary.reservedCount ? ` · đang giữ ${summary.reservedCount}` : ''}</p>}
      {column.summaryFailed && <p className="text-xs text-muted-foreground">Không tải được số liệu tóm tắt của ngăn; các hộp bên dưới vẫn đúng theo danh sách.</p>}
      {column.outOfSync && <p className="text-xs text-muted-foreground">Ngăn vừa thay đổi trong lúc tải. Bấm Tải lại để xem bản mới nhất.</p>}
    </header>
    <ol aria-label={`${columnLabel(column)} Các hộp, từ đáy lên`} className="mt-auto flex flex-col-reverse gap-1.5">
      {column.visibleBoxes.map((item, index) => <Box key={item.id} item={item} position={index + 1} column={column} canMaintain={canMaintain} workPath={workPath} />)}
      {column.hiddenBoxes > 0 && <li className="rounded-md border border-dashed px-2 py-1.5 text-center text-xs text-muted-foreground">+{column.hiddenBoxes} hộp phía trên</li>}
      {Array.from({ length: column.emptyCells }, (_, index) => <li key={`empty-${index}`} aria-hidden="true" className="h-7 rounded-md border border-dashed border-muted-foreground/40" />)}
      {column.free > 0 && <li className={cn('text-center text-xs text-muted-foreground', column.hiddenFree ? '' : 'sr-only')}>
        {column.hiddenFree ? `+${column.hiddenFree} chỗ trống nữa` : `Còn trống ${column.free} chỗ`}{column.hiddenFree ? <span className="sr-only"> (còn trống {column.free} chỗ)</span> : null}
      </li>}
      {!column.occupied && <li className="py-1 text-center text-xs text-muted-foreground">Chưa có hộp nào.</li>}
    </ol>
    <a href={slotHistoryPath(slot.machineId, slot.id)} onClick={linkHandler(slotHistoryPath(slot.machineId, slot.id))} aria-label={`Lịch sử ngăn ${slot.slotCode}`}
      className="inline-flex min-h-6 items-center self-start text-xs font-medium text-primary no-underline hover:underline max-sm:min-h-11">Lịch sử ngăn</a>
  </section>
}

/**
 * One box. The head (position 1) carries the marker of what happens next; a blocking head explains why and offers
 * "Rút hộp" when the API allows it. A box whose batch expires today says "Giảm giá hôm nay" (discountEligibleToday of
 * backend #61: the server decides; the price itself is only known on the kiosk and the order).
 */
function Box({ item, position, column, canMaintain, workPath }: { item: InventoryItem; position: number; column: SlotColumn; canMaintain: boolean; workPath?: string }) {
  const head = position === 1
  const state = column.state
  const blocking = head && state.kind === 'blocked'
  const status = boxStatusText(item)
  const describedBy = useId()
  const isAdmin = useSession().roles.includes('ADMIN')
  const tone = blocking
    ? 'border-2 border-destructive bg-destructive/8'
    : head && state.kind === 'reserved' ? 'border-2 border-status-warning-foreground/50 bg-status-warning'
      : head && column.selling ? 'border-2 border-primary bg-primary/8'
        : head ? 'border-2 border-muted-foreground/50 bg-muted'
          : item.status === 'RESERVED' ? 'border border-status-warning-foreground/40 bg-status-warning'
            : status ? 'border border-destructive/40 bg-destructive/5' : 'border bg-background'
  const headTone = blocking ? 'text-destructive' : state.kind === 'reserved' ? 'text-status-warning-foreground' : column.selling ? 'text-primary' : 'text-foreground'
  return <li data-box-status={item.status} data-head={head || undefined} data-blocking={blocking || undefined} className={cn('grid gap-1 rounded-md px-2 py-1.5', tone)}>
    <span className="sr-only">{boxDescription(item, position, column)}{item.discountEligibleToday ? `, ${DISCOUNT_TODAY.toLowerCase()}` : ''}</span>
    {head && <span aria-hidden="true" className={cn('text-[11px] font-semibold tracking-wide uppercase', headTone)}>{headLabel(column)}</span>}
    <div aria-hidden="true" className="flex items-start gap-1.5">
      <span className="min-w-5 pt-px text-[11px] tabular-nums text-muted-foreground">#{position}</span>
      <span className="grid min-w-0 flex-1 gap-0.5">
        <span className="truncate text-[13px] font-medium" title={item.productName}>{item.productName}</span>
        <span className="text-[11px] leading-tight whitespace-nowrap text-muted-foreground">HSD {formatDateTime(item.expiresAt)}</span>
        <span className="truncate font-mono text-[11px] leading-tight text-muted-foreground" title={item.batchCode}>{item.batchCode}</span>
        {item.discountEligibleToday && <DiscountLabel />}
      </span>
    </div>
    {status && !head && <span aria-hidden="true" className={cn('justify-self-start rounded-full px-1.5 text-[11px] font-medium', item.status === 'RESERVED' ? 'bg-status-warning text-status-warning-foreground' : 'bg-status-danger text-status-danger-foreground')}>{status}</span>}
    {/* A held or plain head: its marker above already says it; an expired box behind a held head keeps its word. */}
    {head && status && !blocking && state.kind !== 'reserved' && <span aria-hidden="true" className="justify-self-start rounded-full bg-status-danger px-1.5 text-[11px] font-medium text-status-danger-foreground">{status}</span>}
    {blocking && <div className="mt-0.5 grid gap-1.5 border-t border-destructive/30 pt-1.5">
      <p id={describedBy} className="text-xs text-foreground"><strong className="text-destructive">{state.reason === 'expired' ? 'Hết hạn' : 'Nhả hàng thất bại'}.</strong> {blockedText(state, column.occupied - 1)}</p>
      <a href={boxHistoryPath(item.id)} onClick={linkHandler(boxHistoryPath(item.id))} aria-label={`Lịch sử hộp đáy ngăn ${column.slot.slotCode}`}
        className="inline-flex min-h-6 items-center justify-self-start text-xs font-medium text-primary no-underline hover:underline max-sm:min-h-11">Lịch sử hộp</a>
      {canMaintain && workPath
        // Đợt 4 (ĐX-5): an expired head comes out with "Mở tất cả", a stuck one with "Mở ngăn dưới" (maintenance tab).
        ? <Button asChild size="sm" variant="destructive" className="justify-self-start max-sm:h-11">
          <a href={workPath} onClick={linkHandler(workPath)} aria-describedby={describedBy} className="no-underline">
            <PackageMinus aria-hidden="true" />{state.reason === 'dispenseFailed' ? 'Gỡ hộp kẹt (Mở ngăn dưới)' : 'Lấy hộp hết hạn (Mở tất cả)'}</a>
        </Button>
        : canMaintain
          ? <p className="text-xs text-muted-foreground">Bạn chưa có phiếu đang làm của máy này. Bắt đầu phiếu ở <Link to="/admin/my-work" className="font-medium text-primary underline underline-offset-4">Việc của tôi</Link> rồi lấy hộp ra trong phiếu.</p>
          : <p className="text-xs text-muted-foreground">{REMOVE_LOCKED} {lockedNextStep(isAdmin)}</p>}
    </div>}
  </li>
}

/** "Giảm giá hôm nay": the box's batch expires today and the discount is on (words, not colour alone). */
function DiscountLabel() {
  return <span data-box-discount="" className="justify-self-start rounded-full bg-status-warning px-1.5 text-[11px] font-medium whitespace-nowrap text-status-warning-foreground">{DISCOUNT_TODAY}</span>
}

// ---- list (boxes with filters)

const LIST_EXPIRED_OPTIONS = [{ value: 'true', label: 'Đã quá hạn' }, { value: 'false', label: 'Chưa quá hạn' }]

/**
 * Boxes with server-side filters kept in the URL. Values GET /inventory would refuse (non-UUID ids, unknown status,
 * expiry flag or sort) are not sent; a note lists them and can drop them from the URL (rules: readListQuery).
 */
function ListView({ scope }: { scope?: OnSiteScope }) {
  const { params, update } = useQueryParams()
  const { query, ignored } = readListQuery(params)
  const { machineId, slotId, batchId, status, expired, sort } = query
  const page = pageParam(params)
  const allMachines = useStockMachineOptions(), slots = useSlotOptions(machineId), batches = useBatchOptions()
  const machines = scope ? scope.machines ?? [] : allMachines
  // X4: field work lists the bowls of one of its machines at a time, never the whole fleet.
  const outside = outsideScope(scope, machineId)
  const readable = !scope || (!!scope.machines && !!machineId && !outside)
  const apiQuery = listApiQuery(query, page, PAGE_SIZE)
  const state = useApi(signal => readable ? inventoryApi.list(apiQuery, signal) : Promise.resolve(undefined), `${JSON.stringify(apiQuery)}|${readable}`)
  const forbidden = state.error instanceof ApiError && state.error.status === 403
  const filters = listFilterCount(query)
  const clearFilters = () => update(Object.fromEntries(LIST_FILTER_KEYS.map(key => [key, undefined])))

  const empty = filters
    ? <>Không có hộp nào khớp bộ lọc. <Button type="button" variant="link" className="h-auto p-0" onClick={clearFilters}>Xóa bộ lọc</Button> để xem tất cả hộp.</>
    : <>
      <span className="block">Chưa có hộp nào trong kho. Hộp xuất hiện ở đây sau khi được nạp vào ngăn của một máy.</span>
      <span className="mt-3 flex flex-wrap justify-center gap-2">
        <Button type="button" variant="outline" size="sm" onClick={() => update({ view: undefined })}>Mở sơ đồ ngăn</Button>
      </span>
    </>

  return <>
    {ignored.length > 0 && <div role="note" className="mb-4 flex flex-wrap items-start gap-x-3 gap-y-2 rounded-lg border border-status-warning-foreground/30 bg-status-warning px-3.5 py-2.5 text-[13px] text-status-warning-foreground">
      <TriangleAlert aria-hidden="true" className="mt-0.5 size-4 shrink-0" />
      <div className="min-w-0 flex-1">
        <p>Đường dẫn có bộ lọc không dùng được nên đã bỏ qua; danh sách dưới đây không áp dụng các giá trị này:</p>
        <ul className="mt-1 list-disc pl-5">
          {ignored.map(item => <li key={item.key} className="wrap-anywhere">{LIST_PARAM_LABELS[item.key]} “{item.value.length > 40 ? `${item.value.slice(0, 40)}…` : item.value}”: {item.reason}.</li>)}
        </ul>
      </div>
      <Button type="button" variant="outline" size="sm" onClick={() => update(Object.fromEntries(ignored.map(item => [item.key, undefined])))}>Bỏ khỏi đường dẫn</Button>
    </div>}
    {!forbidden && <FilterBar activeCount={filters} onClear={clearFilters}>
      <SelectFilter label="Máy" value={machineId} onChange={value => update({ machineId: value || undefined, slotId: undefined })} options={machines} />
      <SelectFilter label="Ngăn" value={slotId} onChange={value => update({ slotId: value || undefined })} options={slots} empty={machineId ? 'Tất cả ngăn' : 'Chọn máy trước'} />
      <SelectFilter label="Lô hàng" value={batchId} onChange={value => update({ batchId: value || undefined })} options={batches} />
      <SelectFilter label="Trạng thái" value={status} onChange={value => update({ status: value || undefined })} options={enumOptions('box', ITEM_STATUSES)} />
      <SelectFilter label="Hạn dùng" value={expired} onChange={value => update({ expired: value || undefined })} options={LIST_EXPIRED_OPTIONS} />
      <SelectFilter label="Sắp xếp" value={sort} onChange={value => update({ sort: value && value !== LIST_SORT.fallback ? value : undefined })} options={SORTS} empty="Mặc định" />
    </FilterBar>}
    {!forbidden && machineId && slotId && readable && <SlotSummaryPanel machineId={machineId} slotId={slotId} />}
    {scope && !readable ? outside ? <p role="alert" className="rounded-xl border px-4 py-8 text-center text-muted-foreground">{ON_SITE_OTHER_MACHINE}</p>
      : <OnSitePicker scope={scope} choose={id => update({ machineId: id, slotId: undefined })} />
    : <DataTable state={state} rows={state.data?.content} rowKey={item => item.id ?? ''} caption="Danh sách hộp" empty={empty} columns={[
      { head: 'Sản phẩm', cell: item => item.productName },
      { head: 'Lô', cell: item => item.batchCode },
      { head: 'Ngăn', cell: item => item.slotCode },
      { head: 'Trạng thái', cell: item => <Badge domain="box" value={item.status} /> },
      { head: 'Hết hạn', cell: item => <>{formatDateTime(item.expiresAt)}{item.expired && <> <Badge value="expired" /></>}</> },
      { head: 'Giảm giá', nowrap: true, cell: item => item.discountEligibleToday ? <DiscountLabel /> : <span className="text-muted-foreground">Không<span className="sr-only"> giảm giá</span></span> },
      { head: 'Nạp lúc', cell: item => formatDateTime(item.loadedAt) },
      { head: 'Thao tác', cell: item => <div className="flex flex-wrap items-center gap-1.5">
        <Button asChild size="sm" variant="ghost"><a href={boxHistoryPath(item.id)} onClick={linkHandler(boxHistoryPath(item.id))}
          aria-label={['Lịch sử hộp', item.productName, item.slotCode && `ngăn ${item.slotCode}`, item.batchCode && `lô ${item.batchCode}`].filter(Boolean).join(', ')}>Lịch sử</a></Button>
      </div> },
    ]} />}
    {readable && state.data && <Pagination page={state.data.page} totalPages={state.data.totalPages} totalElements={state.data.totalElements} onPage={next => update({ page: String(next) })} />}
  </>
}

function SlotSummaryPanel({ machineId, slotId }: { machineId: string; slotId: string }) {
  const summary = useApi(signal => slotsApi.summary(machineId, slotId, signal), `${machineId}|${slotId}`)
  const data = summary.data
  if (!data) return null
  const cells: [string, number | undefined][] = [['Sức chứa', data.capacity], ['Đang có', data.occupiedCount], ['Sẵn sàng', data.availableCount], ['Quá hạn', data.expiredCount], ['Giữ chỗ', data.reservedCount], ['Còn trống', data.remainingCapacity]]
  return <section className="mb-4 grid grid-cols-[repeat(auto-fit,minmax(130px,1fr))] gap-3" aria-label="Tóm tắt ngăn">{cells.map(([label, value]) => <div key={label} className="rounded-[10px] border border-border bg-card px-3.5 py-3"><strong className="block text-[22px] font-semibold tabular-nums">{value}</strong><small className="text-[12px] text-muted-foreground">{label}</small></div>)}</section>
}

export default InventoryPage
