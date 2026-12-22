// "Doanh thu & hoạt động" tab of C3 Chi tiết máy (REPORT_SALES_READ): this machine's figures for the period (orders,
// net revenue, average order, failed dispenses), its net revenue and its orders per day (7 days), ISO week (8 weeks)
// or month (12 months), and its busiest hours. Every number is GET /reports/sales/* with machineId = this machine, the
// same definitions as Báo cáo bán hàng (a sale is a delivered order at completed_at, refunds at refunded_at).
import { useState } from 'react'
import { RefreshCw } from 'lucide-react'
import { serverNow } from '../../api/client.ts'
import type { Machine } from '../../api/resources.ts'
import { Button } from '../../components/ui/button.tsx'
import { vietnamDate } from '../maintenance-schedules.ts'
import { OverviewCharts } from './OverviewRevenue.tsx'

function MachineSalesTab({ machine }: { machine: Machine }) {
  const [tick, setTick] = useState(0)
  const today = vietnamDate(serverNow())
  return <section aria-labelledby="machine-sales-title" className="grid gap-4">
    <header className="flex flex-wrap items-start justify-between gap-3">
      <div className="min-w-0 flex-1">
        <h2 id="machine-sales-title" className="text-base font-semibold">Doanh thu &amp; hoạt động của máy {machine.code}</h2>
        <p className="mt-0.5! text-xs text-muted-foreground">Chỉ tính đơn của máy này; cùng số liệu với Báo cáo bán hàng khi lọc theo máy. Tự làm mới mỗi 30 giây.</p>
      </div>
      <Button type="button" variant="outline" size="sm" className="max-sm:h-11" onClick={() => setTick(value => value + 1)}><RefreshCw aria-hidden="true" />Làm mới</Button>
    </header>
    <OverviewCharts today={today} refresh={tick} machineId={machine.id} />
  </section>
}

export default MachineSalesTab
