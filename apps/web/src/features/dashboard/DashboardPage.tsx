import { useCallback, useEffect, useState } from 'react';
import { AlertTriangle, ArrowUpRight, ClipboardList, Cpu, PackageCheck, RotateCcw } from 'lucide-react';
import { Link } from 'react-router-dom';
import { getUserErrorMessage } from '@/api/errors';
import { useAuth } from '@/features/auth/useAuth';
import { usePolling } from '@/shared/hooks/usePolling';
import { formatVnd } from '@/shared/lib/format';
import { Badge } from '@/shared/ui/Badge';
import { Button } from '@/shared/ui/Button';
import { Card, CardHeader } from '@/shared/ui/Card';
import { ErrorState, LoadingState } from '@/shared/ui/StateViews';
import { dashboardApi, type DashboardOverview } from './api';

export function DashboardPage() {
  const { isAdmin } = useAuth();
  const [overview, setOverview] = useState<DashboardOverview | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);

  const load = useCallback(async () => {
    try {
      const res = await dashboardApi.getOverview();
      setOverview(res.data);
      setError(null);
    } catch (err) {
      setError(getUserErrorMessage(err));
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    void load();
  }, [load]);

  usePolling(load, 30_000);

  if (loading) return <LoadingState message="Đang tải tổng quan vận hành..." />;
  if (error || !overview) return <ErrorState message={error || 'Không tải được tổng quan.'} onRetry={() => void load()} />;

  const onlinePct =
    overview.machinesTotal && overview.machinesTotal > 0
      ? Math.round(((overview.machinesOnline ?? 0) / overview.machinesTotal) * 100)
      : 0;

  return (
    <div className="space-y-6">
      {/* Header */}
      <div className="flex flex-wrap items-center justify-between gap-4">
        <div>
          <h1 className="text-2xl font-bold text-slate-900">
            {isAdmin ? 'Tổng quan hệ thống' : 'Bảng điều khiển Nhân viên'}
          </h1>
          <p className="text-sm text-slate-500">
            {isAdmin
              ? 'Theo dõi doanh thu, tình trạng đội máy và các đầu việc cần xử lý'
              : 'Theo dõi phiếu công việc được giao, cảnh báo và tình trạng máy'}
          </p>
        </div>

        <div className="flex flex-wrap gap-2.5">
          {isAdmin ? (
            <>
              <Link to="/admin/reports">
                <Button variant="outline">Xem báo cáo</Button>
              </Link>
              <Link to="/admin/work-orders">
                <Button>+ Tạo phiếu công việc</Button>
              </Link>
            </>
          ) : (
            <>
              <Link to="/admin/alerts">
                <Button variant="outline">Xem cảnh báo</Button>
              </Link>
              <Link to="/admin/work-orders">
                <Button>Việc của tôi</Button>
              </Link>
            </>
          )}
        </div>
      </div>

      {/* Row 1: 4-Column KPI Strip */}
      <div className="grid grid-cols-1 sm:grid-cols-2 xl:grid-cols-4 gap-4">
        {/* Hero Card: Admin sees revenue; Staff NEVER sees money fields */}
        <Card variant="hero" className="relative">
          <Link
            to={isAdmin ? '/admin/reports' : '/admin/work-orders'}
            className="absolute right-4 top-4 flex h-8 w-8 items-center justify-center rounded-full bg-white/15 text-white hover:bg-white/25"
            aria-label="Chi tiết"
          >
            <ArrowUpRight className="h-4 w-4" />
          </Link>
          {isAdmin ? (
            <>
              <p className="text-xs font-medium text-emerald-100/80">Doanh thu thuần hôm nay</p>
              <p className="mt-2 text-3xl font-extrabold">
                {formatVnd(overview.todayNetRevenue ?? overview.todayNetSales ?? 0)}
              </p>
              <p className="mt-2 text-xs text-emerald-100/90">
                {overview.todayCompletedOrdersCount ?? overview.todayOrdersCount ?? 0} đơn hoàn tất hôm nay
              </p>
            </>
          ) : (
            <>
              <p className="text-xs font-medium text-emerald-100/80">Phiếu đang giao cho tôi</p>
              <p className="mt-2 text-3xl font-extrabold">{overview.myActiveWorkOrdersCount ?? 0}</p>
              <p className="mt-2 text-xs text-emerald-100/90">
                Đơn hoàn tất hôm nay: {overview.todayCompletedOrdersCount ?? overview.todayOrdersCount ?? 0}
              </p>
            </>
          )}
        </Card>

        <Card className="relative">
          <Link
            to="/admin/machines"
            className="absolute right-4 top-4 flex h-8 w-8 items-center justify-center rounded-full bg-slate-100 text-slate-600 hover:bg-slate-200"
          >
            <ArrowUpRight className="h-4 w-4" />
          </Link>
          <p className="text-xs font-medium text-slate-500">Đội máy trực tuyến</p>
          <p className="mt-2 text-3xl font-extrabold text-slate-900">
            {overview.machinesOnline ?? 0}
            <span className="text-lg font-medium text-slate-400"> / {overview.machinesTotal ?? 0}</span>
          </p>
          <p className="mt-2 text-xs text-slate-500">
            Bảo trì: {overview.machinesMaintenance ?? 0} · Offline: {overview.machinesOffline ?? 0}
          </p>
        </Card>

        <Card className="relative">
          <Link
            to="/admin/alerts"
            className="absolute right-4 top-4 flex h-8 w-8 items-center justify-center rounded-full bg-slate-100 text-slate-600 hover:bg-slate-200"
          >
            <ArrowUpRight className="h-4 w-4" />
          </Link>
          <p className="text-xs font-medium text-slate-500">Cảnh báo đang mở</p>
          <p className="mt-2 text-3xl font-extrabold text-slate-900">{overview.openAlertsCount ?? 0}</p>
          <p className="mt-2 text-xs text-rose-600 font-medium">
            Nghiêm trọng (CRITICAL): {overview.criticalAlertsCount ?? 0}
          </p>
        </Card>

        <Card className="relative">
          <Link
            to="/admin/work-orders"
            className="absolute right-4 top-4 flex h-8 w-8 items-center justify-center rounded-full bg-slate-100 text-slate-600 hover:bg-slate-200"
          >
            <ArrowUpRight className="h-4 w-4" />
          </Link>
          <p className="text-xs font-medium text-slate-500">Tồn kho & Phiếu</p>
          <p className="mt-2 text-3xl font-extrabold text-slate-900">{overview.openWorkOrdersCount ?? 0}</p>
          <p className="mt-2 text-xs text-slate-500">
            Ngăn sắp hết: {overview.lowStockSlotsCount ?? 0} · Hết hạn hôm nay: {overview.expiringTodayBowlsCount ?? 0}
          </p>
        </Card>
      </div>

      {/* Row 2: Operational Grid */}
      <div className="grid grid-cols-1 lg:grid-cols-12 gap-4">
        <Card className="lg:col-span-5">
          <CardHeader
            title="Sức khỏe kết nối đội máy"
            subtitle="Tỷ lệ máy ONLINE trên tổng số máy đang quản lý"
            action={<Cpu className="h-5 w-5 text-[#14532D]" />}
          />
          <div className="space-y-4">
            <div className="flex items-end justify-between">
              <span className="text-4xl font-extrabold text-[#14532D]">{onlinePct}%</span>
              <Badge tone={onlinePct >= 80 ? 'green' : 'amber'}>
                {onlinePct >= 80 ? 'Ổn định' : 'Cần kiểm tra'}
              </Badge>
            </div>
            <div className="h-4 w-full rounded-full bg-slate-100 overflow-hidden flex">
              <div className="bg-[#14532D] h-full rounded-full transition-all" style={{ width: `${onlinePct}%` }} />
            </div>
            <div className="flex justify-between text-xs text-slate-500">
              <span>Online: {overview.machinesOnline ?? 0}</span>
              <span>Bảo trì: {overview.machinesMaintenance ?? 0}</span>
              <span>Offline: {overview.machinesOffline ?? 0}</span>
            </div>
          </div>
        </Card>

        <Card className="lg:col-span-4">
          <CardHeader
            title="Việc cần ưu tiên"
            subtitle="Truy cập nhanh các tác vụ khẩn cấp"
            action={<AlertTriangle className="h-5 w-5 text-amber-500" />}
          />
          <div className="space-y-3">
            <Link
              to="/admin/alerts"
              className="flex items-center justify-between rounded-xl border border-slate-200/80 p-3 hover:bg-slate-50"
            >
              <span className="text-sm font-medium text-slate-800">Cảnh báo CRITICAL</span>
              <Badge tone="rose">{overview.criticalAlertsCount ?? 0}</Badge>
            </Link>
            <Link
              to="/admin/work-orders"
              className="flex items-center justify-between rounded-xl border border-slate-200/80 p-3 hover:bg-slate-50"
            >
              <span className="text-sm font-medium text-slate-800">Phiếu quá hạn</span>
              <Badge tone="amber">{overview.overdueWorkOrdersCount ?? 0}</Badge>
            </Link>
            {isAdmin && (
              <Link
                to="/admin/refunds"
                className="flex items-center justify-between rounded-xl border border-slate-200/80 p-3 hover:bg-slate-50"
              >
                <span className="text-sm font-medium text-slate-800">Đơn chờ hoàn tiền</span>
                <Badge tone="blue">{overview.pendingRefundsCount ?? 0}</Badge>
              </Link>
            )}
          </div>
        </Card>

        <Card variant="dark" className="lg:col-span-3 flex flex-col justify-between">
          <div>
            <p className="text-xs uppercase tracking-wider text-emerald-200/80">Lối tắt vận hành</p>
            <h3 className="mt-1 text-lg font-bold">
              {isAdmin ? 'Điều phối & Duyệt' : 'Thực thi tại máy'}
            </h3>
            <p className="mt-1 text-xs text-emerald-100/80">
              {isAdmin
                ? 'Kiểm tra phiếu chờ duyệt hoặc theo dõi các máy đang bảo trì.'
                : 'Mở phiếu đang thực hiện để chụp ảnh minh chứng, thao tác ngăn và nạp hàng.'}
            </p>
          </div>

          <div className="mt-6 space-y-2">
            <Link to="/admin/work-orders" className="block">
              <Button variant="secondary" className="w-full justify-between">
                <span className="flex items-center gap-2">
                  <ClipboardList className="h-4 w-4" />
                  {isAdmin ? 'Danh sách phiếu' : 'Việc của tôi'}
                </span>
                <ArrowUpRight className="h-4 w-4" />
              </Button>
            </Link>
            {isAdmin ? (
              <Link to="/admin/refunds" className="block">
                <Button variant="outline" className="w-full justify-between bg-white/10 text-white border-white/20 hover:bg-white/20">
                  <span className="flex items-center gap-2">
                    <RotateCcw className="h-4 w-4" />
                    Xử lý hoàn tiền
                  </span>
                  <ArrowUpRight className="h-4 w-4" />
                </Button>
              </Link>
            ) : (
              <Link to="/admin/batches" className="block">
                <Button variant="outline" className="w-full justify-between bg-white/10 text-white border-white/20 hover:bg-white/20">
                  <span className="flex items-center gap-2">
                    <PackageCheck className="h-4 w-4" />
                    Tạo lô sản phẩm
                  </span>
                  <ArrowUpRight className="h-4 w-4" />
                </Button>
              </Link>
            )}
          </div>
        </Card>
      </div>
    </div>
  );
}
