import { useCallback, useEffect, useState } from 'react';
import { CalendarClock, Play } from 'lucide-react';
import { toast } from 'sonner';
import { apiRequest, type PageResult } from '@/api/client';
import { getUserErrorMessage } from '@/api/errors';
import { useAuth } from '@/features/auth/useAuth';
import { formatVnDateTime } from '@/shared/lib/format';
import { Badge } from '@/shared/ui/Badge';
import { Button } from '@/shared/ui/Button';
import { Card, CardHeader } from '@/shared/ui/Card';
import { Pagination } from '@/shared/ui/Pagination';
import { EmptyState, ErrorState, LoadingState } from '@/shared/ui/StateViews';

interface MaintenancePlan {
  id: string;
  title: string;
  machineCode?: string;
  intervalDays: number;
  leadDays: number;
  dueTime: string;
  active: boolean;
  nextDueAt?: string | null;
}

export function MaintenancePlansPage() {
  const { isAdmin } = useAuth();
  const [plans, setPlans] = useState<MaintenancePlan[]>([]);
  const [upcoming, setUpcoming] = useState<MaintenancePlan[]>([]);
  const [page, setPage] = useState(0);
  const [totalPages, setTotalPages] = useState(0);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [busyId, setBusyId] = useState<string | null>(null);

  const load = useCallback(async () => {
    setLoading(true);
    setError(null);
    try {
      const [listRes, upRes] = await Promise.all([
        apiRequest<PageResult<MaintenancePlan>>('/maintenance-plans', { query: { page, size: 20 } }),
        apiRequest<MaintenancePlan[]>('/maintenance-plans/upcoming', { query: { days: 30 } }).catch(() => null),
      ]);
      setPlans(listRes.data.content ?? []);
      setTotalPages(listRes.data.totalPages ?? 0);
      setUpcoming(upRes?.data ?? []);
    } catch (err) {
      setError(getUserErrorMessage(err));
    } finally {
      setLoading(false);
    }
  }, [page]);

  useEffect(() => {
    void load();
  }, [load]);

  const handleGenerateNow = async (planId: string) => {
    setBusyId(planId);
    try {
      await apiRequest(`/maintenance-plans/${planId}/generate-now`, { method: 'POST' });
      toast.success('Đã tạo phiếu bảo trì ngay');
      await load();
    } catch (err) {
      toast.error(getUserErrorMessage(err));
    } finally {
      setBusyId(null);
    }
  };

  const handleToggleActive = async (plan: MaintenancePlan) => {
    setBusyId(plan.id);
    try {
      await apiRequest(`/maintenance-plans/${plan.id}/${plan.active ? 'deactivate' : 'activate'}`, { method: 'POST' });
      toast.success(plan.active ? 'Đã tạm tắt lịch bảo trì' : 'Đã kích hoạt lịch bảo trì');
      await load();
    } catch (err) {
      toast.error(getUserErrorMessage(err));
    } finally {
      setBusyId(null);
    }
  };

  return (
    <div className="space-y-6">
      <div>
        <h1 className="text-2xl font-bold text-slate-900">Lịch bảo trì định kỳ</h1>
        <p className="text-sm text-slate-500">Hệ thống tự động tạo phiếu MAINTENANCE khi tới hạn</p>
      </div>

      {upcoming.length > 0 && (
        <Card>
          <CardHeader title="Sắp tới hạn (30 ngày tới)" action={<CalendarClock className="h-5 w-5 text-[#14532D]" />} />
          <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-3 gap-3">
            {upcoming.map((u) => (
              <div key={u.id} className="rounded-xl border border-slate-200 p-3 text-xs">
                <p className="font-semibold text-slate-900">{u.title}</p>
                <p className="text-slate-500 mt-1">
                  Máy: {u.machineCode || '—'} · Hạn: {formatVnDateTime(u.nextDueAt)}
                </p>
              </div>
            ))}
          </div>
        </Card>
      )}

      {loading ? (
        <LoadingState />
      ) : error ? (
        <ErrorState message={error} onRetry={() => void load()} />
      ) : plans.length === 0 ? (
        <EmptyState title="Chưa có lịch bảo trì" />
      ) : (
        <Card className="p-0 overflow-x-auto">
          <table className="w-full text-sm">
            <thead className="bg-slate-50 text-left text-xs text-slate-500">
              <tr>
                <th className="px-4 py-3">Tiêu đề</th>
                <th className="px-4 py-3">Máy</th>
                <th className="px-4 py-3">Chu kỳ</th>
                <th className="px-4 py-3">Trạng thái</th>
                {isAdmin && <th className="px-4 py-3 text-right">Thao tác</th>}
              </tr>
            </thead>
            <tbody className="divide-y divide-slate-100">
              {plans.map((p) => (
                <tr key={p.id}>
                  <td className="px-4 py-3 font-medium text-slate-900">{p.title}</td>
                  <td className="px-4 py-3">{p.machineCode || '—'}</td>
                  <td className="px-4 py-3 text-slate-600">Mỗi {p.intervalDays} ngày</td>
                  <td className="px-4 py-3">
                    <Badge tone={p.active ? 'green' : 'slate'}>{p.active ? 'Đang bật' : 'Đã tắt'}</Badge>
                  </td>
                  {isAdmin && (
                    <td className="px-4 py-3 text-right space-x-2">
                      <Button size="sm" variant="outline" loading={busyId === p.id} onClick={() => void handleToggleActive(p)}>
                        {p.active ? 'Tắt' : 'Bật'}
                      </Button>
                      <Button size="sm" loading={busyId === p.id} onClick={() => void handleGenerateNow(p.id)}>
                        <Play className="h-3.5 w-3.5" />
                        Tạo phiếu ngay
                      </Button>
                    </td>
                  )}
                </tr>
              ))}
            </tbody>
          </table>
        </Card>
      )}

      <Pagination page={page} totalPages={totalPages} onPageChange={setPage} />
    </div>
  );
}
