import { useCallback, useEffect, useState } from 'react';
import { AlertTriangle, CheckCircle2, ClipboardPlus, Eye } from 'lucide-react';
import { Link, useNavigate } from 'react-router-dom';
import { toast } from 'sonner';
import { getUserErrorMessage } from '@/api/errors';
import { useAuth } from '@/features/auth/useAuth';
import { formatVnDateTime } from '@/shared/lib/format';
import { Badge, statusTone } from '@/shared/ui/Badge';
import { Button } from '@/shared/ui/Button';
import { Card } from '@/shared/ui/Card';
import { ModalDialog } from '@/shared/ui/ModalDialog';
import { Pagination } from '@/shared/ui/Pagination';
import { EmptyState, ErrorState, LoadingState } from '@/shared/ui/StateViews';
import { alertsApi, type AlertItem } from './api';

export function AlertsPage() {
  const { isAdmin } = useAuth();
  const navigate = useNavigate();
  const [statusFilter, setStatusFilter] = useState<string>('');
  const [severityFilter, setSeverityFilter] = useState<string>('');
  const [page, setPage] = useState(0);
  const [items, setItems] = useState<AlertItem[]>([]);
  const [totalPages, setTotalPages] = useState(0);
  const [totalElements, setTotalElements] = useState(0);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);

  const [resolveTarget, setResolveTarget] = useState<AlertItem | null>(null);
  const [resolveNote, setResolveNote] = useState('');
  const [busyId, setBusyId] = useState<string | null>(null);

  const load = useCallback(async () => {
    setLoading(true);
    setError(null);
    try {
      const res = await alertsApi.list({
        status: statusFilter || undefined,
        severity: severityFilter || undefined,
        page,
        size: 20,
      });
      setItems(res.data.content ?? []);
      setTotalPages(res.data.totalPages ?? 0);
      setTotalElements(res.data.totalElements ?? 0);
    } catch (err) {
      setError(getUserErrorMessage(err));
    } finally {
      setLoading(false);
    }
  }, [statusFilter, severityFilter, page]);

  useEffect(() => {
    void load();
  }, [load]);

  const handleAcknowledge = async (alert: AlertItem) => {
    setBusyId(alert.id);
    try {
      await alertsApi.acknowledge(alert.id);
      toast.success('Đã xác nhận tiếp nhận cảnh báo');
      await load();
    } catch (err) {
      toast.error(getUserErrorMessage(err));
    } finally {
      setBusyId(null);
    }
  };

  const handleResolveSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!resolveTarget) return;
    setBusyId(resolveTarget.id);
    try {
      await alertsApi.resolve(resolveTarget.id, resolveNote.trim() || 'Đã xử lý');
      toast.success('Đã đóng cảnh báo');
      setResolveTarget(null);
      setResolveNote('');
      await load();
    } catch (err) {
      toast.error(getUserErrorMessage(err));
    } finally {
      setBusyId(null);
    }
  };

  const handleCreateWorkOrder = async (alert: AlertItem) => {
    setBusyId(alert.id);
    try {
      const res = await alertsApi.createWorkOrder(alert.id);
      toast.success(`Đã tạo phiếu ${res.data.code || ''}`);
      navigate(`/admin/work-orders/${res.data.id}`);
    } catch (err) {
      toast.error(getUserErrorMessage(err));
    } finally {
      setBusyId(null);
    }
  };

  return (
    <div className="space-y-5">
      <div>
        <h1 className="text-2xl font-bold text-slate-900">Cảnh báo hệ thống</h1>
        <p className="text-sm text-slate-500">Ưu tiên cảnh báo CRITICAL; hệ thống tự đóng khi lỗi phần cứng/nhiệt độ hết</p>
      </div>

      <Card className="p-4 flex flex-wrap gap-3 items-center">
        <select
          value={statusFilter}
          onChange={(e) => {
            setStatusFilter(e.target.value);
            setPage(0);
          }}
          className="rounded-xl border border-slate-200 px-3 py-2 text-sm bg-white"
        >
          <option value="">Mặc định (OPEN & ACKNOWLEDGED)</option>
          <option value="OPEN">Chỉ OPEN</option>
          <option value="ACKNOWLEDGED">Chỉ ACKNOWLEDGED</option>
          <option value="RESOLVED">Đã xử lý (RESOLVED)</option>
        </select>

        <select
          value={severityFilter}
          onChange={(e) => {
            setSeverityFilter(e.target.value);
            setPage(0);
          }}
          className="rounded-xl border border-slate-200 px-3 py-2 text-sm bg-white"
        >
          <option value="">Mọi mức độ</option>
          <option value="CRITICAL">CRITICAL</option>
          <option value="WARNING">WARNING</option>
          <option value="INFO">INFO</option>
        </select>
      </Card>

      {loading ? (
        <LoadingState />
      ) : error ? (
        <ErrorState message={error} onRetry={() => void load()} />
      ) : items.length === 0 ? (
        <EmptyState title="Không có cảnh báo phù hợp" />
      ) : (
        <div className="space-y-3">
          {items.map((alert) => (
            <Card key={alert.id} className="p-4 flex flex-col lg:flex-row lg:items-center justify-between gap-4">
              <div className="space-y-1.5">
                <div className="flex flex-wrap items-center gap-2">
                  <Badge tone={statusTone(alert.severity)}>{alert.severity}</Badge>
                  <Badge tone={statusTone(alert.status)}>{alert.status}</Badge>
                  <span className="text-xs font-semibold text-slate-700">{alert.type}</span>
                  {alert.errorCode && <Badge tone="rose">Mã lỗi: {alert.errorCode}</Badge>}
                </div>
                <p className="text-sm font-medium text-slate-900 flex items-center gap-1.5">
                  <AlertTriangle className="h-4 w-4 text-amber-500 shrink-0" />
                  {alert.message}
                </p>
                <p className="text-xs text-slate-500">
                  Máy: <strong>{alert.machineCode || alert.machineName || '—'}</strong>
                  {alert.slotCode ? ` · Ngăn ${alert.slotCode}` : ''} · {formatVnDateTime(alert.createdAt)}
                </p>
              </div>

              <div className="flex flex-wrap items-center gap-2 shrink-0">
                {alert.status === 'OPEN' && (
                  <Button
                    size="sm"
                    variant="outline"
                    loading={busyId === alert.id}
                    onClick={() => void handleAcknowledge(alert)}
                  >
                    <Eye className="h-3.5 w-3.5" />
                    Tiếp nhận
                  </Button>
                )}
                {alert.status !== 'RESOLVED' && (
                  <Button
                    size="sm"
                    variant="secondary"
                    loading={busyId === alert.id}
                    onClick={() => setResolveTarget(alert)}
                  >
                    <CheckCircle2 className="h-3.5 w-3.5" />
                    Đóng cảnh báo
                  </Button>
                )}
                {alert.workOrderId ? (
                  <Link to={`/admin/work-orders/${alert.workOrderId}`}>
                    <Button size="sm" variant="outline">
                      Phiếu {alert.workOrderCode || 'chi tiết'}
                    </Button>
                  </Link>
                ) : (
                  isAdmin && (
                    <Button
                      size="sm"
                      loading={busyId === alert.id}
                      onClick={() => void handleCreateWorkOrder(alert)}
                    >
                      <ClipboardPlus className="h-3.5 w-3.5" />
                      Tạo phiếu
                    </Button>
                  )
                )}
              </div>
            </Card>
          ))}
        </div>
      )}

      <Pagination page={page} totalPages={totalPages} totalElements={totalElements} onPageChange={setPage} />

      <ModalDialog
        open={Boolean(resolveTarget)}
        onOpenChange={(open) => {
          if (!open) setResolveTarget(null);
        }}
        title="Đóng cảnh báo"
        description={resolveTarget?.message}
        maxWidthClass="max-w-md"
      >
        <form onSubmit={(e) => void handleResolveSubmit(e)} className="space-y-4">
          <div>
            <label className="block text-sm font-medium text-slate-700 mb-1">Ghi chú xử lý</label>
            <textarea
              rows={3}
              value={resolveNote}
              onChange={(e) => setResolveNote(e.target.value)}
              placeholder="Mô tả nguyên nhân và cách đã xử lý..."
              className="w-full rounded-xl border border-slate-300 p-3 text-sm focus:border-[#14532D] focus:outline-none"
            />
          </div>
          <div className="flex justify-end gap-2">
            <Button variant="outline" onClick={() => setResolveTarget(null)}>
              Hủy
            </Button>
            <Button type="submit" loading={busyId === resolveTarget?.id}>
              Xác nhận đóng
            </Button>
          </div>
        </form>
      </ModalDialog>
    </div>
  );
}
