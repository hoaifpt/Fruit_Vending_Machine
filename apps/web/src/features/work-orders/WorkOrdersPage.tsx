import { useCallback, useEffect, useState } from 'react';
import { ClipboardPlus, Eye } from 'lucide-react';
import { Link } from 'react-router-dom';
import { toast } from 'sonner';
import { apiRequest, type PageResult } from '@/api/client';
import { getUserErrorMessage } from '@/api/errors';
import { useAuth } from '@/features/auth/useAuth';
import { formatVnDateTime } from '@/shared/lib/format';
import { Badge, statusTone } from '@/shared/ui/Badge';
import { Button } from '@/shared/ui/Button';
import { Card } from '@/shared/ui/Card';
import { ModalDialog } from '@/shared/ui/ModalDialog';
import { Pagination } from '@/shared/ui/Pagination';
import { EmptyState, ErrorState, LoadingState } from '@/shared/ui/StateViews';
import { workOrdersApi, type WorkOrder, type WorkOrderType } from './api';

interface SimpleMachine {
  id: string;
  code: string;
  name: string;
}

export function WorkOrdersPage() {
  const { isAdmin } = useAuth();
  const [statusFilter, setStatusFilter] = useState('');
  const [page, setPage] = useState(0);
  const [items, setItems] = useState<WorkOrder[]>([]);
  const [totalPages, setTotalPages] = useState(0);
  const [totalElements, setTotalElements] = useState(0);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);

  // Admin Create Modal
  const [createOpen, setCreateOpen] = useState(false);
  const [machines, setMachines] = useState<SimpleMachine[]>([]);
  const [newType, setNewType] = useState<WorkOrderType>('RESTOCK');
  const [newMachineId, setNewMachineId] = useState('');
  const [newTitle, setNewTitle] = useState('');
  const [newDescription, setNewDescription] = useState('');
  const [newPriority, setNewPriority] = useState('NORMAL');
  const [creating, setCreating] = useState(false);

  const load = useCallback(async () => {
    setLoading(true);
    setError(null);
    try {
      const res = isAdmin
        ? await workOrdersApi.listAll({ status: statusFilter || undefined, page, size: 20 })
        : await workOrdersApi.listMine({ status: statusFilter || undefined, page, size: 20 });
      setItems(res.data.content ?? []);
      setTotalPages(res.data.totalPages ?? 0);
      setTotalElements(res.data.totalElements ?? 0);
    } catch (err) {
      setError(getUserErrorMessage(err));
    } finally {
      setLoading(false);
    }
  }, [isAdmin, statusFilter, page]);

  useEffect(() => {
    void load();
  }, [load]);

  const openCreateModal = async () => {
    setCreateOpen(true);
    try {
      const res = await apiRequest<PageResult<SimpleMachine>>('/machines', { query: { page: 0, size: 100 } });
      const list = res.data.content ?? [];
      setMachines(list);
      if (list.length > 0 && !newMachineId) {
        setNewMachineId(list[0].id);
      }
    } catch {
      // ignore
    }
  };

  const handleCreateSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!newMachineId || !newTitle.trim()) {
      toast.error('Vui lòng chọn máy và nhập tiêu đề phiếu.');
      return;
    }
    setCreating(true);
    try {
      await workOrdersApi.create({
        type: newType,
        machineId: newMachineId,
        title: newTitle.trim(),
        description: newDescription.trim() || undefined,
        priority: newPriority,
      });
      toast.success('Đã tạo phiếu công việc');
      setCreateOpen(false);
      setNewTitle('');
      setNewDescription('');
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
          <h1 className="text-2xl font-bold text-slate-900">
            {isAdmin ? 'Quản lý phiếu công việc' : 'Việc của tôi'}
          </h1>
          <p className="text-sm text-slate-500">
            {isAdmin
              ? 'Điều phối nạp hàng, bảo trì, sự cố và duyệt hoàn thành'
              : 'Danh sách phiếu được giao; mở phiếu và bấm Bắt đầu khi đến máy'}
          </p>
        </div>

        {isAdmin && (
          <Button onClick={() => void openCreateModal()}>
            <ClipboardPlus className="h-4 w-4" />
            Tạo phiếu mới
          </Button>
        )}
      </div>

      <Card className="p-4 flex flex-wrap gap-3">
        <select
          value={statusFilter}
          onChange={(e) => {
            setStatusFilter(e.target.value);
            setPage(0);
          }}
          className="rounded-xl border border-slate-200 px-3 py-2 text-sm bg-white"
        >
          <option value="">Tất cả trạng thái</option>
          <option value="OPEN">OPEN</option>
          <option value="ASSIGNED">ASSIGNED</option>
          <option value="IN_PROGRESS">IN_PROGRESS</option>
          <option value="PENDING_REVIEW">PENDING_REVIEW</option>
          <option value="REJECTED">REJECTED (Làm lại)</option>
          <option value="DONE">DONE</option>
          <option value="CANCELLED">CANCELLED</option>
        </select>
      </Card>

      {loading ? (
        <LoadingState />
      ) : error ? (
        <ErrorState message={error} onRetry={() => void load()} />
      ) : items.length === 0 ? (
        <EmptyState title="Chưa có phiếu công việc" />
      ) : (
        <div className="space-y-3">
          {items.map((wo) => (
            <Card key={wo.id} className="p-4 flex flex-col sm:flex-row sm:items-center justify-between gap-4">
              <div className="space-y-1.5">
                <div className="flex flex-wrap items-center gap-2">
                  <span className="font-mono text-xs font-bold text-slate-600">{wo.code}</span>
                  <Badge tone="slate">{wo.type}</Badge>
                  <Badge tone={statusTone(wo.status)}>{wo.status}</Badge>
                  <Badge tone={wo.priority === 'URGENT' || wo.priority === 'HIGH' ? 'rose' : 'slate'}>
                    {wo.priority}
                  </Badge>
                </div>
                <p className="text-base font-semibold text-slate-900">{wo.title}</p>
                <p className="text-xs text-slate-500">
                  Máy: <strong>{wo.machineCode || wo.machineName || '—'}</strong> · Người làm:{' '}
                  {wo.assigneeName || wo.assigneeEmail || 'Chưa giao'} · Hạn: {formatVnDateTime(wo.dueAt)}
                </p>
              </div>

              <div className="flex flex-wrap gap-2 shrink-0">
                <Link to={`/admin/work-orders/${wo.id}`}>
                  <Button size="sm" variant={isAdmin ? 'outline' : 'primary'}>
                    <Eye className="h-3.5 w-3.5" />
                    {isAdmin ? 'Chi tiết' : 'Mở thực thi'}
                  </Button>
                </Link>
                {isAdmin && wo.status === 'PENDING_REVIEW' && (
                  <Link to={`/admin/work-orders/${wo.id}/review`}>
                    <Button size="sm">Duyệt phiếu</Button>
                  </Link>
                )}
              </div>
            </Card>
          ))}
        </div>
      )}

      <Pagination page={page} totalPages={totalPages} totalElements={totalElements} onPageChange={setPage} />

      <ModalDialog open={createOpen} onOpenChange={setCreateOpen} title="Tạo phiếu công việc" maxWidthClass="max-w-md">
        <form onSubmit={(e) => void handleCreateSubmit(e)} className="space-y-4">
          <div className="grid grid-cols-2 gap-3">
            <div>
              <label className="block text-xs font-medium text-slate-700 mb-1">Loại phiếu</label>
              <select
                value={newType}
                onChange={(e) => setNewType(e.target.value as WorkOrderType)}
                className="w-full rounded-xl border border-slate-300 px-3 py-2 text-sm bg-white"
              >
                <option value="RESTOCK">RESTOCK</option>
                <option value="MAINTENANCE">MAINTENANCE</option>
                <option value="INCIDENT">INCIDENT</option>
              </select>
            </div>
            <div>
              <label className="block text-xs font-medium text-slate-700 mb-1">Ưu tiên</label>
              <select
                value={newPriority}
                onChange={(e) => setNewPriority(e.target.value)}
                className="w-full rounded-xl border border-slate-300 px-3 py-2 text-sm bg-white"
              >
                <option value="LOW">LOW</option>
                <option value="NORMAL">NORMAL</option>
                <option value="HIGH">HIGH</option>
                <option value="URGENT">URGENT</option>
              </select>
            </div>
          </div>

          <div>
            <label className="block text-xs font-medium text-slate-700 mb-1">Máy</label>
            <select
              value={newMachineId}
              onChange={(e) => setNewMachineId(e.target.value)}
              className="w-full rounded-xl border border-slate-300 px-3 py-2 text-sm bg-white"
            >
              {machines.map((m) => (
                <option key={m.id} value={m.id}>
                  {m.code} — {m.name}
                </option>
              ))}
            </select>
          </div>

          <div>
            <label className="block text-xs font-medium text-slate-700 mb-1">Tiêu đề</label>
            <input
              type="text"
              value={newTitle}
              onChange={(e) => setNewTitle(e.target.value)}
              placeholder="Ví dụ: Nạp hàng ca sáng máy FV-001"
              className="w-full rounded-xl border border-slate-300 px-3 py-2 text-sm"
            />
          </div>

          <div>
            <label className="block text-xs font-medium text-slate-700 mb-1">Mô tả</label>
            <textarea
              rows={3}
              value={newDescription}
              onChange={(e) => setNewDescription(e.target.value)}
              className="w-full rounded-xl border border-slate-300 px-3 py-2 text-sm"
            />
          </div>

          <div className="flex justify-end gap-2">
            <Button variant="outline" onClick={() => setCreateOpen(false)}>
              Hủy
            </Button>
            <Button type="submit" loading={creating}>
              Tạo phiếu
            </Button>
          </div>
        </form>
      </ModalDialog>
    </div>
  );
}
