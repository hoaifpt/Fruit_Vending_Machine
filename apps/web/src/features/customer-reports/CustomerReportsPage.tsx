import { useCallback, useEffect, useState } from 'react';
import { Eye } from 'lucide-react';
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

interface CustomerReportSummary {
  id: string;
  reportCode: string;
  type: string;
  status: string;
  verdict?: string | null;
  machineCode?: string;
  orderCode?: string | null;
  customerPhoneMasked?: string | null;
  customerEmailMasked?: string | null;
  createdAt: string;
}

interface CustomerReportDetail extends CustomerReportSummary {
  description?: string | null;
  customerName?: string | null;
  customerPhone?: string | null;
  customerEmail?: string | null;
  photoIds?: string[];
}

export function CustomerReportsPage() {
  const { isAdmin } = useAuth();
  const [items, setItems] = useState<CustomerReportSummary[]>([]);
  const [page, setPage] = useState(0);
  const [totalPages, setTotalPages] = useState(0);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);

  const [detail, setDetail] = useState<CustomerReportDetail | null>(null);
  const [note, setNote] = useState('');
  const [busy, setBusy] = useState(false);

  const load = useCallback(async () => {
    setLoading(true);
    setError(null);
    try {
      const res = await apiRequest<PageResult<CustomerReportSummary>>('/customer-reports', { query: { page, size: 20 } });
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

  const openDetail = async (id: string) => {
    try {
      const res = await apiRequest<CustomerReportDetail>(`/customer-reports/${id}`);
      setDetail(res.data);
    } catch (err) {
      toast.error(getUserErrorMessage(err));
    }
  };

  const handleAction = async (action: 'review' | 'resolve' | 'reject', resolution?: string) => {
    if (!detail) return;
    setBusy(true);
    try {
      await apiRequest(`/customer-reports/${detail.id}/${action}`, {
        method: 'POST',
        body: action === 'review' ? {} : { resolution, note: note.trim() || action },
      });
      toast.success('Đã cập nhật báo cáo sự cố');
      setDetail(null);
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
      <div>
        <h1 className="text-2xl font-bold text-slate-900">Báo cáo sự cố từ khách hàng</h1>
        <p className="text-sm text-slate-500">
          {isAdmin
            ? 'Đối chiếu verdict tự động và xử lý/đóng báo cáo'
            : 'Chỉ hiển thị các báo cáo gắn với phiếu INCIDENT được giao cho bạn'}
        </p>
      </div>

      {loading ? (
        <LoadingState />
      ) : error ? (
        <ErrorState message={error} onRetry={() => void load()} />
      ) : items.length === 0 ? (
        <EmptyState title="Chưa có báo cáo sự cố" />
      ) : (
        <Card className="p-0 overflow-x-auto">
          <table className="w-full text-sm">
            <thead className="bg-slate-50 text-left text-xs text-slate-500">
              <tr>
                <th className="px-4 py-3">Mã báo cáo</th>
                <th className="px-4 py-3">Loại</th>
                <th className="px-4 py-3">Verdict</th>
                <th className="px-4 py-3">Trạng thái</th>
                <th className="px-4 py-3">Thời gian</th>
                <th className="px-4 py-3 text-right">Chi tiết</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-slate-100">
              {items.map((r) => (
                <tr key={r.id}>
                  <td className="px-4 py-3 font-mono text-xs font-bold">{r.reportCode}</td>
                  <td className="px-4 py-3">{r.type}</td>
                  <td className="px-4 py-3">
                    {r.verdict ? <Badge tone="blue">{r.verdict}</Badge> : '—'}
                  </td>
                  <td className="px-4 py-3">
                    <Badge tone={statusTone(r.status)}>{r.status}</Badge>
                  </td>
                  <td className="px-4 py-3 text-slate-600">{formatVnDateTime(r.createdAt)}</td>
                  <td className="px-4 py-3 text-right">
                    <Button size="sm" variant="outline" onClick={() => void openDetail(r.id)}>
                      <Eye className="h-3.5 w-3.5" />
                      Xem
                    </Button>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </Card>
      )}

      <Pagination page={page} totalPages={totalPages} onPageChange={setPage} />

      <ModalDialog
        open={Boolean(detail)}
        onOpenChange={(open) => {
          if (!open) setDetail(null);
        }}
        title={`Chi tiết báo cáo ${detail?.reportCode || ''}`}
        maxWidthClass="max-w-lg"
      >
        {detail && (
          <div className="space-y-4 text-sm">
            <div className="rounded-xl bg-slate-50 p-3.5 space-y-1">
              <p>
                <strong>Loại:</strong> {detail.type} · <strong>Verdict:</strong> {detail.verdict || '—'}
              </p>
              <p>
                <strong>Mã đơn:</strong> {detail.orderCode || '—'}
              </p>
              <p>
                <strong>Mô tả:</strong> {detail.description || '—'}
              </p>
              {isAdmin && (
                <p>
                  <strong>Liên hệ:</strong> {detail.customerName || '—'} · {detail.customerPhone || '—'} ·{' '}
                  {detail.customerEmail || '—'}
                </p>
              )}
            </div>

            {isAdmin && detail.status !== 'RESOLVED' && detail.status !== 'REJECTED' && (
              <div className="space-y-3 border-t border-slate-100 pt-3">
                <input
                  type="text"
                  value={note}
                  onChange={(e) => setNote(e.target.value)}
                  placeholder="Ghi chú xử lý..."
                  className="w-full rounded-xl border border-slate-300 px-3 py-2 text-sm"
                />
                <div className="flex flex-wrap gap-2">
                  {detail.status === 'NEW' && (
                    <Button size="sm" variant="outline" loading={busy} onClick={() => void handleAction('review')}>
                      Nhận xử lý (Review)
                    </Button>
                  )}
                  <Button size="sm" loading={busy} onClick={() => void handleAction('resolve', 'FIXED')}>
                    Đóng (FIXED)
                  </Button>
                  <Button size="sm" variant="secondary" loading={busy} onClick={() => void handleAction('resolve', 'NO_ACTION_NEEDED')}>
                    Không cần xử lý
                  </Button>
                  <Button size="sm" variant="danger" loading={busy} onClick={() => void handleAction('reject', 'SPAM')}>
                    Từ chối (SPAM)
                  </Button>
                </div>
              </div>
            )}
          </div>
        )}
      </ModalDialog>
    </div>
  );
}
