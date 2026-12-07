import { useCallback, useEffect, useState } from 'react';
import { RotateCcw } from 'lucide-react';
import { toast } from 'sonner';
import { apiRequest, type PageResult } from '@/api/client';
import { getUserErrorMessage } from '@/api/errors';
import { formatVnDateTime, formatVnd } from '@/shared/lib/format';
import { Badge, statusTone } from '@/shared/ui/Badge';
import { Button } from '@/shared/ui/Button';
import { Card } from '@/shared/ui/Card';
import { ConfirmDialog } from '@/shared/ui/ConfirmDialog';
import { Pagination } from '@/shared/ui/Pagination';
import { EmptyState, ErrorState, LoadingState } from '@/shared/ui/StateViews';

interface OrderSummary {
  id: string;
  orderCode: string;
  machineCode?: string;
  productName?: string;
  amount: number;
  status: string;
  createdAt: string;
}

interface PaymentSummary {
  id: string;
  orderCode?: string;
  provider: string;
  amount: number;
  status: string;
  createdAt: string;
}

interface WebhookLogItem {
  id: string;
  provider: string;
  verified: boolean;
  statusCode?: number;
  createdAt: string;
}

interface RefundCandidate {
  paymentId: string;
  orderCode: string;
  reason: string;
  amount: number;
  payerAccountNumber?: string | null;
  payerAccountName?: string | null;
  reportCode?: string | null;
}

interface RefundRecord {
  id: string;
  orderCode?: string;
  amount: number;
  reason: string;
  transferReference: string;
  refundedAt: string;
}

export function OrdersPage() {
  const [statusFilter, setStatusFilter] = useState('');
  const [items, setItems] = useState<OrderSummary[]>([]);
  const [page, setPage] = useState(0);
  const [totalPages, setTotalPages] = useState(0);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);

  const load = useCallback(async () => {
    setLoading(true);
    setError(null);
    try {
      const res = await apiRequest<PageResult<OrderSummary>>('/orders', {
        query: { status: statusFilter || undefined, page, size: 20 },
      });
      setItems(res.data.content ?? []);
      setTotalPages(res.data.totalPages ?? 0);
    } catch (err) {
      setError(getUserErrorMessage(err));
    } finally {
      setLoading(false);
    }
  }, [statusFilter, page]);

  useEffect(() => {
    void load();
  }, [load]);

  return (
    <div className="space-y-5">
      <div>
        <h1 className="text-2xl font-bold text-slate-900">Đơn hàng</h1>
        <p className="text-sm text-slate-500">Chỉ đọc; trạng thái đơn do backend và webhook điều khiển</p>
      </div>

      <Card className="p-4">
        <select
          value={statusFilter}
          onChange={(e) => {
            setStatusFilter(e.target.value);
            setPage(0);
          }}
          className="rounded-xl border border-slate-200 px-3 py-2 text-sm bg-white"
        >
          <option value="">Tất cả trạng thái</option>
          <option value="PENDING_PAYMENT">PENDING_PAYMENT</option>
          <option value="PAID">PAID</option>
          <option value="DISPENSING">DISPENSING</option>
          <option value="COMPLETED">COMPLETED</option>
          <option value="CANCELLED">CANCELLED</option>
          <option value="PAYMENT_FAILED">PAYMENT_FAILED</option>
          <option value="DISPENSE_FAILED">DISPENSE_FAILED</option>
          <option value="REFUNDED">REFUNDED</option>
        </select>
      </Card>

      {loading ? (
        <LoadingState />
      ) : error ? (
        <ErrorState message={error} onRetry={() => void load()} />
      ) : items.length === 0 ? (
        <EmptyState title="Chưa có đơn hàng" />
      ) : (
        <Card className="p-0 overflow-x-auto">
          <table className="w-full text-sm">
            <thead className="bg-slate-50 text-left text-xs text-slate-500">
              <tr>
                <th className="px-4 py-3">Mã đơn</th>
                <th className="px-4 py-3">Máy</th>
                <th className="px-4 py-3">Số tiền</th>
                <th className="px-4 py-3">Trạng thái</th>
                <th className="px-4 py-3">Thời gian (VN)</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-slate-100">
              {items.map((o) => (
                <tr key={o.id}>
                  <td className="px-4 py-3 font-mono text-xs font-bold">{o.orderCode}</td>
                  <td className="px-4 py-3">{o.machineCode || '—'}</td>
                  <td className="px-4 py-3 font-semibold text-[#14532D]">{formatVnd(o.amount)}</td>
                  <td className="px-4 py-3">
                    <Badge tone={statusTone(o.status)}>{o.status}</Badge>
                  </td>
                  <td className="px-4 py-3 text-slate-600">{formatVnDateTime(o.createdAt)}</td>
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

export function PaymentsPage() {
  const [items, setItems] = useState<PaymentSummary[]>([]);
  const [page, setPage] = useState(0);
  const [totalPages, setTotalPages] = useState(0);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);

  const load = useCallback(async () => {
    setLoading(true);
    setError(null);
    try {
      const res = await apiRequest<PageResult<PaymentSummary>>('/payments', { query: { page, size: 20 } });
      setItems(res.data.content ?? []);
      setTotalPages(res.data.totalPages ?? 0);
    } catch (err) {
      setError(getUserErrorMessage(err));
    } finally {
      setLoading(false);
    }
  }, [page]);

  useEffect(() => {
    void load();
  }, [load]);

  return (
    <div className="space-y-5">
      <h1 className="text-2xl font-bold text-slate-900">Giao dịch thanh toán (Admin)</h1>
      {loading ? (
        <LoadingState />
      ) : error ? (
        <ErrorState message={error} onRetry={() => void load()} />
      ) : items.length === 0 ? (
        <EmptyState title="Chưa có giao dịch thanh toán" />
      ) : (
        <Card className="p-0 overflow-x-auto">
          <table className="w-full text-sm">
            <thead className="bg-slate-50 text-left text-xs text-slate-500">
              <tr>
                <th className="px-4 py-3">Mã đơn</th>
                <th className="px-4 py-3">Cổng</th>
                <th className="px-4 py-3">Số tiền</th>
                <th className="px-4 py-3">Trạng thái</th>
                <th className="px-4 py-3">Thời gian</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-slate-100">
              {items.map((p) => (
                <tr key={p.id}>
                  <td className="px-4 py-3 font-mono text-xs font-semibold">{p.orderCode || p.id}</td>
                  <td className="px-4 py-3">{p.provider}</td>
                  <td className="px-4 py-3 font-semibold">{formatVnd(p.amount)}</td>
                  <td className="px-4 py-3">
                    <Badge tone={statusTone(p.status)}>{p.status}</Badge>
                  </td>
                  <td className="px-4 py-3 text-slate-600">{formatVnDateTime(p.createdAt)}</td>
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

export function WebhookLogsPage() {
  const [items, setItems] = useState<WebhookLogItem[]>([]);
  const [page, setPage] = useState(0);
  const [totalPages, setTotalPages] = useState(0);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);

  const load = useCallback(async () => {
    setLoading(true);
    setError(null);
    try {
      const res = await apiRequest<PageResult<WebhookLogItem>>('/payment-webhook-logs', { query: { page, size: 20 } });
      setItems(res.data.content ?? []);
      setTotalPages(res.data.totalPages ?? 0);
    } catch (err) {
      setError(getUserErrorMessage(err));
    } finally {
      setLoading(false);
    }
  }, [page]);

  useEffect(() => {
    void load();
  }, [load]);

  return (
    <div className="space-y-5">
      <h1 className="text-2xl font-bold text-slate-900">Webhook Logs (Admin)</h1>
      {loading ? (
        <LoadingState />
      ) : error ? (
        <ErrorState message={error} onRetry={() => void load()} />
      ) : items.length === 0 ? (
        <EmptyState title="Chưa có log webhook" />
      ) : (
        <Card className="p-0 overflow-x-auto">
          <table className="w-full text-sm">
            <thead className="bg-slate-50 text-left text-xs text-slate-500">
              <tr>
                <th className="px-4 py-3">Provider</th>
                <th className="px-4 py-3">Chữ ký hợp lệ</th>
                <th className="px-4 py-3">Thời gian</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-slate-100">
              {items.map((w) => (
                <tr key={w.id}>
                  <td className="px-4 py-3 font-semibold">{w.provider}</td>
                  <td className="px-4 py-3">
                    <Badge tone={w.verified ? 'green' : 'rose'}>{w.verified ? 'Hợp lệ' : 'Không hợp lệ'}</Badge>
                  </td>
                  <td className="px-4 py-3 text-slate-600">{formatVnDateTime(w.createdAt)}</td>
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

export function RefundsPage() {
  const [tab, setTab] = useState<'candidates' | 'history'>('candidates');
  const [candidates, setCandidates] = useState<RefundCandidate[]>([]);
  const [history, setHistory] = useState<RefundRecord[]>([]);
  const [summaryTotal, setSummaryTotal] = useState<number>(0);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);

  const [refundTarget, setRefundTarget] = useState<RefundCandidate | null>(null);
  const [transferRef, setTransferRef] = useState('');
  const [note, setNote] = useState('');
  const [busy, setBusy] = useState(false);

  const load = useCallback(async () => {
    setLoading(true);
    setError(null);
    try {
      const [candRes, histRes, sumRes] = await Promise.all([
        apiRequest<PageResult<RefundCandidate>>('/refunds/candidates', { query: { page: 0, size: 50 } }),
        apiRequest<PageResult<RefundRecord>>('/refunds', { query: { page: 0, size: 50 } }),
        apiRequest<{ totalRefundedAmount?: number }>('/refunds/summary').catch(() => null),
      ]);
      setCandidates(candRes.data.content ?? []);
      setHistory(histRes.data.content ?? []);
      setSummaryTotal(sumRes?.data?.totalRefundedAmount ?? 0);
    } catch (err) {
      setError(getUserErrorMessage(err));
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    void load();
  }, [load]);

  const handleRecordRefund = async () => {
    if (!refundTarget || !transferRef.trim()) {
      toast.error('Vui lòng nhập mã giao dịch chuyển khoản.');
      return;
    }
    setBusy(true);
    try {
      await apiRequest(`/payments/${refundTarget.paymentId}/refund`, {
        method: 'POST',
        body: {
          reason: refundTarget.reason,
          transferReference: transferRef.trim(),
          note: note.trim() || null,
        },
      });
      toast.success('Đã ghi nhận hoàn tiền thành công');
      setRefundTarget(null);
      setTransferRef('');
      setNote('');
      await load();
    } catch (err) {
      toast.error(getUserErrorMessage(err));
    } finally {
      setBusy(false);
    }
  };

  return (
    <div className="space-y-5">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div>
          <h1 className="text-2xl font-bold text-slate-900">Hoàn tiền thủ công (Admin)</h1>
          <p className="text-sm text-slate-500">Chuyển khoản qua ngân hàng bên ngoài và ghi nhận đối chiếu tại đây</p>
        </div>
        <Card className="py-2.5 px-4">
          <span className="text-xs text-slate-500">Tổng đã hoàn: </span>
          <strong className="text-base text-[#14532D]">{formatVnd(summaryTotal)}</strong>
        </Card>
      </div>

      <div className="flex gap-2">
        <Button size="sm" variant={tab === 'candidates' ? 'primary' : 'outline'} onClick={() => setTab('candidates')}>
          Cần hoàn tiền ({candidates.length})
        </Button>
        <Button size="sm" variant={tab === 'history' ? 'primary' : 'outline'} onClick={() => setTab('history')}>
          Lịch sử đã hoàn ({history.length})
        </Button>
      </div>

      {loading ? (
        <LoadingState />
      ) : error ? (
        <ErrorState message={error} onRetry={() => void load()} />
      ) : tab === 'candidates' ? (
        candidates.length === 0 ? (
          <EmptyState title="Không có đơn nào chờ hoàn tiền" />
        ) : (
          <Card className="p-0 overflow-x-auto">
            <table className="w-full text-sm">
              <thead className="bg-slate-50 text-left text-xs text-slate-500">
                <tr>
                  <th className="px-4 py-3">Mã đơn</th>
                  <th className="px-4 py-3">Lý do</th>
                  <th className="px-4 py-3">Số tiền</th>
                  <th className="px-4 py-3">Tài khoản người chuyển</th>
                  <th className="px-4 py-3 text-right">Thao tác</th>
                </tr>
              </thead>
              <tbody className="divide-y divide-slate-100">
                {candidates.map((c) => (
                  <tr key={c.paymentId}>
                    <td className="px-4 py-3 font-mono text-xs font-bold">{c.orderCode}</td>
                    <td className="px-4 py-3">
                      <Badge tone="amber">{c.reason}</Badge>
                    </td>
                    <td className="px-4 py-3 font-semibold text-[#14532D]">{formatVnd(c.amount)}</td>
                    <td className="px-4 py-3 text-xs text-slate-600">
                      {c.payerAccountNumber ? `${c.payerAccountNumber} (${c.payerAccountName || ''})` : '—'}
                    </td>
                    <td className="px-4 py-3 text-right">
                      <Button size="sm" onClick={() => setRefundTarget(c)}>
                        <RotateCcw className="h-3.5 w-3.5" />
                        Ghi nhận hoàn
                      </Button>
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </Card>
        )
      ) : history.length === 0 ? (
        <EmptyState title="Chưa có lịch sử hoàn tiền" />
      ) : (
        <Card className="p-0 overflow-x-auto">
          <table className="w-full text-sm">
            <thead className="bg-slate-50 text-left text-xs text-slate-500">
              <tr>
                <th className="px-4 py-3">Mã đơn</th>
                <th className="px-4 py-3">Số tiền</th>
                <th className="px-4 py-3">Mã tham chiếu CK</th>
                <th className="px-4 py-3">Thời gian hoàn</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-slate-100">
              {history.map((h) => (
                <tr key={h.id}>
                  <td className="px-4 py-3 font-mono text-xs font-bold">{h.orderCode || '—'}</td>
                  <td className="px-4 py-3 font-semibold">{formatVnd(h.amount)}</td>
                  <td className="px-4 py-3 font-mono text-xs">{h.transferReference}</td>
                  <td className="px-4 py-3 text-slate-600">{formatVnDateTime(h.refundedAt)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </Card>
      )}

      <ConfirmDialog
        open={Boolean(refundTarget)}
        onOpenChange={(open) => {
          if (!open) setRefundTarget(null);
        }}
        title={`Xác nhận ghi nhận hoàn ${refundTarget ? formatVnd(refundTarget.amount) : ''}`}
        description="Hành động này không thể hoàn tác. Chỉ xác nhận sau khi bạn đã chuyển khoản thành công ngoài hệ thống."
        confirmLabel="Xác nhận đã hoàn tiền"
        danger
        loading={busy}
        onConfirm={handleRecordRefund}
      >
        <div className="space-y-3">
          <input
            type="text"
            value={transferRef}
            onChange={(e) => setTransferRef(e.target.value)}
            placeholder="Mã tham chiếu giao dịch ngân hàng..."
            className="w-full rounded-xl border border-slate-300 px-3 py-2 text-sm"
          />
          <input
            type="text"
            value={note}
            onChange={(e) => setNote(e.target.value)}
            placeholder="Ghi chú thêm (tùy chọn)..."
            className="w-full rounded-xl border border-slate-300 px-3 py-2 text-sm"
          />
        </div>
      </ConfirmDialog>
    </div>
  );
}
