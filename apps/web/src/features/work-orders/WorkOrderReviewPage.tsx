import { useCallback, useEffect, useState } from 'react';
import { CheckCircle2, RotateCcw } from 'lucide-react';
import { useNavigate, useParams } from 'react-router-dom';
import { toast } from 'sonner';
import { getUserErrorMessage } from '@/api/errors';
import { Badge, statusTone } from '@/shared/ui/Badge';
import { Button } from '@/shared/ui/Button';
import { Card, CardHeader } from '@/shared/ui/Card';
import { ConfirmDialog } from '@/shared/ui/ConfirmDialog';
import { ErrorState, LoadingState } from '@/shared/ui/StateViews';
import { workOrdersApi, type RestockLine, type WorkOrder, type WorkOrderAttachment } from './api';

export function WorkOrderReviewPage() {
  const { id = '' } = useParams();
  const navigate = useNavigate();

  const [workOrder, setWorkOrder] = useState<WorkOrder | null>(null);
  const [attachments, setAttachments] = useState<WorkOrderAttachment[]>([]);
  const [restockLines, setRestockLines] = useState<RestockLine[]>([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [note, setNote] = useState('');
  const [rejectReason, setRejectReason] = useState('');
  const [rejectOpen, setRejectOpen] = useState(false);
  const [busy, setBusy] = useState(false);

  const load = useCallback(async () => {
    setLoading(true);
    setError(null);
    try {
      const res = await workOrdersApi.getReview(id);
      setWorkOrder(res.data.workOrder);
      setAttachments(res.data.attachments ?? []);
      setRestockLines(res.data.restockLines ?? []);
    } catch (err) {
      setError(getUserErrorMessage(err));
    } finally {
      setLoading(false);
    }
  }, [id]);

  useEffect(() => {
    void load();
  }, [load]);

  const handleApprove = async () => {
    if (!workOrder) return;
    setBusy(true);
    try {
      await workOrdersApi.approve(workOrder.id, workOrder.version, note.trim() || undefined);
      toast.success('Đã duyệt hoàn thành phiếu công việc');
      navigate(`/admin/work-orders/${workOrder.id}`);
    } catch (err) {
      toast.error(getUserErrorMessage(err));
      void load();
    } finally {
      setBusy(false);
    }
  };

  const handleReject = async () => {
    if (!workOrder || !rejectReason.trim()) {
      toast.error('Vui lòng nhập lý do trả lại.');
      return;
    }
    setBusy(true);
    try {
      await workOrdersApi.reject(workOrder.id, workOrder.version, rejectReason.trim());
      toast.success('Đã trả phiếu lại cho nhân viên');
      setRejectOpen(false);
      navigate(`/admin/work-orders/${workOrder.id}`);
    } catch (err) {
      toast.error(getUserErrorMessage(err));
      void load();
    } finally {
      setBusy(false);
    }
  };

  if (loading) return <LoadingState />;
  if (error || !workOrder) return <ErrorState message={error || 'Không tải được dữ liệu duyệt.'} onRetry={() => void load()} />;

  return (
    <div className="space-y-6">
      <div>
        <div className="flex items-center gap-2">
          <span className="font-mono text-sm font-bold text-slate-600">{workOrder.code}</span>
          <Badge tone={statusTone(workOrder.status)}>{workOrder.status}</Badge>
        </div>
        <h1 className="mt-1 text-2xl font-bold text-slate-900">Duyệt phiếu: {workOrder.title}</h1>
        <p className="text-sm text-slate-500">Ghi chú kết quả từ Staff: {workOrder.resultNote || '—'}</p>
      </div>

      <Card>
        <CardHeader title={`Ảnh minh chứng (${attachments.length})`} />
        <div className="grid grid-cols-2 sm:grid-cols-4 gap-3">
          {attachments.map((att) => (
            <a key={att.id} href={att.url} target="_blank" rel="noreferrer" className="block rounded-xl border border-slate-200 overflow-hidden">
              <img src={att.thumbnailUrl || att.url} alt={att.phase} className="h-32 w-full object-cover" />
              <div className="p-2 text-xs font-medium text-slate-700">{att.phase}</div>
            </a>
          ))}
        </div>
      </Card>

      {restockLines.length > 0 && (
        <Card>
          <CardHeader title="Kết quả nạp hàng" />
          <div className="space-y-2 text-sm">
            {restockLines.map((line) => (
              <div key={line.id} className="flex justify-between border-b border-slate-100 py-2">
                <span>
                  Ngăn {line.slotCode} — {line.productName}
                </span>
                <strong>
                  {line.loadedQuantity} / {line.plannedQuantity} hộp
                </strong>
              </div>
            ))}
          </div>
        </Card>
      )}

      <Card>
        <CardHeader title="Quyết định duyệt" />
        <div className="space-y-4">
          <textarea
            rows={2}
            value={note}
            onChange={(e) => setNote(e.target.value)}
            placeholder="Ghi chú duyệt (tùy chọn)..."
            className="w-full rounded-xl border border-slate-300 p-3 text-sm"
          />
          <div className="flex flex-wrap gap-3">
            <Button loading={busy} onClick={() => void handleApprove()}>
              <CheckCircle2 className="h-4 w-4" />
              Duyệt hoàn thành
            </Button>
            <Button variant="danger" loading={busy} onClick={() => setRejectOpen(true)}>
              <RotateCcw className="h-4 w-4" />
              Trả lại làm tiếp
            </Button>
          </div>
        </div>
      </Card>

      <ConfirmDialog
        open={rejectOpen}
        onOpenChange={setRejectOpen}
        title="Trả lại phiếu công việc"
        description="Nhập lý do để nhân viên biết cần bổ sung hoặc sửa lại mục nào."
        confirmLabel="Trả lại phiếu"
        danger
        loading={busy}
        onConfirm={handleReject}
      >
        <input
          type="text"
          value={rejectReason}
          onChange={(e) => setRejectReason(e.target.value)}
          placeholder="Ví dụ: Thiếu ảnh sau khi đóng cổng nạp..."
          className="w-full rounded-xl border border-slate-300 px-3 py-2 text-sm"
        />
      </ConfirmDialog>
    </div>
  );
}
