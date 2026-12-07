import { useCallback, useEffect, useState } from 'react';
import {
  AlertTriangle,
  Camera,
  CheckCircle2,
  Cpu,
  DoorClosed,
  DoorOpen,
  Play,
  Send,
  Trash2,
  UserPlus,
  Wrench,
  XCircle,
} from 'lucide-react';
import { Link, useParams } from 'react-router-dom';
import { toast } from 'sonner';
import { apiRequest, type PageResult } from '@/api/client';
import { ApiError, getUserErrorMessage } from '@/api/errors';
import { useAuth } from '@/features/auth/useAuth';
import { formatVnDateTime } from '@/shared/lib/format';
import { createIdempotencyKey } from '@/shared/lib/idempotency';
import { prepareImageForUpload } from '@/shared/lib/image';
import { Badge, statusTone } from '@/shared/ui/Badge';
import { Button } from '@/shared/ui/Button';
import { Card, CardHeader } from '@/shared/ui/Card';
import { ConfirmDialog } from '@/shared/ui/ConfirmDialog';
import { ModalDialog } from '@/shared/ui/ModalDialog';
import { ErrorState, LoadingState } from '@/shared/ui/StateViews';
import {
  workOrdersApi,
  type MaintenanceCommand,
  type RestockLine,
  type WorkOrder,
  type WorkOrderAttachment,
} from './api';

interface MachineSlotInfo {
  id: string;
  slotCode: string;
  status: string;
  refillGateOpen?: boolean;
  columnOpen?: boolean;
}

interface StaffUserOption {
  id: string;
  email: string;
  fullName?: string;
}

interface BatchOption {
  id: string;
  batchCode: string;
  productId: string;
  expiresAt: string;
}

export function WorkOrderDetailPage() {
  const { id = '' } = useParams();
  const { session, isAdmin, isStaff } = useAuth();

  const [workOrder, setWorkOrder] = useState<WorkOrder | null>(null);
  const [attachments, setAttachments] = useState<WorkOrderAttachment[]>([]);
  const [slots, setSlots] = useState<MachineSlotInfo[]>([]);
  const [restockLines, setRestockLines] = useState<RestockLine[]>([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  // Staff Evidence & Complete
  const [uploadPhase, setUploadPhase] = useState<'AT_MACHINE' | 'BEFORE' | 'AFTER'>('AT_MACHINE');
  const [resultNote, setResultNote] = useState('');
  const [evidenceMissing, setEvidenceMissing] = useState<string[]>([]);

  // Staff Slot Commands
  const [selectedReason, setSelectedReason] = useState('EXPIRED');
  const [commandNote, setCommandNote] = useState('');
  const [activeCommand, setActiveCommand] = useState<MaintenanceCommand | null>(null);
  const [emptyConfirmSlot, setEmptyConfirmSlot] = useState<MachineSlotInfo | null>(null);
  const [reconcileNote, setReconcileNote] = useState('');

  // Staff Restock Load Modal
  const [loadTargetLine, setLoadTargetLine] = useState<RestockLine | null>(null);
  const [batches, setBatches] = useState<BatchOption[]>([]);
  const [loadBatchId, setLoadBatchId] = useState('');
  const [loadQty, setLoadQty] = useState(1);
  const [expiryInversionOpen, setExpiryInversionOpen] = useState(false);

  // Admin Assign / Cancel
  const [assignOpen, setAssignOpen] = useState(false);
  const [staffUsers, setStaffUsers] = useState<StaffUserOption[]>([]);
  const [selectedAssigneeId, setSelectedAssigneeId] = useState('');
  const [cancelOpen, setCancelOpen] = useState(false);
  const [cancelReason, setCancelReason] = useState('');

  const loadAll = useCallback(async () => {
    setLoading(true);
    setError(null);
    try {
      const woRes = await workOrdersApi.getById(id);
      const wo = woRes.data;
      setWorkOrder(wo);

      const [slotRes, attRes, restockRes] = await Promise.all([
        apiRequest<MachineSlotInfo[]>(`/machines/${wo.machineId}/slots`).catch(() => null),
        workOrdersApi.listAttachments(id).catch(() => null),
        wo.type === 'RESTOCK' ? workOrdersApi.getRestockView(id).catch(() => null) : Promise.resolve(null),
      ]);
      setSlots(slotRes?.data ?? []);
      setAttachments(attRes?.data ?? []);
      setRestockLines(restockRes?.data?.lines ?? []);
    } catch (err) {
      setError(getUserErrorMessage(err));
    } finally {
      setLoading(false);
    }
  }, [id]);

  useEffect(() => {
    void loadAll();
  }, [loadAll]);

  // Poll active slot maintenance command every 2.5s
  useEffect(() => {
    if (!activeCommand) return;
    if (['COMPLETED', 'FAILED', 'RECONCILED'].includes(activeCommand.status)) return;
    if (activeCommand.status === 'NEEDS_RECONCILIATION') return;

    const timer = window.setInterval(async () => {
      try {
        const res = await workOrdersApi.getCommand(activeCommand.id);
        setActiveCommand(res.data);
        if (['COMPLETED', 'FAILED', 'NEEDS_RECONCILIATION'].includes(res.data.status)) {
          void loadAll();
        }
      } catch {
        // ignore transient poll error
      }
    }, 2500);
    return () => window.clearInterval(timer);
  }, [activeCommand, loadAll]);

  const isAssignedStaffInProgress =
    isStaff &&
    workOrder?.status === 'IN_PROGRESS' &&
    (!workOrder.assigneeEmail || !session?.email || workOrder.assigneeEmail === session.email);

  const handleStart = async () => {
    if (!workOrder) return;
    setBusy(true);
    try {
      await workOrdersApi.start(workOrder.id);
      toast.success('Đã bắt đầu phiếu; máy đã chuyển sang MAINTENANCE');
      await loadAll();
    } catch (err) {
      if (err instanceof ApiError && err.status === 409) {
        toast.error('Máy đang có giao dịch, thử lại sau ít phút.');
      } else {
        toast.error(getUserErrorMessage(err));
      }
    } finally {
      setBusy(false);
    }
  };

  const handleUploadPhoto = async (e: React.ChangeEvent<HTMLInputElement>) => {
    const file = e.target.files?.[0];
    e.target.value = '';
    if (!file || !workOrder) return;

    setBusy(true);
    try {
      const prepared = await prepareImageForUpload(file);
      await workOrdersApi.uploadAttachment(workOrder.id, prepared, uploadPhase);
      toast.success('Đã tải ảnh minh chứng');
      await loadAll();
    } catch (err) {
      toast.error(getUserErrorMessage(err));
    } finally {
      setBusy(false);
    }
  };

  const handleDeleteAttachment = async (attId: string) => {
    if (!workOrder) return;
    setBusy(true);
    try {
      await workOrdersApi.deleteAttachment(workOrder.id, attId);
      toast.success('Đã xóa ảnh');
      await loadAll();
    } catch (err) {
      toast.error(getUserErrorMessage(err));
    } finally {
      setBusy(false);
    }
  };

  const executeSlotCommand = async (
    slot: MachineSlotInfo,
    operation: 'REMOVE_ITEM' | 'EMPTY_COLUMN' | 'OPEN_REFILL' | 'CLOSE_REFILL' | 'CLOSE_COLUMN',
  ) => {
    if (!workOrder) return;
    if ((operation === 'REMOVE_ITEM' || operation === 'EMPTY_COLUMN') && selectedReason === 'OTHER' && !commandNote.trim()) {
      toast.error('Vui lòng nhập ghi chú khi chọn lý do OTHER.');
      return;
    }
    setBusy(true);
    const key = createIdempotencyKey('mc');
    try {
      const res = await workOrdersApi.sendSlotCommand(workOrder.machineId, slot.id, key, {
        operation,
        reason: operation === 'REMOVE_ITEM' || operation === 'EMPTY_COLUMN' ? selectedReason : null,
        note: commandNote.trim() || null,
        workOrderId: workOrder.id,
      });
      setActiveCommand(res.data);
      toast.success(`Đã gửi lệnh ${operation} cho ngăn ${slot.slotCode}`);
    } catch (err) {
      toast.error(getUserErrorMessage(err));
    } finally {
      setBusy(false);
      setEmptyConfirmSlot(null);
    }
  };

  const handleReconcile = async (outcome: 'DONE' | 'NOT_DONE') => {
    if (!activeCommand) return;
    setBusy(true);
    try {
      const res = await workOrdersApi.reconcileCommand(activeCommand.id, outcome, reconcileNote.trim() || outcome);
      setActiveCommand(res.data);
      setReconcileNote('');
      toast.success('Đã đối soát lệnh bảo trì');
      await loadAll();
    } catch (err) {
      toast.error(getUserErrorMessage(err));
    } finally {
      setBusy(false);
    }
  };

  const openLoadModal = async (line: RestockLine) => {
    setLoadTargetLine(line);
    setLoadQty(Math.max(1, line.plannedQuantity - line.loadedQuantity));
    try {
      const res = await apiRequest<PageResult<BatchOption>>('/product-batches', {
        query: { productId: line.productId, page: 0, size: 50 },
      });
      const list = res.data.content ?? [];
      setBatches(list);
      if (list.length > 0) setLoadBatchId(list[0].id);
    } catch {
      setBatches([]);
    }
  };

  const submitLoad = async (acknowledgeExpiryInversion: boolean) => {
    if (!workOrder || !loadTargetLine || !loadBatchId) return;
    setBusy(true);
    try {
      await workOrdersApi.loadRestockLine(workOrder.id, loadTargetLine.id, {
        batchId: loadBatchId,
        quantity: loadQty,
        acknowledgeExpiryInversion,
      });
      toast.success('Đã ghi nhận nạp hàng');
      setExpiryInversionOpen(false);
      setLoadTargetLine(null);
      await loadAll();
    } catch (err) {
      if (err instanceof ApiError && err.businessCode === 'EXPIRY_INVERSION') {
        setExpiryInversionOpen(true);
      } else {
        toast.error(getUserErrorMessage(err));
      }
    } finally {
      setBusy(false);
    }
  };

  const handleComplete = async () => {
    if (!workOrder) return;
    if (!resultNote.trim()) {
      toast.error('Vui lòng nhập ghi chú kết quả thực hiện.');
      return;
    }
    setBusy(true);
    setEvidenceMissing([]);
    try {
      await workOrdersApi.complete(workOrder.id, {
        resultNote: resultNote.trim(),
        resolveLinkedAlerts: true,
      });
      toast.success(isAdmin ? 'Đã hoàn tất phiếu' : 'Đã gửi phiếu chờ Admin duyệt');
      await loadAll();
    } catch (err) {
      if (err instanceof ApiError && err.businessCode === 'EVIDENCE_INCOMPLETE') {
        const missing = (err.rawBody as { data?: { missing?: string[] } } | null)?.data?.missing ?? [err.message];
        setEvidenceMissing(missing);
      }
      toast.error(getUserErrorMessage(err));
    } finally {
      setBusy(false);
    }
  };

  const openAssignModal = async () => {
    setAssignOpen(true);
    try {
      const res = await apiRequest<PageResult<StaffUserOption>>('/users', { query: { page: 0, size: 100 } });
      const list = res.data.content ?? [];
      setStaffUsers(list);
      if (list.length > 0) setSelectedAssigneeId(list[0].id);
    } catch {
      // ignore
    }
  };

  const handleAssign = async () => {
    if (!workOrder || !selectedAssigneeId) return;
    setBusy(true);
    try {
      await workOrdersApi.assign(workOrder.id, selectedAssigneeId);
      toast.success('Đã gán nhân viên thực hiện');
      setAssignOpen(false);
      await loadAll();
    } catch (err) {
      toast.error(getUserErrorMessage(err));
    } finally {
      setBusy(false);
    }
  };

  const handleCancelWorkOrder = async () => {
    if (!workOrder || !cancelReason.trim()) {
      toast.error('Vui lòng nhập lý do hủy phiếu.');
      return;
    }
    setBusy(true);
    try {
      await workOrdersApi.cancel(workOrder.id, cancelReason.trim());
      toast.success('Đã hủy phiếu công việc');
      setCancelOpen(false);
      await loadAll();
    } catch (err) {
      toast.error(getUserErrorMessage(err));
    } finally {
      setBusy(false);
    }
  };

  if (loading) return <LoadingState />;
  if (error || !workOrder) return <ErrorState message={error || 'Không tìm thấy phiếu.'} onRetry={() => void loadAll()} />;

  const anyColumnOpen = slots.some((s) => s.columnOpen);

  return (
    <div className="space-y-6">
      {/* Header */}
      <div className="flex flex-wrap items-start justify-between gap-4">
        <div>
          <div className="flex flex-wrap items-center gap-2">
            <span className="font-mono text-sm font-bold text-slate-600">{workOrder.code}</span>
            <Badge tone="slate">{workOrder.type}</Badge>
            <Badge tone={statusTone(workOrder.status)}>{workOrder.status}</Badge>
          </div>
          <h1 className="mt-1 text-2xl font-bold text-slate-900">{workOrder.title}</h1>
          <p className="text-sm text-slate-500">
            Máy: <strong>{workOrder.machineCode || workOrder.machineName}</strong> · Hạn:{' '}
            {formatVnDateTime(workOrder.dueAt)}
          </p>
        </div>

        <div className="flex flex-wrap gap-2">
          {isAdmin && (workOrder.status === 'OPEN' || workOrder.status === 'ASSIGNED') && (
            <Button variant="outline" onClick={() => void openAssignModal()}>
              <UserPlus className="h-4 w-4" />
              Giao nhân viên
            </Button>
          )}
          {isAdmin && workOrder.status === 'PENDING_REVIEW' && (
            <Link to={`/admin/work-orders/${workOrder.id}/review`}>
              <Button>Mở màn hình duyệt</Button>
            </Link>
          )}
          {isAdmin && workOrder.status !== 'DONE' && workOrder.status !== 'CANCELLED' && (
            <Button variant="danger" onClick={() => setCancelOpen(true)}>
              <XCircle className="h-4 w-4" />
              Hủy phiếu
            </Button>
          )}
          {isStaff && (workOrder.status === 'ASSIGNED' || workOrder.status === 'OPEN') && (
            <Button loading={busy} onClick={() => void handleStart()}>
              <Play className="h-4 w-4" />
              Bắt đầu thực hiện
            </Button>
          )}
        </div>
      </div>

      {/* Rejection Banner */}
      {workOrder.status === 'REJECTED' && workOrder.rejectionReason && (
        <div className="rounded-2xl border border-rose-200 bg-rose-50 p-4 text-sm text-rose-800">
          <strong>Phiếu bị trả lại:</strong> {workOrder.rejectionReason}
        </div>
      )}

      {/* Evidence Incomplete Red Checklist */}
      {evidenceMissing.length > 0 && (
        <div className="rounded-2xl border border-rose-300 bg-rose-50 p-4 text-sm text-rose-800">
          <p className="font-semibold flex items-center gap-1.5">
            <AlertTriangle className="h-4 w-4" />
            Minh chứng còn thiếu để gửi duyệt:
          </p>
          <ul className="mt-2 list-disc list-inside space-y-1 text-xs">
            {evidenceMissing.map((m, i) => (
              <li key={i}>{m}</li>
            ))}
          </ul>
        </div>
      )}

      {/* Staff-only Slot Maintenance Commands (ONLY in IN_PROGRESS assigned ticket; hidden from Admin) */}
      {isAssignedStaffInProgress && (
        <Card>
          <CardHeader
            title="Thao tác phần cứng trên ngăn (Staff)"
            subtitle="Mỗi lần bấm sinh 1 Idempotency-Key; trạng thái lệnh tự cập nhật mỗi 2.5 giây"
            action={<Wrench className="h-5 w-5 text-[#14532D]" />}
          />

          <div className="mb-4 grid grid-cols-1 sm:grid-cols-2 gap-3">
            <select
              value={selectedReason}
              onChange={(e) => setSelectedReason(e.target.value)}
              className="rounded-xl border border-slate-300 px-3 py-2 text-sm bg-white"
            >
              <option value="EXPIRED">Lý do: Hết hạn (EXPIRED)</option>
              <option value="DAMAGED">Lý do: Hư hỏng (DAMAGED)</option>
              <option value="DISPENSE_FAILED">Lý do: Kẹt / Nhả lỗi (DISPENSE_FAILED)</option>
              <option value="RESTOCK">Lý do: Nạp hàng (RESTOCK)</option>
              <option value="INSPECTION">Lý do: Kiểm tra (INSPECTION)</option>
              <option value="OTHER">Lý do: Khác (OTHER - bắt buộc ghi chú)</option>
            </select>
            <input
              type="text"
              value={commandNote}
              onChange={(e) => setCommandNote(e.target.value)}
              placeholder="Ghi chú lệnh bảo trì..."
              className="rounded-xl border border-slate-300 px-3 py-2 text-sm"
            />
          </div>

          {activeCommand && (
            <div className="mb-4 rounded-xl border border-emerald-200 bg-emerald-50/50 p-3.5 text-sm">
              <div className="flex flex-wrap items-center justify-between gap-2">
                <span>
                  Lệnh đang theo dõi: <strong>{activeCommand.operation}</strong> ({activeCommand.slotCode || 'Máy'})
                </span>
                <Badge tone={statusTone(activeCommand.status)}>{activeCommand.status}</Badge>
              </div>
              {activeCommand.status === 'NEEDS_RECONCILIATION' && (
                <div className="mt-3 space-y-2 border-t border-emerald-200 pt-3">
                  <p className="text-xs font-semibold text-amber-800">
                    Không xác định được máy đã thực hiện xong hay chưa. Máy đã thực sự rút/đóng chưa?
                  </p>
                  <input
                    type="text"
                    value={reconcileNote}
                    onChange={(e) => setReconcileNote(e.target.value)}
                    placeholder="Ghi chú đối soát..."
                    className="w-full rounded-lg border border-slate-300 bg-white px-3 py-1.5 text-xs"
                  />
                  <div className="flex gap-2">
                    <Button size="sm" loading={busy} onClick={() => void handleReconcile('DONE')}>
                      Đã thực hiện (DONE)
                    </Button>
                    <Button size="sm" variant="outline" loading={busy} onClick={() => void handleReconcile('NOT_DONE')}>
                      Chưa thực hiện (NOT_DONE)
                    </Button>
                  </div>
                </div>
              )}
            </div>
          )}

          <div className="grid grid-cols-1 md:grid-cols-2 gap-4">
            {slots.map((slot) => (
              <div key={slot.id} className="rounded-xl border border-slate-200 p-4 space-y-3">
                <div className="flex items-center justify-between">
                  <span className="font-bold text-slate-900 flex items-center gap-1.5">
                    <Cpu className="h-4 w-4 text-[#14532D]" />
                    Ngăn {slot.slotCode}
                  </span>
                  <div className="flex gap-1.5">
                    <Badge tone={statusTone(slot.status)}>{slot.status}</Badge>
                    {slot.refillGateOpen && <Badge tone="amber">Cổng nạp đang mở</Badge>}
                    {slot.columnOpen && <Badge tone="rose">Cột đang mở</Badge>}
                  </div>
                </div>

                {slot.columnOpen ? (
                  <Button
                    size="sm"
                    className="w-full"
                    loading={busy}
                    onClick={() => void executeSlotCommand(slot, 'CLOSE_COLUMN')}
                  >
                    Hoàn thành xả tô (CLOSE_COLUMN)
                  </Button>
                ) : (
                  <div className="grid grid-cols-2 gap-2">
                    <Button
                      size="sm"
                      variant="outline"
                      disabled={busy || anyColumnOpen}
                      onClick={() => void executeSlotCommand(slot, 'REMOVE_ITEM')}
                    >
                      Rút hộp đáy
                    </Button>
                    <Button
                      size="sm"
                      variant="danger"
                      disabled={busy || anyColumnOpen}
                      onClick={() => setEmptyConfirmSlot(slot)}
                    >
                      Xả cột
                    </Button>
                    <Button
                      size="sm"
                      variant="secondary"
                      disabled={busy || anyColumnOpen}
                      onClick={() => void executeSlotCommand(slot, 'OPEN_REFILL')}
                    >
                      <DoorOpen className="h-3.5 w-3.5" />
                      Mở cổng nạp
                    </Button>
                    <Button
                      size="sm"
                      variant="outline"
                      disabled={busy || anyColumnOpen}
                      onClick={() => void executeSlotCommand(slot, 'CLOSE_REFILL')}
                    >
                      <DoorClosed className="h-3.5 w-3.5" />
                      Đóng cổng nạp
                    </Button>
                  </div>
                )}
              </div>
            ))}
          </div>
        </Card>
      )}

      {/* Restock Lines */}
      {workOrder.type === 'RESTOCK' && (
        <Card>
          <CardHeader title="Danh sách dòng nạp hàng" subtitle="Theo dõi số lượng dự kiến và đã nạp" />
          {restockLines.length === 0 ? (
            <p className="text-sm text-slate-500">Chưa có dòng nạp hàng.</p>
          ) : (
            <div className="space-y-2.5">
              {restockLines.map((line) => (
                <div
                  key={line.id}
                  className="flex flex-wrap items-center justify-between gap-3 rounded-xl border border-slate-200 p-3.5"
                >
                  <div>
                    <p className="text-sm font-semibold text-slate-900">
                      Ngăn {line.slotCode} — {line.productName}
                    </p>
                    <p className="text-xs text-slate-500">
                      Đã nạp: <strong>{line.loadedQuantity}</strong> / {line.plannedQuantity} hộp
                    </p>
                  </div>
                  {isAssignedStaffInProgress && (
                    <Button size="sm" onClick={() => void openLoadModal(line)}>
                      Nạp hộp vào dòng
                    </Button>
                  )}
                </div>
              ))}
            </div>
          )}
        </Card>
      )}

      {/* Photo Evidence */}
      <Card>
        <CardHeader
          title={`Ảnh minh chứng (${attachments.length}/15)`}
          subtitle="Ảnh sử dụng signed URL hạn 5 phút; tải lại trang để làm mới liên kết"
        />
        {isAssignedStaffInProgress && (
          <div className="mb-4 flex flex-wrap items-center gap-3">
            <select
              value={uploadPhase}
              onChange={(e) => setUploadPhase(e.target.value as 'AT_MACHINE' | 'BEFORE' | 'AFTER')}
              className="rounded-xl border border-slate-300 px-3 py-2 text-sm bg-white"
            >
              <option value="AT_MACHINE">Pha: Tại máy (AT_MACHINE)</option>
              <option value="BEFORE">Pha: Trước khi làm (BEFORE)</option>
              <option value="AFTER">Pha: Sau khi làm (AFTER)</option>
            </select>
            <label className="inline-flex items-center gap-2 rounded-full bg-[#14532D] px-4 py-2 text-sm font-medium text-white hover:bg-[#166534] cursor-pointer">
              <Camera className="h-4 w-4" />
              Chụp / Tải ảnh lên
              <input
                type="file"
                accept="image/*"
                capture="environment"
                onChange={(e) => void handleUploadPhoto(e)}
                className="hidden"
              />
            </label>
          </div>
        )}

        {attachments.length === 0 ? (
          <p className="text-sm text-slate-500">Chưa có ảnh minh chứng.</p>
        ) : (
          <div className="grid grid-cols-2 sm:grid-cols-4 gap-3">
            {attachments.map((att) => (
              <div key={att.id} className="relative rounded-xl border border-slate-200 overflow-hidden bg-slate-50">
                <img src={att.thumbnailUrl || att.url} alt={att.phase} className="h-32 w-full object-cover" />
                <div className="p-2 flex items-center justify-between text-xs">
                  <Badge tone="slate">{att.phase}</Badge>
                  {isAssignedStaffInProgress && (
                    <button
                      type="button"
                      onClick={() => void handleDeleteAttachment(att.id)}
                      className="text-rose-600 hover:text-rose-800 cursor-pointer"
                    >
                      <Trash2 className="h-3.5 w-3.5" />
                    </button>
                  )}
                </div>
              </div>
            ))}
          </div>
        )}
      </Card>

      {/* Future-Ready Slot Tasks Placeholder */}
      <Card>
        <CardHeader
          title="Nhiệm vụ theo ngăn"
          subtitle="Khu vực dành cho các nhiệm vụ chi tiết từng ngăn (rút hộp hết hạn, xử lý kẹt, xả ngăn)"
        />
        <p className="text-xs text-slate-500">Chưa có nhiệm vụ chi tiết theo ngăn cho phiếu này.</p>
      </Card>

      {/* Complete / Submit for Review */}
      {isAssignedStaffInProgress && (
        <Card>
          <CardHeader title="Hoàn thành & Gửi duyệt" />
          <div className="space-y-3">
            <textarea
              rows={3}
              value={resultNote}
              onChange={(e) => setResultNote(e.target.value)}
              placeholder="Nhập tóm tắt kết quả công việc tại máy..."
              className="w-full rounded-xl border border-slate-300 p-3 text-sm focus:border-[#14532D] focus:outline-none"
            />
            <Button loading={busy} onClick={() => void handleComplete()}>
              <Send className="h-4 w-4" />
              Gửi duyệt hoàn thành
            </Button>
          </div>
        </Card>
      )}

      {/* Confirm Empty Column */}
      <ConfirmDialog
        open={Boolean(emptyConfirmSlot)}
        onOpenChange={(open) => {
          if (!open) setEmptyConfirmSlot(null);
        }}
        title={`Xác nhận xả cột ${emptyConfirmSlot?.slotCode || ''}`}
        description="Hành động này sẽ mở cổng để xả toàn bộ hộp trong cột. Hãy chắc chắn bạn đã đặt khay hứng bên dưới."
        confirmLabel="Xác nhận xả cột"
        danger
        loading={busy}
        onConfirm={() => {
          if (emptyConfirmSlot) return executeSlotCommand(emptyConfirmSlot, 'EMPTY_COLUMN');
        }}
      />

      {/* Restock Load Modal */}
      <ModalDialog
        open={Boolean(loadTargetLine)}
        onOpenChange={(open) => {
          if (!open) setLoadTargetLine(null);
        }}
        title={`Nạp hàng ngăn ${loadTargetLine?.slotCode || ''}`}
        maxWidthClass="max-w-md"
      >
        <div className="space-y-4">
          <div>
            <label className="block text-xs font-medium text-slate-700 mb-1">Chọn lô sản phẩm</label>
            <select
              value={loadBatchId}
              onChange={(e) => setLoadBatchId(e.target.value)}
              className="w-full rounded-xl border border-slate-300 px-3 py-2 text-sm bg-white"
            >
              {batches.map((b) => (
                <option key={b.id} value={b.id}>
                  {b.batchCode} (HSD: {formatVnDateTime(b.expiresAt)})
                </option>
              ))}
            </select>
          </div>
          <div>
            <label className="block text-xs font-medium text-slate-700 mb-1">Số lượng hộp nạp</label>
            <input
              type="number"
              min={1}
              value={loadQty}
              onChange={(e) => setLoadQty(Math.max(1, Number(e.target.value)))}
              className="w-full rounded-xl border border-slate-300 px-3 py-2 text-sm"
            />
          </div>
          <div className="flex justify-end gap-2">
            <Button variant="outline" onClick={() => setLoadTargetLine(null)}>
              Hủy
            </Button>
            <Button loading={busy} onClick={() => void submitLoad(false)}>
              <CheckCircle2 className="h-4 w-4" />
              Xác nhận nạp
            </Button>
          </div>
        </div>
      </ModalDialog>

      {/* EXPIRY_INVERSION Confirmation */}
      <ConfirmDialog
        open={expiryInversionOpen}
        onOpenChange={setExpiryInversionOpen}
        title="Cảnh báo đảo ngược hạn sử dụng (EXPIRY_INVERSION)"
        description="Lô hàng bạn sắp nạp có hạn sử dụng sớm hơn các hộp đang nằm ở phía dưới trong ngăn. Bạn có chắc chắn muốn tiếp tục nạp không?"
        confirmLabel="Tôi xác nhận, tiếp tục nạp"
        danger
        loading={busy}
        onConfirm={() => submitLoad(true)}
      />

      {/* Admin Assign Modal */}
      <ModalDialog open={assignOpen} onOpenChange={setAssignOpen} title="Giao phiếu cho nhân viên" maxWidthClass="max-w-md">
        <div className="space-y-4">
          <select
            value={selectedAssigneeId}
            onChange={(e) => setSelectedAssigneeId(e.target.value)}
            className="w-full rounded-xl border border-slate-300 px-3 py-2 text-sm bg-white"
          >
            {staffUsers.map((u) => (
              <option key={u.id} value={u.id}>
                {u.fullName ? `${u.fullName} (${u.email})` : u.email}
              </option>
            ))}
          </select>
          <div className="flex justify-end gap-2">
            <Button variant="outline" onClick={() => setAssignOpen(false)}>
              Hủy
            </Button>
            <Button loading={busy} onClick={() => void handleAssign()}>
              Xác nhận giao
            </Button>
          </div>
        </div>
      </ModalDialog>

      {/* Admin Cancel Confirm */}
      <ConfirmDialog
        open={cancelOpen}
        onOpenChange={setCancelOpen}
        title="Xác nhận hủy phiếu công việc"
        description="Hành động này không thể hoàn tác. Vui lòng nhập lý do hủy phiếu."
        confirmLabel="Hủy phiếu"
        danger
        loading={busy}
        onConfirm={handleCancelWorkOrder}
      >
        <input
          type="text"
          value={cancelReason}
          onChange={(e) => setCancelReason(e.target.value)}
          placeholder="Nhập lý do hủy..."
          className="w-full rounded-xl border border-slate-300 px-3 py-2 text-sm"
        />
      </ConfirmDialog>
    </div>
  );
}
