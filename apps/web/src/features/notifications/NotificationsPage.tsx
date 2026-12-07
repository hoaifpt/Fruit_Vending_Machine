import { useCallback, useEffect, useState } from 'react';
import { Bell, CheckCheck } from 'lucide-react';
import { useNavigate } from 'react-router-dom';
import { toast } from 'sonner';
import { getUserErrorMessage } from '@/api/errors';
import { formatVnDateTime } from '@/shared/lib/format';
import { Button } from '@/shared/ui/Button';
import { Card } from '@/shared/ui/Card';
import { Pagination } from '@/shared/ui/Pagination';
import { EmptyState, ErrorState, LoadingState } from '@/shared/ui/StateViews';
import { notificationsApi, type NotificationItem } from './api';

export function NotificationsPage() {
  const navigate = useNavigate();
  const [unreadOnly, setUnreadOnly] = useState(false);
  const [page, setPage] = useState(0);
  const [items, setItems] = useState<NotificationItem[]>([]);
  const [totalPages, setTotalPages] = useState(0);
  const [totalElements, setTotalElements] = useState(0);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [markingAll, setMarkingAll] = useState(false);

  const load = useCallback(async () => {
    setLoading(true);
    setError(null);
    try {
      const res = await notificationsApi.list({ unreadOnly: unreadOnly || undefined, page, size: 20 });
      setItems(res.data.content ?? []);
      setTotalPages(res.data.totalPages ?? 0);
      setTotalElements(res.data.totalElements ?? 0);
    } catch (err) {
      setError(getUserErrorMessage(err));
    } finally {
      setLoading(false);
    }
  }, [unreadOnly, page]);

  useEffect(() => {
    void load();
  }, [load]);

  const handleOpenNotification = async (item: NotificationItem) => {
    if (!item.read) {
      try {
        await notificationsApi.markRead(item.id);
        setItems((prev) => prev.map((x) => (x.id === item.id ? { ...x, read: true } : x)));
      } catch {
        // Ignore non-blocking read error on navigation
      }
    }
    if (item.alertId) {
      navigate(`/admin/alerts/${item.alertId}`);
    } else if (item.workOrderId) {
      navigate(`/admin/work-orders/${item.workOrderId}`);
    }
  };

  const handleMarkAllRead = async () => {
    setMarkingAll(true);
    try {
      await notificationsApi.markAllRead();
      toast.success('Đã đánh dấu tất cả thông báo là đã đọc');
      await load();
    } catch (err) {
      toast.error(getUserErrorMessage(err));
    } finally {
      setMarkingAll(false);
    }
  };

  return (
    <div className="space-y-5">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div>
          <h1 className="text-2xl font-bold text-slate-900">Thông báo</h1>
          <p className="text-sm text-slate-500">Cập nhật cảnh báo và phiếu công việc mới nhất</p>
        </div>
        <Button variant="outline" loading={markingAll} onClick={() => void handleMarkAllRead()}>
          <CheckCheck className="h-4 w-4" />
          Đánh dấu tất cả đã đọc
        </Button>
      </div>

      <div className="flex gap-2">
        <Button
          size="sm"
          variant={!unreadOnly ? 'primary' : 'outline'}
          onClick={() => {
            setUnreadOnly(false);
            setPage(0);
          }}
        >
          Tất cả
        </Button>
        <Button
          size="sm"
          variant={unreadOnly ? 'primary' : 'outline'}
          onClick={() => {
            setUnreadOnly(true);
            setPage(0);
          }}
        >
          Chưa đọc
        </Button>
      </div>

      {loading ? (
        <LoadingState />
      ) : error ? (
        <ErrorState message={error} onRetry={() => void load()} />
      ) : items.length === 0 ? (
        <EmptyState title="Không có thông báo" description="Bạn đã xem hết các thông báo hiện tại." />
      ) : (
        <Card className="p-0 overflow-hidden">
          <div className="divide-y divide-slate-100">
            {items.map((item) => (
              <button
                key={item.id}
                type="button"
                onClick={() => void handleOpenNotification(item)}
                className={`w-full text-left px-5 py-4 flex items-start gap-3 transition-colors hover:bg-slate-50 cursor-pointer ${
                  !item.read ? 'bg-emerald-50/40' : 'bg-white'
                }`}
              >
                <div className="mt-1">
                  {!item.read ? (
                    <span className="block h-2.5 w-2.5 rounded-full bg-[#14532D]" />
                  ) : (
                    <Bell className="h-4 w-4 text-slate-300" />
                  )}
                </div>
                <div className="flex-1 min-w-0">
                  <div className="flex items-center justify-between gap-2">
                    <p className={`text-sm ${!item.read ? 'font-semibold text-slate-900' : 'font-medium text-slate-700'}`}>
                      {item.title}
                    </p>
                    <span className="text-xs text-slate-400 shrink-0">{formatVnDateTime(item.createdAt)}</span>
                  </div>
                  <p className="mt-1 text-xs text-slate-600">{item.message}</p>
                </div>
              </button>
            ))}
          </div>
        </Card>
      )}

      <Pagination page={page} totalPages={totalPages} totalElements={totalElements} onPageChange={setPage} />
    </div>
  );
}
