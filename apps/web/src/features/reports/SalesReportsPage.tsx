import * as Tooltip from '@radix-ui/react-tooltip';
import { useCallback, useEffect, useState } from 'react';
import { Download, Info } from 'lucide-react';
import { toast } from 'sonner';
import { apiDownloadBlob, apiRequest } from '@/api/client';
import { getUserErrorMessage } from '@/api/errors';
import { formatVnd, toVnDateParam } from '@/shared/lib/format';
import { Button } from '@/shared/ui/Button';
import { Card, CardHeader } from '@/shared/ui/Card';
import { ErrorState, LoadingState } from '@/shared/ui/StateViews';

interface SalesSummary {
  ordersSold?: number;
  grossSales?: number;
  discounts?: number;
  netSales: number;
  deliveredRefunds: number;
  netRevenue: number;
  moneyCollected: number;
}

interface TopProductRow {
  productId?: string;
  sku?: string;
  name?: string;
  productName?: string;
  quantity: number;
  netSales: number;
}

interface MachineSalesRow {
  machineId?: string;
  code?: string;
  name?: string;
  machineCode?: string;
  machineName?: string;
  ordersSold?: number;
  ordersCount?: number;
  netSales: number;
}

function MetricTooltip({ label, hint }: { label: string; hint: string }) {
  return (
    <Tooltip.Provider delayDuration={150}>
      <Tooltip.Root>
        <Tooltip.Trigger asChild>
          <span className="inline-flex items-center gap-1 text-xs font-medium text-slate-500 cursor-help">
            {label}
            <Info className="h-3.5 w-3.5 text-slate-400" />
          </span>
        </Tooltip.Trigger>
        <Tooltip.Portal>
          <Tooltip.Content className="z-50 max-w-xs rounded-xl bg-slate-900 px-3 py-2 text-xs text-white shadow-lg">
            {hint}
          </Tooltip.Content>
        </Tooltip.Portal>
      </Tooltip.Root>
    </Tooltip.Provider>
  );
}

export function SalesReportsPage() {
  const [from, setFrom] = useState(() => {
    const d = new Date();
    d.setDate(d.getDate() - 7);
    return toVnDateParam(d);
  });
  const [to, setTo] = useState(() => toVnDateParam(new Date()));
  const [summary, setSummary] = useState<SalesSummary | null>(null);
  const [topProducts, setTopProducts] = useState<TopProductRow[]>([]);
  const [machineRows, setMachineRows] = useState<MachineSalesRow[]>([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [exporting, setExporting] = useState(false);

  const load = useCallback(async () => {
    if (from > to) {
      setError('Ngày bắt đầu không được lớn hơn ngày kết thúc.');
      setLoading(false);
      return;
    }
    const diffDays = Math.ceil((Date.parse(to) - Date.parse(from)) / (1000 * 60 * 60 * 24));
    if (diffDays > 366) {
      setError('Khoảng thời gian báo cáo tối đa 366 ngày.');
      setLoading(false);
      return;
    }
    setLoading(true);
    setError(null);
    try {
      const [sumRes, prodRes, machRes] = await Promise.all([
        apiRequest<SalesSummary>('/reports/sales/summary', { query: { from, to } }),
        apiRequest<{ products?: TopProductRow[] } | TopProductRow[]>('/reports/sales/products', {
          query: { from, to, sortBy: 'NET_SALES', limit: 10 },
        }).catch(() => null),
        apiRequest<{ machines?: MachineSalesRow[] } | MachineSalesRow[]>('/reports/sales/machines', {
          query: { from, to },
        }).catch(() => null),
      ]);
      setSummary(sumRes.data);
      const prodData = prodRes?.data;
      const machData = machRes?.data;
      setTopProducts(Array.isArray(prodData) ? prodData : (prodData?.products ?? []));
      setMachineRows(Array.isArray(machData) ? machData : (machData?.machines ?? []));
    } catch (err) {
      setError(getUserErrorMessage(err));
    } finally {
      setLoading(false);
    }
  }, [from, to]);

  useEffect(() => {
    void load();
  }, [load]);

  const handleExport = async (format: 'CSV' | 'PDF') => {
    setExporting(true);
    try {
      const { blob, filename } = await apiDownloadBlob('/reports/sales/export', { from, to, format });
      const url = URL.createObjectURL(blob);
      const a = document.createElement('a');
      a.href = url;
      a.download = filename || `freshvend-sales-${from}-${to}.${format.toLowerCase()}`;
      a.click();
      URL.revokeObjectURL(url);
    } catch (err) {
      toast.error(getUserErrorMessage(err));
    } finally {
      setExporting(false);
    }
  };

  return (
    <div className="space-y-6">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div>
          <h1 className="text-2xl font-bold text-slate-900">Báo cáo doanh thu (Admin)</h1>
          <p className="text-sm text-slate-500">Doanh số tính theo ngày giao hàng (completed_at); hoàn tiền tính theo ngày hoàn (refunded_at)</p>
        </div>

        <div className="flex gap-2">
          <Button variant="outline" loading={exporting} onClick={() => void handleExport('CSV')}>
            <Download className="h-4 w-4" />
            Xuất CSV
          </Button>
          <Button loading={exporting} onClick={() => void handleExport('PDF')}>
            <Download className="h-4 w-4" />
            Xuất PDF
          </Button>
        </div>
      </div>

      <Card className="p-4 flex flex-wrap items-end gap-3">
        <div>
          <label className="block text-xs font-medium text-slate-600 mb-1">Từ ngày (VN)</label>
          <input
            type="date"
            value={from}
            onChange={(e) => setFrom(e.target.value)}
            className="rounded-xl border border-slate-200 px-3 py-2 text-sm"
          />
        </div>
        <div>
          <label className="block text-xs font-medium text-slate-600 mb-1">Đến ngày (VN)</label>
          <input
            type="date"
            value={to}
            onChange={(e) => setTo(e.target.value)}
            className="rounded-xl border border-slate-200 px-3 py-2 text-sm"
          />
        </div>
        <Button onClick={() => void load()}>Áp dụng</Button>
      </Card>

      {loading ? (
        <LoadingState />
      ) : error || !summary ? (
        <ErrorState message={error || 'Chưa có dữ liệu báo cáo.'} onRetry={() => void load()} />
      ) : (
        <>
          <div className="grid grid-cols-1 sm:grid-cols-2 xl:grid-cols-4 gap-4">
            <Card variant="hero">
              <p className="text-xs text-emerald-100/80">Doanh thu thuần (Net Revenue)</p>
              <p className="mt-2 text-3xl font-extrabold">{formatVnd(summary.netRevenue)}</p>
            </Card>
            <Card>
              <MetricTooltip label="Doanh số bán (Net Sales)" hint="Tổng tiền các đơn giao thành công trong kỳ (theo completed_at), đã trừ giảm giá." />
              <p className="mt-2 text-2xl font-bold text-slate-900">{formatVnd(summary.netSales)}</p>
            </Card>
            <Card>
              <MetricTooltip label="Tiền đã hoàn (Delivered Refunds)" hint="Tổng tiền hoàn được ghi nhận trong kỳ (theo refunded_at)." />
              <p className="mt-2 text-2xl font-bold text-rose-600">{formatVnd(summary.deliveredRefunds)}</p>
            </Card>
            <Card>
              <MetricTooltip label="Thực thu cổng thanh toán" hint="Tổng tiền thanh toán thành công thu về trong kỳ." />
              <p className="mt-2 text-2xl font-bold text-slate-900">{formatVnd(summary.moneyCollected)}</p>
            </Card>
          </div>

          <div className="grid grid-cols-1 lg:grid-cols-2 gap-4">
            <Card>
              <CardHeader title="Top sản phẩm theo doanh số" />
              {topProducts.length === 0 ? (
                <p className="text-sm text-slate-500">Chưa có dữ liệu bán hàng trong khoảng thời gian này.</p>
              ) : (
                <div className="space-y-2 text-sm">
                  {topProducts.map((p, idx) => (
                    <div key={p.productId || idx} className="flex justify-between py-2 border-b border-slate-100">
                      <span>
                        {p.name || p.productName || 'Sản phẩm'} ({p.quantity} hộp)
                      </span>
                      <strong className="text-[#14532D]">{formatVnd(p.netSales)}</strong>
                    </div>
                  ))}
                </div>
              )}
            </Card>

            <Card>
              <CardHeader title="Doanh số theo máy" />
              {machineRows.length === 0 ? (
                <p className="text-sm text-slate-500">Chưa có dữ liệu máy trong khoảng thời gian này.</p>
              ) : (
                <div className="space-y-2 text-sm">
                  {machineRows.map((m, idx) => (
                    <div key={m.machineId || idx} className="flex justify-between py-2 border-b border-slate-100">
                      <span>
                        {m.code || m.machineCode} — {m.name || m.machineName} ({m.ordersSold ?? m.ordersCount ?? 0} đơn)
                      </span>
                      <strong className="text-[#14532D]">{formatVnd(m.netSales)}</strong>
                    </div>
                  ))}
                </div>
              )}
            </Card>
          </div>
        </>
      )}
    </div>
  );
}
