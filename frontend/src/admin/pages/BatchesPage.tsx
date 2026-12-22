// I1 Lô hàng: list (server paging, sort, product filter in the URL) with, for each batch, how many boxes were loaded
// from it against the declared quantity; create a batch in a Sheet where the expiry is checked against the
// manufacture time as it is typed. Batches are immutable: no edit and no delete anywhere.
// ADMIN and STAFF: view (BATCH_READ, route guard) and create (BATCH_CREATE). The loaded figure needs INVENTORY_READ.
// Đợt 3 (ĐX-7): a batch stopped by "Kiểm tra lô" or by 2 spoiled-fruit reports in 24 h shows "Tạm ngừng bán" (the kiosk
// skips its bowls); ADMIN sells it again with "Mở bán lại" and a reason (POST /product-batches/{id}/unblock-sale, issue #114).
import { PackagePlus } from 'lucide-react'
import { ApiError } from '../../api/client.ts'
import { staleError } from '../form-error.ts'
import { batchesApi } from '../../api/resources.ts'
import type { Batch } from '../../api/resources.ts'
import { Button } from '../../components/ui/button.tsx'
import { FilterBar } from '../../components/ui/filter-bar.tsx'
import { FormField } from '../../components/ui/form-field.tsx'
import { Textarea } from '../../components/ui/input.tsx'
import { cn } from '../../lib/cn.ts'
import { expiryState, formatDateTime } from '../../lib/format.ts'
import { useQueryParams } from '../../lib/router.ts'
import { activeFilterCount, clearFiltersPatch, sortParam } from '../../lib/table-query.ts'
import { BATCH_FILTER_KEYS, BATCH_SORT, batchListQuery, countLoaded, loadedView, readBatchFilters } from '../batches.ts'
import type { LoadedCount } from '../batches.ts'
import { Badge, DataTable, FormDialog, PAGE_SIZE, PageHead, Pagination, SelectFilter, useDialog, useForm } from '../kit.tsx'
import type { Column } from '../kit.tsx'
import { useProductOptions } from '../options.ts'
import { BatchSheet } from '../batch-sheet.tsx'
import { useApi } from '../useApi.ts'
import { useSession } from '../useSession.ts'

function BatchesPage() {
  const { can, roles } = useSession()
  const canCreate = can('BATCH_CREATE')
  const canSeeStock = can('INVENTORY_READ')
  const canResume = roles.includes('ADMIN')
  const resume = useDialog<Batch>()
  const { params, update } = useQueryParams()
  const filters = readBatchFilters(params)
  const query = batchListQuery(filters, PAGE_SIZE)
  const state = useApi(signal => batchesApi.list(query, signal), `${query.productId}|${query.sort}|${query.page}`)
  const products = useProductOptions()
  const dialog = useDialog()
  const data = state.data
  const ids = (data?.content ?? []).map(batch => batch.id).filter((id): id is string => !!id)
  // Reloaded with the list (updatedAt changes after a create), so a new batch gets its figure too.
  const loaded = useApi(signal => canSeeStock && ids.length ? countLoaded(ids, signal) : Promise.resolve({} as Record<string, LoadedCount>),
    `${canSeeStock}|${ids.join(',')}|${state.updatedAt ?? 0}`)
  const filterCount = activeFilterCount([filters.productId])
  const pastEnd = !!data && data.content.length === 0 && data.totalElements > 0
  // The API refused the list (permissions changed after sign-in): only the explanation is shown, no actions or filters.
  const forbidden = state.error instanceof ApiError && state.error.status === 403
  const clearFilters = () => update(clearFiltersPatch(BATCH_FILTER_KEYS))

  const columns: Column<Batch>[] = [
    { head: 'Mã lô', sortKey: 'batchCode', nowrap: true, cell: batch => <span className="grid justify-items-start gap-1">
      <span className="font-mono text-[13px] font-medium">{batch.batchCode}</span>
      {batch.saleBlocked && <span className="grid justify-items-start gap-1" data-figure="batch-blocked">
        <span className="rounded-md bg-status-danger px-1.5 py-0.5 text-xs font-medium text-status-danger-foreground">Tạm ngừng bán</span>
        {batch.saleBlockReason && <span className="max-w-[28ch] text-xs whitespace-normal text-muted-foreground">{batch.saleBlockReason}</span>}
        {canResume && batch.id && <Button type="button" size="sm" variant="outline" className="h-7 max-sm:h-11" aria-label={`Mở bán lại lô ${batch.batchCode ?? ''}`} onClick={() => resume.open(batch)}>Mở bán lại</Button>}
      </span>}
    </span> },
    { head: 'Sản phẩm', cell: batch => <span className="grid gap-0.5">
      <span className="font-medium">{batch.productName}</span>
      <span className="font-mono text-xs text-muted-foreground">{batch.productSku}</span>
    </span> },
    { head: 'Sản xuất', sortKey: 'manufacturedAt', nowrap: true, cell: batch => formatDateTime(batch.manufacturedAt) },
    { head: 'Hạn dùng', sortKey: 'expiresAt', cell: batch => <span className="grid justify-items-start gap-1">
      <span className="whitespace-nowrap">{formatDateTime(batch.expiresAt)}</span><Badge value={expiryState(batch.expiresAt)} />
    </span> },
    { head: 'Đã nạp / khai báo', cell: batch => <LoadedCell batch={batch} canSeeStock={canSeeStock} counts={loaded.data} loading={loaded.loading} failed={loaded.error} retry={loaded.reload} /> },
    { head: 'Tạo lúc', secondary: true, nowrap: true, cell: batch => formatDateTime(batch.createdAt) },
  ]

  const productLabel = products.find(option => option.value === filters.productId)?.label
  const empty = pastEnd
    ? <>Trang này không còn lô nào. <Button type="button" variant="link" className="h-auto p-0" onClick={() => update({ page: undefined })}>Về trang đầu</Button></>
    : filterCount
      ? <>Không có lô nào của {productLabel ?? 'sản phẩm đã chọn'}. <Button type="button" variant="link" className="h-auto p-0" onClick={clearFilters}>Xóa bộ lọc</Button></>
      : canCreate
        ? <>Chưa có lô hàng nào. Bấm “Tạo lô hàng” để ghi nhận lô đầu tiên trước khi nạp hộp vào ngăn.</>
        : 'Chưa có lô hàng nào. Người có quyền tạo lô sẽ ghi nhận lô trước khi nạp hộp.'

  return <>
    <PageHead title="Lô hàng"
      actions={canCreate && !forbidden ? <Button type="button" data-focus-key="batches-create" onClick={() => dialog.open()}><PackagePlus aria-hidden="true" />Tạo lô hàng</Button> : undefined} />
    {!forbidden && <FilterBar activeCount={filterCount} onClear={clearFilters}>
      <SelectFilter label="Sản phẩm" value={filters.productId} onChange={value => update({ productId: value || undefined, page: undefined })} options={products} />
    </FilterBar>}
    <DataTable state={state} rows={data?.content} rowKey={batch => batch.id ?? batch.batchCode ?? ''} columns={columns} caption="Danh sách lô hàng" empty={empty}
      sort={filters.sort} onSort={next => update({ sort: sortParam(next, BATCH_SORT), page: undefined })} />
    {canSeeStock && !forbidden && <p className="sr-only" role="status">{loaded.loading && ids.length ? 'Đang đếm số hộp đã nạp của các lô…' : ''}</p>}
    {data && <Pagination page={data.page} totalPages={data.totalPages} totalElements={data.totalElements} onPage={next => update({ page: next ? String(next) : undefined })} />}
    {dialog.value && <BatchSheet close={dialog.close} done={state.reload} />}
    {resume.value && <UnblockDialog batch={resume.value} close={resume.close} done={state.reload} />}
  </>
}

export const UNBLOCK_NOTE_MAX = 500

/** "Mở bán lại": the backend requires why (1–500 characters, kept in the audit log); a 409 means it is already on sale. */
function UnblockDialog({ batch, close, done }: { batch: Batch; close: () => void; done: () => void }) {
  const form = useForm({ note: '' })
  const note = form.values.note
  return <FormDialog title={`Mở bán lại lô ${batch.batchCode ?? ''}`} submitLabel="Mở bán lại" close={close} onFieldErrors={form.setErrors}
    onSubmit={async () => {
      const text = note.trim()
      if (!text) form.fail({ note: 'Nhập lý do mở bán lại, ví dụ “Đã kiểm tra, lô bình thường”.' })
      if (text.length > UNBLOCK_NOTE_MAX) form.fail({ note: `Tối đa ${UNBLOCK_NOTE_MAX} ký tự.` })
      try { await batchesApi.unblockSale(batch.id!, text, batch.version) } catch (error) { throw staleError(error) } finally { done() }
    }}>
    <p className="mb-3 text-sm text-muted-foreground">Kiosk sẽ bán lại các hộp còn trong máy của lô này. Chỉ mở khi đã kiểm tra lô và đã rút hết hộp hư ra khỏi máy. Lý do được lưu vào nhật ký thao tác.</p>
    {batch.saleBlockReason && <p className="mb-3 text-sm">Lý do đang ngừng bán: <span className="text-muted-foreground">{batch.saleBlockReason}</span></p>}
    <FormField label="Lý do mở bán lại" error={form.errors.note} required>
      <Textarea value={note} maxLength={UNBLOCK_NOTE_MAX} className="max-sm:text-base" onChange={event => form.set('note')(event.target.value)} />
    </FormField>
  </FormDialog>
}

/** "8 / 20 hộp", a bar and what it means; or why the figure is missing. */
function LoadedCell({ batch, canSeeStock, counts, loading, failed, retry }: {
  batch: Batch; canSeeStock: boolean; counts?: Record<string, LoadedCount>; loading: boolean; failed?: unknown; retry: () => void
}) {
  const declared = batch.quantity ?? 0
  const declaredText = `Khai báo ${declared.toLocaleString('vi-VN')} hộp`
  if (!canSeeStock) return <span className="grid gap-0.5"><span>{declaredText}</span>
    <span className="text-xs text-muted-foreground">Cần quyền xem tồn kho để biết số đã nạp.</span></span>
  const count = batch.id ? counts?.[batch.id] : undefined
  if (!count) {
    if (failed && !loading) return <MissingCount batchCode={batch.batchCode} declaredText={declaredText} error={failed} retry={retry} />
    // No live region per cell: the page announces the count once (see BatchesPage).
    return <span className="grid gap-0.5" aria-busy="true"><span>{declaredText}</span><span className="text-xs text-muted-foreground">Đang đếm số đã nạp…</span></span>
  }
  if (!count.ok) return <MissingCount batchCode={batch.batchCode} declaredText={declaredText} error={count.error} retry={retry} />
  const expired = expiryState(batch.expiresAt) === 'expired'
  const view = loadedView(count.loaded, declared, expired)
  return <span className="grid min-w-36 gap-1">
    <span className="font-medium tabular-nums whitespace-nowrap">{view.text}</span>
    <span aria-hidden="true" className="h-1.5 w-full overflow-hidden rounded-full bg-muted">
      <span className={cn('block h-full rounded-full', expired || view.state === 'full' ? 'bg-muted-foreground' : 'bg-primary')} style={{ width: `${view.percent}%` }} />
    </span>
    <span className="text-xs text-muted-foreground">{view.detail}</span>
  </span>
}

function MissingCount({ batchCode, declaredText, error, retry }: { batchCode?: string; declaredText: string; error: unknown; retry: () => void }) {
  const status = error instanceof ApiError ? error.status : undefined
  return <span className="grid justify-items-start gap-0.5">
    <span>{declaredText}</span>
    <span className="text-xs text-muted-foreground">{status === 403 ? 'Không có quyền xem tồn kho nên không biết số đã nạp.' : 'Chưa đếm được số đã nạp.'}</span>
    {status !== 403 && status !== 401 && <Button type="button" variant="link" size="sm" className="h-auto p-0 text-xs" aria-label={`Đếm lại số đã nạp của lô ${batchCode ?? ''}`.trim()} onClick={retry}>Đếm lại</Button>}
  </span>
}

/**
 * Create a batch. The expiry is checked whenever either date changes (at or before the manufacture time, or already
 * past), its `min` follows the manufacture time, and the quantity when the field is left; submit sends nothing while
 * an error remains.
 */
export default BatchesPage
