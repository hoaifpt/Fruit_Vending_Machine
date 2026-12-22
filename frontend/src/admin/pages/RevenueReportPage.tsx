// R1 Báo cáo doanh thu (FE 9.1) on the sales report API of backend #76 (docs/reports.md). Redesigned 19/12/2026 (ko):
// one toolbar (period, machine, "Lọc thêm" for a product), four main figures compared with the period before, the
// chart with a "Biểu đồ | Bảng" switch, and the breakdowns in four tabs (products, machines, peak hours, refunds). The
// split (day / week / month) follows the length of the range unless the URL names one. Filters live in the URL;
// "Xuất file" downloads GET /reports/sales/export (CSV / PDF) with the same filters. Rules: ../revenue.ts.
import { useState } from 'react'
import { ArrowDownRight, ArrowUpRight, ChevronDown, Download, Info, Minus, SlidersHorizontal } from 'lucide-react'
import { toast } from 'sonner'
import { serverNow } from '../../api/client.ts'
import { salesReportsApi } from '../../api/resources.ts'
import type { MachineSales, ProductSales, SalesBucket, SalesExportFormat, SalesSummary } from '../../api/resources.ts'
import { Button } from '../../components/ui/button.tsx'
import { DataTable } from '../../components/ui/data-table.tsx'
import type { DataTableColumn } from '../../components/ui/data-table.tsx'
import { DateInput } from '../../components/ui/date-time-input.tsx'
import { DropdownMenu, DropdownMenuContent, DropdownMenuItem, DropdownMenuLabel, DropdownMenuSeparator, DropdownMenuTrigger } from '../../components/ui/dropdown-menu.tsx'
import { FormField } from '../../components/ui/form-field.tsx'
import { Tabs, TabsContent, TabsList, TabsTrigger } from '../../components/ui/tabs.tsx'
import { Tooltip, TooltipContent, TooltipTrigger } from '../../components/ui/tooltip.tsx'
import { cn } from '../../lib/cn.ts'
import { formatDateTime, formatMoney } from '../../lib/format.ts'
import { useQueryParams } from '../../lib/router.ts'
import { vietnamDate } from '../maintenance-schedules.ts'
import { ErrorState, Link, Loading, Notice, PageHead } from '../kit.tsx'
import { BarChart } from '../chart-parts.tsx'
import { SearchSelect } from '../options-parts.tsx'
import { useMachineOptions } from '../options.ts'
import { NativeSelect } from '../../components/ui/input.tsx'
import { HINT, PANEL } from '../payment-parts.tsx'
import {
  EXPORT_FORMATS, EXPORT_HINT, FIGURES, FILTER_LABELS, GRANULARITY_LABELS, MAIN_FIGURES, PRESETS, TOP_ROWS, WEEKDAYS, bucketKey, bucketLabel, bucketShortLabel,
  busiestHours, changeOf, compactMoney, effectiveFilters, exportFileName, exportQuery, figureText, figureValue, hasActivity, heatLevel, hourLabel, hoursOfDay,
  loadSalesReport, matrixMax, presetOf, presetRange, previousRange, readRevenueFilters, refundsByReason, reportRejected, revenueKey, salesQuery, scopeText, shareText,
  sharePercent, validateRange,
} from '../revenue.ts'
import type { Figure, RevenueFilters, SalesReport } from '../revenue.ts'
import { errorMessage, useApi } from '../useApi.ts'
import { useSession } from '../useSession.ts'

function download(blob: Blob, name: string) {
  const url = URL.createObjectURL(blob)
  const link = document.createElement('a')
  link.href = url
  link.download = name
  document.body.append(link)
  link.click()
  link.remove()
  setTimeout(() => URL.revokeObjectURL(url), 1_000)
}

const money = (value: number | undefined) => formatMoney(value ?? 0)
const count = (value: number | undefined) => (value ?? 0).toLocaleString('vi-VN')
const PERIOD_WORDS: Record<string, string> = { today: 'hôm qua', '7d': '7 ngày trước đó', '30d': '30 ngày trước đó', month: 'cùng kỳ tháng trước' }

function RevenueReportPage() {
  const { params, update } = useQueryParams()
  const { can } = useSession()
  const today = vietnamDate(serverNow())
  const { filters: urlFilters, ignored } = readRevenueFilters(params, today)
  const filters = effectiveFilters(urlFilters, params.has('granularity'))
  const rangeErrors = validateRange(filters.from, filters.to)
  const valid = Object.keys(rangeErrors).length === 0
  const key = revenueKey(filters)
  const state = useApi(signal => valid ? loadSalesReport(filters, signal) : Promise.resolve(undefined), `revenue|${key}|${valid}`)
  // The period right before, same length and scope: only its totals, for "so với kỳ trước".
  const before = valid ? previousRange(filters.from, filters.to) : undefined
  const previous = useApi(signal => before ? salesReportsApi.summary(salesQuery({ ...filters, ...before }), signal) : Promise.resolve(undefined), `revenue-prev|${key}|${valid}`)
  const machines = useMachineOptions()
  const canProducts = can('PRODUCT_READ'), canMachines = can('MACHINE_READ'), canExport = can('REPORT_EXPORT'), canRefunds = can('REFUND_READ')
  const report = valid && state.data?.key === key ? state.data : undefined
  const productName = filters.productId ? report?.products.products?.find(row => row.productId === filters.productId)?.name ?? 'Sản phẩm đang lọc' : undefined
  const machineRow = filters.machineId ? report?.machines.machines?.find(row => row.machineId === filters.machineId) : undefined
  const machineName = filters.machineId ? (machineRow ? [machineRow.code, machineRow.name].filter(Boolean).join(' · ') : 'Máy đang lọc') : undefined
  const [exporting, setExporting] = useState<SalesExportFormat | null>(null)
  const preset = presetOf(filters, today)
  const [custom, setCustom] = useState(!preset)
  const [moreFilters, setMoreFilters] = useState(!!filters.productId)

  const rejected = !report && reportRejected(state.error) ? state.error : undefined
  const serverFields = rejected?.fieldErrors ?? {}
  const fieldError = (name: 'from' | 'to' | 'machineId' | 'productId') => (name === 'from' || name === 'to' ? rangeErrors[name] : undefined) ?? serverFields[name]
  const defaults = presetRange('7d', today)
  const setRange = (range: { from: string; to: string }) => {
    const isDefault = range.from === defaults.from && range.to === defaults.to
    update({ from: isDefault ? undefined : range.from, to: isDefault ? undefined : range.to, granularity: undefined })
  }

  async function exportFile(format: SalesExportFormat) {
    if (!report || exporting) return
    setExporting(format)
    try {
      const file = await salesReportsApi.export(exportQuery(filters, format))
      const name = exportFileName(filters, format, file.fileName)
      download(file.blob, name)
      toast.success(`Đã tải file ${format}`, { description: `${name}: máy chủ tạo từ đúng bộ lọc đang xem.` })
    } catch (error) {
      toast.error(`Không xuất được file ${format}`, { description: errorMessage(error) })
    } finally { setExporting(null) }
  }

  const failed = !report && state.error && !state.loading
  const compareWords = preset ? PERIOD_WORDS[preset] : 'kỳ trước cùng độ dài'
  return <>
    <PageHead title="Báo cáo doanh thu"
      actions={canExport && <DropdownMenu>
        <DropdownMenuTrigger asChild>
          <Button type="button" variant="outline" disabled={!report || !!exporting} className="max-sm:h-11">
            <Download aria-hidden="true" className={cn(exporting && 'motion-safe:animate-pulse')} />{exporting ? `Đang xuất ${exporting}…` : 'Xuất file'}<ChevronDown aria-hidden="true" />
          </Button>
        </DropdownMenuTrigger>
        <DropdownMenuContent align="end" className="w-72">
          {EXPORT_FORMATS.map(format => <DropdownMenuItem key={format} onSelect={() => exportFile(format)}>{format === 'CSV' ? 'File CSV (mở bằng Excel)' : 'File PDF (khổ A4)'}</DropdownMenuItem>)}
          <DropdownMenuSeparator />
          <DropdownMenuLabel className="text-xs font-normal text-muted-foreground">{EXPORT_HINT}</DropdownMenuLabel>
        </DropdownMenuContent>
      </DropdownMenu>} />

    {/* One toolbar: period, machine, and "Lọc thêm" for one product. */}
    <div className={cn(PANEL, 'mb-4 grid gap-3')}>
      <div className="flex flex-wrap items-center gap-x-3 gap-y-3">
        <div role="group" aria-label="Kỳ báo cáo" className="flex flex-wrap gap-1 rounded-lg border bg-muted/40 p-1">
          {PRESETS.map(({ key: presetKey, label }) => <Button key={presetKey} type="button" size="sm" variant={!custom && preset === presetKey ? 'default' : 'ghost'} aria-pressed={!custom && preset === presetKey}
            className="border-0 max-sm:h-11" onClick={() => { setCustom(false); setRange(presetRange(presetKey, today)) }}>{label}</Button>)}
          <Button type="button" size="sm" variant={custom || !preset ? 'default' : 'ghost'} aria-pressed={custom || !preset} className="border-0 max-sm:h-11" onClick={() => setCustom(true)}>Tùy chọn</Button>
        </div>
        <NativeSelect aria-label="Máy" value={filters.machineId} disabled={!canMachines} className="h-11 w-64 max-sm:w-full" onChange={event => update({ machineId: event.target.value || undefined })}>
          <option value="">Tất cả máy</option>
          {filters.machineId && !machines.some(option => option.value === filters.machineId) && <option value={filters.machineId}>{machineName}</option>}
          {machines.map(option => <option key={option.value} value={option.value}>{option.label}</option>)}
        </NativeSelect>
        <Button type="button" variant="outline" className="h-11" aria-expanded={moreFilters} onClick={() => setMoreFilters(open => !open)}>
          <SlidersHorizontal aria-hidden="true" />Lọc thêm{filters.productId ? ' (1)' : ''}
        </Button>
      </div>
      {(custom || !preset) && <div className="flex flex-wrap gap-3">
        <FormField label="Từ ngày" error={fieldError('from')} className="w-48 max-sm:w-full">
          <DateInput value={filters.from} max={filters.to || undefined} onChange={value => update({ from: value || undefined, granularity: undefined })} />
        </FormField>
        <FormField label="Đến ngày" error={fieldError('to')} className="w-48 max-sm:w-full">
          <DateInput value={filters.to} min={filters.from || undefined} onChange={value => update({ to: value || undefined, granularity: undefined })} />
        </FormField>
      </div>}
      {moreFilters && <FormField label="Sản phẩm" error={fieldError('productId')} className="w-72 max-sm:w-full" hint={!canProducts ? 'Không có quyền xem danh sách sản phẩm.' : undefined}>
        <SearchSelect kind="products" label="Sản phẩm" enabled={canProducts} value={filters.productId} empty="Tất cả sản phẩm" currentLabel={productName}
          onChange={value => update({ productId: value || undefined })} />
      </FormField>}
      {fieldError('machineId') && <p className="text-[13px] text-destructive">{fieldError('machineId')}</p>}
    </div>
    {ignored.length > 0 && <Notice>Đã bỏ qua giá trị không hợp lệ trên địa chỉ trang: {ignored.map(name => FILTER_LABELS[name] ?? name).join(', ')}. Đang dùng giá trị mặc định.</Notice>}

    {!valid
      ? <Notice tone="error">Khoảng ngày chưa hợp lệ: {Object.values(rangeErrors).join(' ')} Sửa ngày ở phía trên để xem báo cáo.</Notice>
      : rejected
        ? <div role="alert" className="grid justify-items-start gap-2 rounded-lg border border-destructive/40 bg-destructive/5 px-3.5 py-2.5 text-[13px]">
          <p>Máy chủ không nhận bộ lọc này: {rejected.message}.</p>
          <div className="flex flex-wrap gap-2">
            {filters.machineId && <Button type="button" variant="outline" size="sm" className="max-sm:h-11" onClick={() => update({ machineId: undefined })}>Xem tất cả máy</Button>}
            {filters.productId && <Button type="button" variant="outline" size="sm" className="max-sm:h-11" onClick={() => update({ productId: undefined })}>Xem tất cả sản phẩm</Button>}
          </div>
        </div>
        : failed
          ? <ErrorState error={state.error} retry={state.reload} />
          : !report
            ? <Loading label="Đang tải báo cáo doanh thu…" rows={5} />
            : <ReportBody report={report} previous={previous.data} compareWords={compareWords} filters={filters} machineName={machineName} productName={productName}
                loading={state.loading} canRefunds={canRefunds}
                onWiden={() => { setCustom(false); setRange(presetRange('30d', today)) }}
                onClearScope={filters.machineId || filters.productId ? () => update({ machineId: undefined, productId: undefined }) : undefined}
                onProductSort={sort => update({ productSort: sort === 'QUANTITY' ? 'quantity' : undefined })} />}
  </>
}

function FigureCard({ figure, value, previous, compareWords, main, extra }: {
  figure: Figure; value: number; previous: number | undefined; compareWords: string; main?: boolean; extra?: React.ReactNode
}) {
  const change = changeOf(value, previous)
  // More refunds is bad news: the colour follows the meaning, not the arrow.
  const goodWhenUp = figure.key !== 'moneyRefunded'
  const tone = !change || change.direction === 'flat' ? 'text-muted-foreground' : (change.direction === 'up') === goodWhenUp ? 'text-status-success-foreground' : 'text-destructive'
  const Arrow = !change || change.direction === 'flat' ? Minus : change.direction === 'up' ? ArrowUpRight : ArrowDownRight
  return <div className={cn('min-w-0 rounded-xl border bg-card p-4', main && 'border-primary/50')}>
    <dt className="flex items-center gap-1.5 text-[13px] font-medium text-muted-foreground">
      {figure.label}
      <Tooltip><TooltipTrigger asChild><button type="button" className="rounded-sm text-muted-foreground/70 hover:text-foreground" aria-label={`Cách tính: ${figure.hint}`}><Info className="size-3.5" aria-hidden="true" /></button></TooltipTrigger>
        <TooltipContent className="max-w-64">{figure.hint}</TooltipContent></Tooltip>
    </dt>
    <dd data-total={figure.key} className={cn('mt-1.5 text-2xl font-semibold tabular-nums wrap-break-word', main && value < 0 && 'text-destructive')}>{figureText(figure, value)}</dd>
    <dd className={cn('mt-1 flex items-center gap-1 text-xs', tone)} data-change={figure.key}>
      {change ? <><Arrow className="size-3.5" aria-hidden="true" />{change.direction === 'flat' ? 'Không đổi' : change.percent === undefined ? (change.direction === 'up' ? 'Tăng' : 'Giảm') : `${change.direction === 'up' ? 'Tăng' : 'Giảm'} ${change.percent}%`} so với {compareWords}</>
        : <span className="text-muted-foreground">Đang so với {compareWords}…</span>}
    </dd>
    {extra}
  </div>
}

function ReportBody({ report, previous, compareWords, filters, machineName, productName, loading, canRefunds, onWiden, onClearScope, onProductSort }: {
  report: SalesReport; previous: SalesSummary | undefined; compareWords: string; filters: RevenueFilters; machineName: string | undefined; productName: string | undefined
  loading: boolean; canRefunds: boolean; onWiden: () => void; onClearScope?: () => void; onProductSort: (sort: RevenueFilters['productSort']) => void
}) {
  const { summary } = report
  const granularity = report.series.granularity ?? filters.granularity
  const buckets = report.series.buckets ?? []
  const pending = summary.pendingRefunds
  const [view, setView] = useState<'chart' | 'table'>('chart')
  const [allProducts, setAllProducts] = useState(false)
  const [allMachines, setAllMachines] = useState(false)
  const figure = (key: string) => FIGURES.find(item => item.key === key)!
  const others = FIGURES.filter(item => !MAIN_FIGURES.includes(item.key))
  const products = report.products.products ?? []
  const machines = report.machines.machines ?? []
  const machineTotal = machines.reduce((sum, row) => sum + Math.max(0, row.netRevenue ?? 0), 0)
  const bar = (percent: number) => <span className="flex items-center gap-2"><span className="h-1.5 w-20 overflow-hidden rounded-full bg-muted" aria-hidden="true">
    <span className="block h-full rounded-full bg-primary" style={{ width: `${Math.min(100, percent)}%` }} /></span><span className="tabular-nums">{shareText(percent)}</span></span>
  const bucketColumns: DataTableColumn<SalesBucket>[] = [
    { head: granularity === 'DAY' ? 'Ngày' : granularity === 'WEEK' ? 'Tuần' : 'Tháng', nowrap: true, cell: row => <span data-bucket={bucketKey(row)}>{bucketLabel(row, granularity)}</span> },
    { head: 'Số đơn', nowrap: true, cell: row => <span className="tabular-nums" data-figure="ordersSold">{count(row.ordersSold)}</span> },
    { head: 'Doanh số sau giảm', nowrap: true, cell: row => <span className="tabular-nums" data-figure="netSales">{money(row.netSales)}</span> },
    { head: 'Hoàn đơn đã giao', nowrap: true, secondary: true, cell: row => <span className="tabular-nums" data-figure="deliveredRefunds">{money(row.deliveredRefunds)}</span> },
    { head: 'Doanh thu thuần', nowrap: true, cell: row => <span className={cn('tabular-nums font-semibold', (row.netRevenue ?? 0) < 0 && 'text-destructive')} data-figure="netRevenue">{money(row.netRevenue)}</span> },
  ]
  const productColumns: DataTableColumn<ProductSales>[] = [
    { head: 'Sản phẩm', cell: row => <span data-product={row.productId}>{row.name}{row.status === 'INACTIVE' ? <span className="text-xs text-muted-foreground"> · ngừng bán</span> : null}</span> },
    { head: 'Số hộp', nowrap: true, cell: row => <span className="tabular-nums" data-figure="quantity">{count(row.quantity)}</span> },
    { head: 'Doanh số', nowrap: true, cell: row => <span className="tabular-nums font-semibold" data-figure="netSales">{money(row.netSales)}</span> },
    { head: 'Tỷ trọng', nowrap: true, cell: row => <span data-figure="sharePercent">{bar(row.sharePercent ?? 0)}</span> },
  ]
  const machineColumns: DataTableColumn<MachineSales>[] = [
    { head: 'Máy', cell: row => <span data-machine={row.machineId}><span className="font-mono">{row.code}</span> · {row.name}</span> },
    { head: 'Số đơn', nowrap: true, cell: row => <span className="tabular-nums" data-figure="ordersSold">{count(row.ordersSold)}</span> },
    { head: 'Doanh thu thuần', nowrap: true, cell: row => <span className={cn('tabular-nums font-semibold', (row.netRevenue ?? 0) < 0 && 'text-destructive')} data-figure="netRevenue">{money(row.netRevenue)}</span> },
    { head: 'Tỷ trọng', nowrap: true, cell: row => bar(sharePercent(row.netRevenue, machineTotal)) },
  ]
  const byReason = refundsByReason(summary).filter(row => row.amount > 0)
  const more = (shown: boolean, total: number, toggle: () => void) => total > TOP_ROWS && <Button type="button" variant="outline" size="sm" className="mt-3 max-sm:h-11" onClick={toggle}>
    {shown ? `Chỉ xem ${TOP_ROWS} dòng đầu` : `Xem tất cả (${total})`}</Button>

  return <div className="grid gap-5" aria-busy={loading}>
    <p className="text-[13px] text-muted-foreground" data-scope>{scopeText(filters, machineName, productName)} · Lập lúc {formatDateTime(summary.generatedAt)}</p>

    <section aria-label="Số liệu chính" className="min-w-0">
      <dl className="grid grid-cols-2 gap-3 lg:grid-cols-4">
        {MAIN_FIGURES.map(key => <FigureCard key={key} figure={figure(key)} value={figureValue(summary, key)} previous={previous ? figureValue(previous, key) : undefined}
          compareWords={compareWords} main={key === 'netRevenue'}
          extra={key === 'moneyRefunded' && (pending?.count ?? 0) > 0 && <dd className="mt-2" data-pending>
            {canRefunds
              ? <Link to="/admin/refunds" className="inline-flex rounded-full bg-status-warning px-2 py-0.5 text-xs font-medium text-status-warning-foreground">{count(pending?.count)} khoản chờ hoàn · {money(pending?.amount)}</Link>
              : <span className="inline-flex rounded-full bg-status-warning px-2 py-0.5 text-xs font-medium text-status-warning-foreground">{count(pending?.count)} khoản chờ hoàn · {money(pending?.amount)}</span>}
          </dd>} />)}
      </dl>
      <details className="mt-3 rounded-lg border px-3.5 py-2.5">
        <summary className="cursor-pointer text-[13px] font-medium">Chi tiết các khoản</summary>
        <dl className="mt-2 grid gap-x-6 gap-y-1 text-[13px] sm:grid-cols-2 lg:grid-cols-3">
          {others.map(item => <div key={item.key} className="flex justify-between gap-3 border-b py-1.5" title={item.hint}>
            <dt className="text-muted-foreground">{item.label}</dt><dd data-total={item.key} className="font-medium tabular-nums">{figureText(item, figureValue(summary, item.key))}</dd>
          </div>)}
        </dl>
      </details>
    </section>

    {!hasActivity(summary)
      ? <div className={cn(PANEL, 'grid justify-items-start gap-3')} role="status">
        <p>Không có đơn nào được giao, thanh toán hay hoàn tiền {machineName ? `ở máy ${machineName} ` : ''}{productName ? `cho sản phẩm ${productName} ` : ''}trong khoảng này.</p>
        <div className="flex flex-wrap gap-2">
          <Button type="button" variant="outline" size="sm" className="max-sm:h-11" onClick={onWiden}>Xem 30 ngày qua</Button>
          {onClearScope && <Button type="button" variant="outline" size="sm" className="max-sm:h-11" onClick={onClearScope}>Xem tất cả máy và sản phẩm</Button>}
        </div>
      </div>
      : <>
        <section aria-labelledby="revenue-trend" className={cn(PANEL, 'mb-0 min-w-0')}>
          <div className="mb-3 flex flex-wrap items-center justify-between gap-2">
            <h2 id="revenue-trend" className="text-base font-semibold">Doanh thu thuần {GRANULARITY_LABELS[granularity].toLowerCase()}</h2>
            <div role="group" aria-label="Cách xem" className="flex gap-1 rounded-lg border bg-muted/40 p-1">
              {(['chart', 'table'] as const).map(mode => <Button key={mode} type="button" size="sm" variant={view === mode ? 'default' : 'ghost'} aria-pressed={view === mode}
                className="border-0 max-sm:h-11" onClick={() => setView(mode)}>{mode === 'chart' ? 'Biểu đồ' : 'Bảng'}</Button>)}
            </div>
          </div>
          {view === 'chart'
            ? <BarChart title={`Doanh thu thuần ${GRANULARITY_LABELS[granularity].toLowerCase()}`} legend="Doanh thu thuần (doanh số sau giảm − hoàn đơn đã giao)" negativeLegend="Âm: tiền hoàn nhiều hơn doanh số"
              bars={buckets.map(bucket => ({ key: bucketKey(bucket), label: bucketLabel(bucket, granularity), short: bucketShortLabel(bucket, granularity), value: bucket.netRevenue ?? 0 }))}
              format={formatMoney} axis={compactMoney} className="mb-0 border-0 p-0" hideTitle />
            : <DataTable columns={bucketColumns} rows={buckets} rowKey={bucketKey} loading={loading} caption={`Doanh thu ${GRANULARITY_LABELS[granularity].toLowerCase()}`} />}
        </section>

        <Tabs defaultValue="products" className="min-w-0">
          <TabsList aria-label="Phân tích" className="overflow-y-hidden">
            <TabsTrigger value="products">Sản phẩm</TabsTrigger>
            <TabsTrigger value="machines">Máy</TabsTrigger>
            <TabsTrigger value="peak">Giờ cao điểm</TabsTrigger>
            <TabsTrigger value="refunds">Hoàn tiền</TabsTrigger>
          </TabsList>
          <TabsContent value="products">
            <div className="mb-2 flex flex-wrap items-center gap-2 text-[13px]">
              <span className="text-muted-foreground">Xếp theo:</span>
              {(['NET_SALES', 'QUANTITY'] as const).map(sort => <Button key={sort} type="button" size="sm" variant={filters.productSort === sort ? 'default' : 'outline'} aria-pressed={filters.productSort === sort}
                className="max-sm:h-11" onClick={() => onProductSort(sort)}>{sort === 'NET_SALES' ? 'Doanh số' : 'Số hộp'}</Button>)}
            </div>
            <DataTable columns={productColumns} rows={allProducts ? products : products.slice(0, TOP_ROWS)} rowKey={row => row.productId ?? row.sku ?? ''} loading={loading}
              caption="Doanh thu theo sản phẩm" empty="Không có sản phẩm nào có doanh số trong khoảng này." />
            {more(allProducts, products.length, () => setAllProducts(open => !open))}
          </TabsContent>
          <TabsContent value="machines">
            <DataTable columns={machineColumns} rows={allMachines ? machines : machines.slice(0, TOP_ROWS)} rowKey={row => row.machineId ?? row.code ?? ''} loading={loading}
              caption="Doanh thu theo máy" empty="Chưa có máy nào." />
            {more(allMachines, machines.length, () => setAllMachines(open => !open))}
          </TabsContent>
          <TabsContent value="peak"><PeakHoursSection report={report} /></TabsContent>
          <TabsContent value="refunds">
            {byReason.length
              ? <dl className="grid gap-x-6 gap-y-1 text-[13px] sm:grid-cols-2">
                {byReason.map(row => <div key={row.reason} className="flex justify-between gap-3 border-b py-1.5" data-reason={row.reason}>
                  <dt className="text-muted-foreground">{row.label}</dt><dd className="font-medium tabular-nums">{money(row.amount)}</dd>
                </div>)}
              </dl>
              : <p className="text-[13px] text-muted-foreground">Không có khoản hoàn tiền nào trong khoảng này.</p>}
            <p className={cn(HINT, 'mt-3!')}>Chỉ hoàn vì chất lượng hoặc lý do khác của đơn đã giao mới trừ vào doanh thu thuần.</p>
          </TabsContent>
        </Tabs>
      </>}

    <details className="text-[13px] text-muted-foreground">
      <summary className="cursor-pointer font-medium text-foreground">Cách tính số liệu</summary>
      <ul className="mt-2 grid list-disc gap-0.5 pl-5">
        <li>Doanh số chỉ gồm đơn đã giao hộp, tính vào thời điểm đơn hoàn tất (nhả hộp xong), theo giờ Việt Nam. Đơn hủy, hết hạn, thanh toán lỗi hay nhả hàng lỗi không phải doanh số.</li>
        <li>Doanh số gốc − Tiền giảm (giảm giá cận hạn) = Doanh số sau giảm. Doanh số sau giảm − Hoàn đơn đã giao = Doanh thu thuần (có thể âm khi kỳ chỉ có tiền hoàn).</li>
        <li>Tiền hoàn tính vào lúc hoàn tiền, nên có thể rơi vào kỳ sau ngày bán. Tiền đã thu tính theo lúc khách trả (góc nhìn dòng tiền), nên có thể khác doanh số.</li>
        <li>Kỳ đến 31 ngày chia theo ngày, đến 6 tháng chia theo tuần (bắt đầu thứ Hai), dài hơn chia theo tháng. So sánh với kỳ ngay trước có cùng số ngày và cùng bộ lọc.</li>
        <li>Mọi con số do máy chủ tính. File CSV và PDF do máy chủ tạo từ cùng bộ lọc.</li>
      </ul>
    </details>
  </div>
}

const HEAT = ['', 'bg-primary/15', 'bg-primary/30', 'bg-primary/50', 'bg-primary text-primary-foreground']

/** Peak hours: orders per hour of the day (chart + busiest hours) and the weekday × hour matrix as a real table. */
function PeakHoursSection({ report }: { report: SalesReport }) {
  const hours = hoursOfDay(report.peak)
  const busiest = busiestHours(report.peak)
  const matrix = report.peak.weekdayHours ?? []
  const max = matrixMax(matrix)
  return <section aria-label="Giờ cao điểm" className="grid min-w-0 gap-3">
    <p className={HINT}>
      Theo giờ đơn giao xong, cộng dồn mọi ngày trong khoảng.
      {busiest.length > 0 && <> Đông nhất: {busiest.map(row => `${hourLabel(row.hour)} (${count(row.ordersSold)} đơn)`).join(', ')}.</>}
    </p>
    <BarChart title="Số đơn theo giờ trong ngày" legend="Số đơn đã giao trong khung giờ" room={12}
      bars={hours.map(row => ({ key: `h${row.hour}`, label: hourLabel(row.hour), short: `${row.hour}h`, value: row.ordersSold }))}
      format={value => `${count(value)} đơn`} axis={value => count(value)} />
    <details className={cn(PANEL, 'mb-0')}>
      <summary className="cursor-pointer text-sm font-medium">Bảng theo thứ trong tuần và giờ</summary>
      <div className="mt-3 overflow-x-auto" tabIndex={0} role="region" aria-label="Bảng số đơn theo thứ và giờ, cuộn ngang">
        <table className="w-max border-collapse text-[11px] tabular-nums">
          <caption className="sr-only">Số đơn đã giao theo thứ (thứ Hai trước) và giờ trong ngày</caption>
          <thead><tr><th scope="col" className="px-1 py-0.5 text-left font-medium">Thứ</th>
            {Array.from({ length: 24 }, (_, hour) => <th key={hour} scope="col" className="w-7 px-0.5 py-0.5 text-center font-medium text-muted-foreground">{hour}h</th>)}</tr></thead>
          <tbody>{WEEKDAYS.map((day, index) => <tr key={day.short}>
            <th scope="row" className="px-1 py-0.5 text-left font-medium"><abbr title={day.long} className="no-underline">{day.short}</abbr></th>
            {Array.from({ length: 24 }, (_, hour) => {
              const value = matrix[index]?.[hour] ?? 0
              return <td key={hour} className={cn('h-6 w-7 border border-border/60 text-center', HEAT[heatLevel(value, max)], !value && 'text-muted-foreground/60')}
                title={`${day.long}, ${hourLabel(hour)}: ${count(value)} đơn`}>{value || ''}</td>
            })}
          </tr>)}</tbody>
        </table>
      </div>
    </details>
  </section>
}

export default RevenueReportPage
