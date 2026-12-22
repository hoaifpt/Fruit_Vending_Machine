// O1 Tổng quan (FE 9.2): sales of today and of the last 7 days, and the refunds waiting, for REPORT_SALES_READ holders.
// Today and the pending refunds come with the dashboard (`today`, `refunds`: the server only sends them with that
// permission); the 7 days are GET /reports/sales/summary for the same range as the report the link opens, so the numbers
// equal the report's by construction. Same definitions as the report: a sale is a delivered order at completed_at.
import { Activity, Banknote, Store, TrendingUp } from 'lucide-react'
import { useState } from 'react'
import type { ReactNode } from 'react'
import { ApiError, serverNow } from '../../api/client.ts'
import { paymentsApi } from '../../api/resources.ts'
import type { DashboardOverview, Payment, SalesSummary } from '../../api/resources.ts'
import { Button } from '../../components/ui/button.tsx'
import { cn } from '../../lib/cn.ts'
import { formatDate, formatMoney } from '../../lib/format.ts'
import { Link, Loading } from '../kit.tsx'
import { vietnamDate } from '../maintenance-schedules.ts'
import { COLLECTED_HINT, OVERVIEW_POLL_MS, REFUNDS_PATH, collectedOf, collectedText, trendOf, vietnamDayRange, weekDetailText } from '../overview.ts'
import { LINK } from '../payment-parts.tsx'
import { BarChart, RankBars } from '../chart-parts.tsx'
import { bucketKey, bucketLabel, bucketShortLabel, busiestHours, compactMoney, hourLabel, hoursOfDay, OVERVIEW_PERIODS, loadOverviewCharts, loadWeekSummary, machineActivity, machineSalesPath, overviewChartRange, overviewWeek, revenueHref } from '../revenue.ts'
import type { OverviewCharts as ChartsData, OverviewPeriod } from '../revenue.ts'
import { errorMessage, useApi } from '../useApi.ts'
import type { ApiState } from '../useApi.ts'
import { useSession } from '../useSession.ts'

/** Every payment created on the Vietnam day `date` (at most 10 pages of 100). */
async function loadDayPayments(date: string, signal: AbortSignal): Promise<Payment[]> {
  const out: Payment[] = []
  for (let page = 0; page < 10; page++) {
    const data = await paymentsApi.list({ ...vietnamDayRange(date), page, size: 100 }, signal)
    out.push(...data.content)
    if (page + 1 >= data.totalPages) break
  }
  return out
}

export function OverviewRevenue({ dashboard, refresh }: { dashboard: DashboardOverview; refresh: number }) {
  const { can } = useSession()
  const canPayments = can('PAYMENT_READ')
  const today = dashboard.today?.date ?? vietnamDate(serverNow())
  const week = overviewWeek(today)
  const state = useApi(signal => loadWeekSummary(today, signal), `overview-week|${today}|${refresh}`, { pollMs: OVERVIEW_POLL_MS })
  const summary = state.data && state.data.filters?.from === week.from && state.data.filters?.to === week.to ? state.data : undefined
  // Net sales count delivered orders only; the money taken today also includes orders that failed to dispense.
  const payments = useApi(signal => canPayments ? loadDayPayments(today, signal) : Promise.resolve(null), `overview-payments|${today}|${refresh}|${canPayments}`, { pollMs: OVERVIEW_POLL_MS })
  const collected = payments.data ? collectedOf(payments.data) : undefined
  const trend = trendOf(dashboard.today)

  return <section aria-labelledby="overview-revenue" data-block="revenue" className="flex min-w-0 flex-col gap-3 rounded-xl border bg-card p-4 md:col-span-2">
    <header className="flex items-start gap-3">
      <span aria-hidden="true" className="grid size-9 shrink-0 place-items-center rounded-lg bg-muted text-muted-foreground"><Banknote className="size-4.5" /></span>
      <div className="min-w-0 flex-1">
        <h2 id="overview-revenue" className="text-base font-semibold">Doanh thu</h2>
      </div>
    </header>
    <div className="grid gap-4 sm:grid-cols-3">
      <div data-period="today" className="flex min-w-0 flex-col gap-1">
        <h3 className="text-[13px] font-medium text-muted-foreground">Hôm nay ({formatDate(today)})</h3>
        {dashboard.today
          ? <>
            <p className="text-2xl leading-tight font-semibold tabular-nums wrap-break-word">
              <span data-figure="netSales">{formatMoney(dashboard.today.netSales ?? 0)}</span> <span className="text-xs font-normal text-muted-foreground">doanh số</span>
            </p>
            <p className="text-xs text-muted-foreground">
              <span data-figure="ordersSold">{(dashboard.today.ordersSold ?? 0).toLocaleString('vi-VN')}</span> đơn đã giao
              {trend && <> · <span data-trend={trend.direction} className={cn(trend.direction === 'up' && 'text-status-success-foreground', trend.direction === 'down' && 'text-destructive')}>{trend.text}</span></>}
            </p>
            {collected && collected.count > 0 && <p className="text-xs text-muted-foreground" data-figure="collected" title={COLLECTED_HINT}>{collectedText(collected, dashboard.today.netSales)}</p>}
            <Link to={revenueHref({ from: today, to: today })} className={cn(LINK, 'mt-auto w-fit pt-1 text-[13px]')}>Mở báo cáo hôm nay</Link>
          </>
          : <p role="status" className="text-[13px] text-muted-foreground">Máy chủ không gửi số doanh thu cho tài khoản này (cần quyền xem báo cáo bán hàng). Liên hệ quản trị viên nếu công việc cần, rồi đăng nhập lại.</p>}
      </div>

      <div data-period="week" className="flex min-w-0 flex-col gap-1">
        <h3 className="text-[13px] font-medium text-muted-foreground">7 ngày qua ({formatDate(week.from)} – {formatDate(week.to)})</h3>
        <WeekBody state={state} summary={summary} />
        <Link to={revenueHref(week)} className={cn(LINK, 'mt-auto w-fit pt-1 text-[13px]')}>Mở báo cáo 7 ngày</Link>
      </div>

      <div data-period="refunds" className="flex min-w-0 flex-col gap-1">
        <h3 className="text-[13px] font-medium text-muted-foreground">Chờ hoàn tiền (hiện tại)</h3>
        {dashboard.refunds
          ? <>
            <p className="text-2xl leading-tight font-semibold tabular-nums wrap-break-word">
              <span data-figure="pendingAmount">{formatMoney(dashboard.refunds.pendingAmount ?? 0)}</span>
            </p>
            <p className="text-xs text-muted-foreground"><span data-figure="pendingCount">{(dashboard.refunds.pendingCount ?? 0).toLocaleString('vi-VN')}</span> khoản chờ hoàn</p>
            {can('REFUND_READ') && <Link to={REFUNDS_PATH} className={cn(LINK, 'mt-auto w-fit pt-1 text-[13px]')}>Mở màn Hoàn tiền</Link>}
          </>
          : <p className="text-[13px] text-muted-foreground">—</p>}
      </div>
    </div>
  </section>
}

const count = (value: number) => value.toLocaleString('vi-VN')

/**
 * Charts grouped by day (7 days), ISO week (8 weeks) or month (12 months), same definitions as the report:
 * - dashboard: "Đồ thị doanh thu" (GET /reports/sales/timeseries), "Đồ thị hoạt động" (orders by hour of day, GET
 *   /reports/sales/peak-hours) and, with `byMachine`, "Hoạt động theo máy" (GET /reports/sales/machines);
 * - `machineId` (machine detail): that machine's figures of the period (summary), its revenue and its orders per bucket.
 */
export function OverviewCharts({ today, refresh, machineId = '', byMachine = false }: { today: string; refresh: number; machineId?: string; byMachine?: boolean }) {
  const [period, setPeriod] = useState<OverviewPeriod>('day')
  const range = overviewChartRange(period, today)
  const scoped = !!machineId
  const state = useApi(signal => loadOverviewCharts(period, today, signal, { machineId, byMachine }),
    `overview-charts|${period}|${today}|${machineId}|${byMachine}|${refresh}`, { pollMs: OVERVIEW_POLL_MS })
  const charts = state.data && state.data.from === range.from && state.data.to === range.to && state.data.granularity === range.granularity && state.data.machineId === machineId ? state.data : undefined
  const span = `${formatDate(range.from)} – ${formatDate(range.to)}`
  const periodLabel = OVERVIEW_PERIODS.find(item => item.key === period)?.span ?? ''
  const unit = range.granularity === 'MONTH' ? 'tháng' : range.granularity === 'WEEK' ? 'tuần' : 'ngày'
  const report = revenueHref({ from: range.from, to: range.to, granularity: range.granularity, machineId })
  return <div className="grid min-w-0 gap-4 md:col-span-2 md:grid-cols-2">
    <div role="group" aria-label="Khoảng thời gian của đồ thị" data-control="chart-period" className="flex flex-wrap items-center gap-2 md:col-span-2">
      <span className="text-[13px] text-muted-foreground">Xem theo:</span>
      {OVERVIEW_PERIODS.map(item => <Button key={item.key} type="button" size="sm" variant={item.key === period ? 'default' : 'outline'} aria-pressed={item.key === period}
        className="max-sm:h-11" onClick={() => setPeriod(item.key)}>{item.label}</Button>)}
      <span className="text-xs text-muted-foreground">{periodLabel} ({span})</span>
    </div>
    {scoped && <PeriodFigures state={state} charts={charts} />}
    <ChartBlock id="revenue-chart" icon={TrendingUp} title="Đồ thị doanh thu"
      state={state} charts={charts} link={{ to: report, label: scoped ? 'Mở báo cáo doanh thu của máy' : 'Mở báo cáo doanh thu' }}
      render={data => {
        const buckets = data.series.buckets ?? []
        // N12e: a chart of zeros says so in words, like the order chart.
        const empty = buckets.every(bucket => !bucket.netRevenue)
        return <BarChart title={`Doanh thu thuần theo ${unit}`} className="border-0 p-0! shadow-none" room={range.granularity === 'DAY' ? 8 : 6}
          note={empty ? (scoped ? 'Máy chưa có doanh thu trong khoảng này.' : 'Chưa có doanh thu trong khoảng này (chưa có đơn nào được giao).') : undefined}
          legend="Doanh thu thuần (doanh số sau giảm − hoàn đơn đã giao)" negativeLegend="Âm: tiền hoàn nhiều hơn doanh số"
          bars={buckets.map(bucket => ({ key: bucketKey(bucket), label: bucketLabel(bucket, data.granularity), short: bucketShortLabel(bucket, data.granularity), value: bucket.netRevenue ?? 0 }))}
          format={formatMoney} axis={compactMoney} />
      }} />
    {scoped
      ? <ChartBlock id="activity-chart" icon={Activity} title="Đồ thị hoạt động"
        state={state} charts={charts} link={{ to: report, label: 'Xem giờ cao điểm của máy trong báo cáo' }}
        render={data => {
          const buckets = data.series.buckets ?? []
          const busiest = busiestHours(data.peak)
          return <BarChart title={`Số đơn theo ${unit}`} className="border-0 p-0! shadow-none" room={range.granularity === 'DAY' ? 8 : 6}
            note={busiest.length ? `Giờ đông nhất: ${busiest.map(row => `${hourLabel(row.hour)} (${count(row.ordersSold)} đơn)`).join(', ')}.` : 'Máy chưa giao đơn nào trong khoảng này.'}
            legend="Số đơn đã giao"
            bars={buckets.map(bucket => ({ key: bucketKey(bucket), label: bucketLabel(bucket, data.granularity), short: bucketShortLabel(bucket, data.granularity), value: bucket.ordersSold ?? 0 }))}
            format={value => `${count(value)} đơn`} axis={count} />
        }} />
      : <ChartBlock id="activity-chart" icon={Activity} title="Đồ thị hoạt động"
        state={state} charts={charts} link={{ to: report, label: 'Xem giờ cao điểm trong báo cáo' }}
        render={data => {
          const busiest = busiestHours(data.peak)
          return <BarChart title="Số đơn theo giờ" className="border-0 p-0! shadow-none" room={8}
            note={busiest.length ? `Đông nhất: ${busiest.map(row => `${hourLabel(row.hour)} (${count(row.ordersSold)} đơn)`).join(', ')}.` : 'Chưa có đơn nào được giao trong khoảng này.'}
            legend="Số đơn đã giao trong khung giờ"
            bars={hoursOfDay(data.peak).map(row => ({ key: `h${row.hour}`, label: hourLabel(row.hour), short: `${row.hour}h`, value: row.ordersSold }))}
            format={value => `${count(value)} đơn`} axis={count} />
        }} />}
    {byMachine && !scoped && <ChartBlock id="machine-activity" icon={Store} title="Hoạt động theo máy" wide
      state={state} charts={charts} link={{ to: report, label: 'So sánh các máy trong báo cáo' }}
      render={data => {
        const { rows, idle, total } = machineActivity(data.machines)
        if (!total) return <p className="text-[13px] text-muted-foreground">Chưa có máy nào được đăng ký.</p>
        return <RankBars label="Doanh thu thuần theo máy" format={formatMoney}
          note={idle ? `${count(idle)} máy không bán được đơn nào trong khoảng này.` : undefined}
          empty="Chưa máy nào giao đơn trong khoảng này."
          rows={rows.map(row => ({
            key: row.machineId || row.code, value: row.netRevenue,
            label: <Link to={machineSalesPath(row.machineId)} className={LINK}><span className="font-mono">{row.code}</span> · {row.name}</Link>,
            detail: `${count(row.ordersSold)} đơn`,
          }))} />
      }} />}
  </div>
}

/** Machine tab: the period's figures of this machine (GET /reports/sales/summary?machineId). */
function PeriodFigures({ state, charts }: { state: ApiState<ChartsData>; charts: ChartsData | undefined }) {
  const summary = charts?.summary
  if (!summary) return state.error ? null : <div className="md:col-span-2"><Loading label="Đang tải số liệu của máy…" rows={1} /></div>
  const figures: { key: string; label: string; value: string; tone?: boolean }[] = [
    { key: 'netRevenue', label: 'Doanh thu thuần', value: formatMoney(summary.netRevenue ?? 0), tone: (summary.netRevenue ?? 0) < 0 },
    { key: 'ordersSold', label: 'Đơn đã giao', value: count(summary.ordersSold ?? 0) },
    { key: 'averageOrderValue', label: 'Giá trị trung bình / đơn', value: formatMoney(summary.averageOrderValue ?? 0) },
    { key: 'failedDispenses', label: 'Đơn nhả hàng lỗi', value: count(summary.failedDispenses ?? 0), tone: (summary.failedDispenses ?? 0) > 0 },
  ]
  return <dl data-block="machine-figures" className="grid grid-cols-2 gap-3 rounded-xl border bg-card p-4 md:col-span-2 lg:grid-cols-4">
    {figures.map(figure => <div key={figure.key} data-figure={figure.key} className="grid min-w-0 gap-0.5">
      <dt className="text-xs text-muted-foreground">{figure.label}</dt>
      <dd className={cn('text-xl leading-tight font-semibold tabular-nums wrap-break-word', figure.tone && 'text-destructive')}>{figure.value}</dd>
    </div>)}
  </dl>
}

function ChartBlock({ id, icon: Icon, title, hint, state, charts, link, render, wide = false }: {
  id: string; icon: typeof Activity; title: string; hint?: string; state: ApiState<ChartsData>; charts: ChartsData | undefined
  link: { to: string; label: string }; render: (charts: ChartsData) => ReactNode; wide?: boolean
}) {
  const status = state.error instanceof ApiError ? state.error.status : undefined
  let body: ReactNode
  if (charts) body = render(charts)
  else if (status === 403) body = <p role="alert" className="text-[13px] text-muted-foreground">Máy chủ từ chối: tài khoản của bạn không có quyền xem báo cáo bán hàng. Liên hệ quản trị viên để được cấp quyền, rồi đăng nhập lại.</p>
  else if (state.error) body = <div role="alert" className="grid justify-items-start gap-2 text-[13px] text-destructive">
    <p>Không tải được đồ thị: {errorMessage(state.error)}</p>
    <Button type="button" variant="outline" size="sm" className="max-sm:h-11" onClick={state.reload}>Thử lại</Button>
  </div>
  else body = <Loading label="Đang tải đồ thị…" rows={4} />
  return <section aria-labelledby={`overview-${id}`} data-block={id} className={cn('flex min-w-0 flex-col gap-3 rounded-xl border bg-card p-4', wide && 'md:col-span-2')}>
    <header className="flex items-start gap-3">
      <span aria-hidden="true" className="grid size-9 shrink-0 place-items-center rounded-lg bg-muted text-muted-foreground"><Icon className="size-4.5" /></span>
      <div className="min-w-0 flex-1">
        <h2 id={`overview-${id}`} className="text-base font-semibold">{title}</h2>
        {hint && <p className="mt-0.5! text-xs text-muted-foreground">{hint}</p>}
      </div>
    </header>
    {body}
    {charts && state.error && <p role="status" className="text-xs text-destructive">Chưa làm mới được ({errorMessage(state.error)}); đang hiện số lần trước.</p>}
    <Link to={link.to} className={cn(LINK, 'mt-auto w-fit text-[13px]')}>{link.label}</Link>
  </section>
}

function WeekBody({ state, summary }: { state: ApiState<SalesSummary>; summary: SalesSummary | undefined }) {
  const status = state.error instanceof ApiError ? state.error.status : undefined
  if (!summary) {
    if (status === 403) return <p role="alert" className="text-[13px] text-muted-foreground">Máy chủ từ chối: tài khoản của bạn không có quyền xem doanh thu. Liên hệ quản trị viên để được cấp quyền, rồi đăng nhập lại.</p>
    if (status === 401) return <p role="status" className="text-[13px] text-muted-foreground">Phiên đăng nhập đã hết hạn. Đang chuyển đến trang đăng nhập…</p>
    if (state.error) return <div role="alert" className="grid justify-items-start gap-2 text-[13px] text-destructive">
      <p>Không tải được: {errorMessage(state.error)}</p>
      <Button type="button" variant="outline" size="sm" className="max-sm:h-11" onClick={state.reload}>Thử lại</Button>
    </div>
    return <Loading label="Đang tải doanh thu 7 ngày…" rows={2} />
  }
  const netRevenue = summary.netRevenue ?? 0
  return <>
    <p className={cn('text-2xl leading-tight font-semibold tabular-nums wrap-break-word', netRevenue < 0 && 'text-destructive')}>
      <span data-figure="netRevenue">{formatMoney(netRevenue)}</span> <span className="text-xs font-normal text-muted-foreground">doanh thu thuần</span>
    </p>
    <p className="text-xs text-muted-foreground" data-figure="weekDetail">{weekDetailText(summary)}</p>
    {state.error && <p role="status" className="text-xs text-destructive">Chưa làm mới được ({errorMessage(state.error)}); đang hiện số lần trước.</p>}
  </>
}
