import { useCallback, useEffect, useState } from 'react';
import { Cpu, Eye, Plus, Thermometer } from 'lucide-react';
import { Link } from 'react-router-dom';
import { toast } from 'sonner';
import { apiRequest, type PageResult } from '@/api/client';
import { getUserErrorMessage } from '@/api/errors';
import { useAuth } from '@/features/auth/useAuth';
import { Badge, statusTone } from '@/shared/ui/Badge';
import { Button } from '@/shared/ui/Button';
import { Card } from '@/shared/ui/Card';
import { ModalDialog } from '@/shared/ui/ModalDialog';
import { Pagination } from '@/shared/ui/Pagination';
import { EmptyState, ErrorState, LoadingState } from '@/shared/ui/StateViews';

export interface MachineSummary {
  id: string;
  code: string;
  name: string;
  location?: string | null;
  status: string;
  connectivityStatus?: string;
  latestTemperature?: number | null;
  temperatureMin?: number | null;
  temperatureMax?: number | null;
}

export function MachinesPage() {
  const { isAdmin } = useAuth();
  const [page, setPage] = useState(0);
  const [items, setItems] = useState<MachineSummary[]>([]);
  const [totalPages, setTotalPages] = useState(0);
  const [totalElements, setTotalElements] = useState(0);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);

  const [createOpen, setCreateOpen] = useState(false);
  const [code, setCode] = useState('');
  const [name, setName] = useState('');
  const [location, setLocation] = useState('');
  const [minTemperature, setMinTemperature] = useState(2);
  const [maxTemperature, setMaxTemperature] = useState(8);
  const [creating, setCreating] = useState(false);

  const load = useCallback(async () => {
    setLoading(true);
    setError(null);
    try {
      const res = await apiRequest<PageResult<MachineSummary>>('/machines', { query: { page, size: 20 } });
      setItems(res.data.content ?? []);
      setTotalPages(res.data.totalPages ?? 0);
      setTotalElements(res.data.totalElements ?? 0);
    } catch (err) {
      setError(getUserErrorMessage(err));
    } finally {
      setLoading(false);
    }
  }, [page]);

  useEffect(() => {
    void load();
  }, [load]);

  const handleCreate = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!code.trim() || !name.trim() || !location.trim()) {
      toast.error('Vui lòng nhập mã máy, tên máy và vị trí đặt máy.');
      return;
    }
    setCreating(true);
    try {
      await apiRequest('/machines', {
        method: 'POST',
        body: {
          code: code.trim().toUpperCase(),
          name: name.trim(),
          location: location.trim(),
          minTemperature,
          maxTemperature,
        },
      });
      toast.success('Đã đăng ký máy mới');
      setCreateOpen(false);
      setCode('');
      setName('');
      setLocation('');
      await load();
    } catch (err) {
      toast.error(getUserErrorMessage(err));
    } finally {
      setCreating(false);
    }
  };

  return (
    <div className="space-y-5">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div>
          <h1 className="text-2xl font-bold text-slate-900">Quản lý máy bán hàng</h1>
          <p className="text-sm text-slate-500">
            {isAdmin ? 'Theo dõi trạng thái, nhiệt độ, ngăn và cấu hình kết nối Kiosk' : 'Xem thông tin và trạng thái các máy (Chỉ đọc)'}
          </p>
        </div>
        {isAdmin && (
          <Button onClick={() => setCreateOpen(true)}>
            <Plus className="h-4 w-4" />
            Thêm máy
          </Button>
        )}
      </div>

      {loading ? (
        <LoadingState />
      ) : error ? (
        <ErrorState message={error} onRetry={() => void load()} />
      ) : items.length === 0 ? (
        <EmptyState title="Chưa có máy nào" />
      ) : (
        <div className="grid grid-cols-1 md:grid-cols-2 xl:grid-cols-3 gap-4">
          {items.map((m) => (
            <Card key={m.id} className="flex flex-col justify-between gap-4">
              <div>
                <div className="flex items-center justify-between gap-2">
                  <span className="font-mono text-xs font-bold text-slate-500 flex items-center gap-1.5">
                    <Cpu className="h-4 w-4 text-[#14532D]" />
                    {m.code}
                  </span>
                  <div className="flex gap-1.5">
                    <Badge tone={statusTone(m.status)}>{m.status}</Badge>
                    {m.connectivityStatus && <Badge tone={statusTone(m.connectivityStatus)}>{m.connectivityStatus}</Badge>}
                  </div>
                </div>
                <h3 className="mt-2 text-base font-bold text-slate-900">{m.name}</h3>
                <p className="text-xs text-slate-500">{m.location || 'Chưa cập nhật vị trí'}</p>
              </div>

              <div className="flex items-center justify-between pt-3 border-t border-slate-100">
                <span className="inline-flex items-center gap-1 text-xs font-medium text-slate-700">
                  <Thermometer className="h-4 w-4 text-[#14532D]" />
                  {typeof m.latestTemperature === 'number' ? `${m.latestTemperature} °C` : 'Chưa có dữ liệu'}
                </span>
                <Link to={`/admin/machines/${m.id}`}>
                  <Button size="sm" variant="outline">
                    <Eye className="h-3.5 w-3.5" />
                    Chi tiết
                  </Button>
                </Link>
              </div>
            </Card>
          ))}
        </div>
      )}

      <Pagination page={page} totalPages={totalPages} totalElements={totalElements} onPageChange={setPage} />

      <ModalDialog open={createOpen} onOpenChange={setCreateOpen} title="Đăng ký máy mới" maxWidthClass="max-w-md">
        <form onSubmit={(e) => void handleCreate(e)} className="space-y-4">
          <div>
            <label className="block text-xs font-medium text-slate-700 mb-1">Mã máy (VD: FV-DEV-001)</label>
            <input
              type="text"
              value={code}
              onChange={(e) => setCode(e.target.value)}
              className="w-full rounded-xl border border-slate-300 px-3 py-2 text-sm uppercase"
            />
          </div>
          <div>
            <label className="block text-xs font-medium text-slate-700 mb-1">Tên máy</label>
            <input
              type="text"
              value={name}
              onChange={(e) => setName(e.target.value)}
              className="w-full rounded-xl border border-slate-300 px-3 py-2 text-sm"
            />
          </div>
          <div>
            <label className="block text-xs font-medium text-slate-700 mb-1">Vị trí đặt máy</label>
            <input
              type="text"
              value={location}
              onChange={(e) => setLocation(e.target.value)}
              className="w-full rounded-xl border border-slate-300 px-3 py-2 text-sm"
            />
          </div>
          <div className="grid grid-cols-2 gap-3">
            <div>
              <label className="block text-xs font-medium text-slate-700 mb-1">Nhiệt độ min (°C)</label>
              <input
                type="number"
                step="0.5"
                value={minTemperature}
                onChange={(e) => setMinTemperature(Number(e.target.value))}
                className="w-full rounded-xl border border-slate-300 px-3 py-2 text-sm"
              />
            </div>
            <div>
              <label className="block text-xs font-medium text-slate-700 mb-1">Nhiệt độ max (°C)</label>
              <input
                type="number"
                step="0.5"
                value={maxTemperature}
                onChange={(e) => setMaxTemperature(Number(e.target.value))}
                className="w-full rounded-xl border border-slate-300 px-3 py-2 text-sm"
              />
            </div>
          </div>
          <div className="flex justify-end gap-2">
            <Button variant="outline" onClick={() => setCreateOpen(false)}>
              Hủy
            </Button>
            <Button type="submit" loading={creating}>
              Đăng ký
            </Button>
          </div>
        </form>
      </ModalDialog>
    </div>
  );
}
