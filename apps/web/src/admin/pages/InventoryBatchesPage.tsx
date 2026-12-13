// I5 Kho lô hàng (tab of Tồn kho): what is left in the warehouse of each batch. Admin creates a batch (declared
// quantity), staff loads its boxes into machines through restock work orders; declared minus loaded is still in the
// warehouse. Totals on top (in stock, expiring soon, expired to throw away), then one row per batch, first expiring
// first, with where its loaded boxes are now. Filters and page in the URL. Read only. Rules: ../batch-stock.ts.
// API: GET /inventory/batch-stock and /summary (draft, BE spec 9c).
import { inventoryApi } from '../../api/resources.ts'
import type { BatchStock } from '../../api/resources.ts'
import { Button } from '../../components/ui/button.tsx'
import { FilterBar } from '../../components/ui/filter-bar.tsx'
import { cn } from '../../lib/cn.ts'
import { expiryState, formatDateTime } from '../../lib/format.ts'
import { useQueryParams } from '../../lib/router.ts'
import { activeFilterCount, clearFiltersPatch, sortParam } from '../../lib/table-query.ts'
import { BATCH_STOCK_FILTER_KEYS, BATCH_STOCK_SORT, STOCK_FILTERS, batchStockQuery, boxes, readBatchStockFilters, stockView } from '../batch-stock.ts'
import type { StockTone } from '../batch-stock.ts'
import { Badge, DataTable, Link, PAGE_SIZE, PageHead, Pagination, SelectFilter } from '../kit.tsx'
import type { Column } from '../kit.tsx'
import { useProductOptions } from '../options.ts'
import { useApi } from '../useApi.ts'
import { InventoryTabs } from './InventoryPage.tsx'

const BAR: Record<StockTone, string> = { ok: 'bg-primary', soon: 'bg-status-warning-foreground', expired: 'bg-destructive', empty: 'bg-muted-foreground/40' }
const NOTE: Record<StockTone, string> = { ok: 'text-muted-foreground', soon: 'text-status-warning-foreground', expired: 'text-destructive', empty: 'text-muted-foreground' }

function InventoryBatchesPage() {
  const { params, update } = useQueryParams()
  const filters = readBatchStockFilters(params)
  const query = batchStockQuery(filters, PAGE_SIZE)
  const key = `${query.productId}|${query.stock}|${query.sort}|${query.page}`
  const state = useApi(signal => inventoryApi.batchStock(query, signal), key)
  const summary = useApi(signal => inventoryApi.batchStockSummary({ productId: query.productId }, signal), `${query.productId}|${state.updatedAt ?? 0}`)
  const products = useProductOptions()
  const data = state.data
  const filterCount = activeFilterCount([filters.productId, filters.stock])
  const clear = () => update(clearFiltersPatch(BATCH_STOCK_FILTER_KEYS))
  // Time of the last answer (expiry badges and notes are relative to it, like the counts).
  const now = summary.data ? Date.parse(summary.data.asOf) : (state.updatedAt ?? 0)

  const columns: Column<BatchStock>[] = [
    { head: 'Mã lô', sortKey: 'batchCode', nowrap: true, cell: row => <span className="font-mono text-[13px] font-medium">{row.batchCode}</span> },
    { head: 'Sản phẩm', cell: row => <span className="grid gap-0.5">
      <span className="font-medium">{row.productName}</span>
      <span className="font-mono text-xs text-muted-foreground">{row.productSku}</span>
    </span> },
    { head: 'Hạn dùng', sortKey: 'expiresAt', cell: row => <span className="grid justify-items-start gap-1">
      <span className="whitespace-nowrap">{formatDateTime(row.expiresAt)}</span><Badge value={expiryState(row.expiresAt, now)} />
    </span> },
    { head: 'Còn trong kho / khai báo', sortKey: 'remaining', cell: row => <StockCell row={row} now={now} /> },
    { head: 'Hộp đã nạp', secondary: true, cell: row => <span className="text-[13px] text-muted-foreground">{stockView(row, now).loadedText}</span> },
  ]

  const empty = filterCount
    ? <>Không có lô nào khớp bộ lọc. <Button type="button" variant="link" className="h-auto p-0" onClick={clear}>Xóa bộ lọc</Button></>
    : <>Chưa có lô hàng nào. Tạo lô ở trang <Link to="/admin/batches">Lô hàng</Link>.</>

  return <>
    <PageHead title="Tồn kho" subtitle="Kho lô hàng: số hộp của mỗi lô chưa nạp vào máy (còn trong kho) = số khai báo khi tạo lô trừ số hộp đã nạp. Lô hết hạn còn hộp trong kho thì không nạp được nữa và cần hủy." />
    <InventoryTabs current="batches" />
    <Summary state={summary} />
    <FilterBar activeCount={filterCount} onClear={clear}>
      <SelectFilter label="Sản phẩm" value={filters.productId} options={products} onChange={value => update({ productId: value || undefined, page: undefined })} />
      <SelectFilter label="Tình trạng" value={filters.stock} options={[...STOCK_FILTERS]} onChange={value => update({ stock: value || undefined, page: undefined })} />
    </FilterBar>
    <DataTable state={state} rows={data?.content} rowKey={row => row.batchId} columns={columns} caption="Số hộp còn trong kho của từng lô" empty={empty}
      sort={filters.sort} onSort={next => update({ sort: sortParam(next, BATCH_STOCK_SORT), page: undefined })} />
    {data && <Pagination page={data.page} totalPages={data.totalPages} totalElements={data.totalElements} onPage={next => update({ page: next ? String(next) : undefined })} />}
  </>
}

function StockCell({ row, now }: { row: BatchStock; now: number }) {
  const view = stockView(row, now)
  return <span className="grid min-w-44 gap-1" data-stock={view.tone}>
    <span className="font-medium tabular-nums">{view.text}</span>
    <span aria-hidden="true" className="h-1.5 w-full overflow-hidden rounded-full bg-muted"><span className={cn('block h-full rounded-full', BAR[view.tone])} style={{ width: `${view.percent}%` }} /></span>
    <span className={cn('text-xs', NOTE[view.tone])}>{view.note}</span>
  </span>
}

function Summary({ state }: { state: ReturnType<typeof useApi<import('../../api/resources.ts').BatchStockSummary>> }) {
  const data = state.data
  const tiles: { label: string; value: string; hint: string; tone?: 'warning' | 'danger' }[] = data ? [
    { label: 'Hộp còn trong kho', value: boxes(data.boxesInStock), hint: `Của ${data.batchesInStock} lô còn hạn, chưa nạp vào máy.` },
    { label: 'Sắp hết hạn', value: boxes(data.boxesExpiringSoon), hint: 'Hạn dùng trong 2 ngày tới: nạp trước.', tone: data.boxesExpiringSoon ? 'warning' : undefined },
    { label: 'Hết hạn trong kho', value: boxes(data.boxesExpired), hint: 'Không nạp được nữa, cần hủy.', tone: data.boxesExpired ? 'danger' : undefined },
  ] : []
  if (state.error) return <p role="alert" className="mb-4 text-[13px] text-destructive">Không tải được số tổng của kho. <Button type="button" variant="link" size="sm" className="h-auto p-0" onClick={state.reload}>Thử lại</Button></p>
  return <section aria-label="Tổng quan kho lô hàng" aria-busy={state.loading} className="mb-5 grid grid-cols-3 gap-3 max-md:grid-cols-1">
    {(data ? tiles : [0, 1, 2].map(() => null)).map((tile, index) => <div key={index} className={cn('rounded-lg border bg-card px-4 py-3',
      tile?.tone === 'warning' && 'border-status-warning-foreground/40', tile?.tone === 'danger' && 'border-destructive/40')}>
      {tile ? <>
        <p className="text-[13px] text-muted-foreground">{tile.label}</p>
        <p className={cn('text-xl font-semibold tabular-nums', tile.tone === 'warning' && 'text-status-warning-foreground', tile.tone === 'danger' && 'text-destructive')}>{tile.value}</p>
        <p className="text-xs text-muted-foreground">{tile.hint}</p>
      </> : <p className="h-16 animate-pulse rounded bg-muted" />}
    </div>)}
  </section>
}

export default InventoryBatchesPage
