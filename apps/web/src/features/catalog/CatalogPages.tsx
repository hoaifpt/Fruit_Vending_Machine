import { useCallback, useEffect, useState } from 'react';
import { Plus } from 'lucide-react';
import { toast } from 'sonner';
import { apiRequest, type PageResult } from '@/api/client';
import { ApiError, getUserErrorMessage } from '@/api/errors';
import { useAuth } from '@/features/auth/useAuth';
import { formatVnDateTime, formatVnd } from '@/shared/lib/format';
import { Badge, statusTone } from '@/shared/ui/Badge';
import { Button } from '@/shared/ui/Button';
import { Card, CardHeader } from '@/shared/ui/Card';
import { ModalDialog } from '@/shared/ui/ModalDialog';
import { Pagination } from '@/shared/ui/Pagination';
import { EmptyState, ErrorState, LoadingState } from '@/shared/ui/StateViews';

interface ProductItem {
  id: string;
  sku: string;
  name: string;
  price: number;
  status: string;
}

interface BatchItem {
  id: string;
  batchCode: string;
  productId: string;
  productName?: string;
  quantity: number;
  producedAt: string;
  expiresAt: string;
}

interface InventoryBox {
  id: string;
  machineCode?: string;
  slotCode?: string;
  productName?: string;
  batchCode?: string;
  status: string;
  expiresAt?: string;
}

interface PricingConfig {
  enabled: boolean;
  percent: number;
  version: number;
}

export function ProductsPage() {
  const { isAdmin } = useAuth();
  const [items, setItems] = useState<ProductItem[]>([]);
  const [page, setPage] = useState(0);
  const [totalPages, setTotalPages] = useState(0);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);

  const [createOpen, setCreateOpen] = useState(false);
  const [sku, setSku] = useState('');
  const [name, setName] = useState('');
  const [price, setPrice] = useState(35000);
  const [saving, setSaving] = useState(false);

  const load = useCallback(async () => {
    setLoading(true);
    setError(null);
    try {
      const res = await apiRequest<PageResult<ProductItem>>('/products', { query: { page, size: 20 } });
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

  const handleCreate = async (e: React.FormEvent) => {
    e.preventDefault();
    setSaving(true);
    try {
      await apiRequest('/products', { method: 'POST', body: { sku: sku.trim(), name: name.trim(), price } });
      toast.success('Đã tạo sản phẩm mới');
      setCreateOpen(false);
      setSku('');
      setName('');
      await load();
    } catch (err) {
      toast.error(getUserErrorMessage(err));
    } finally {
      setSaving(false);
    }
  };

  const toggleStatus = async (p: ProductItem) => {
    const next = p.status === 'ACTIVE' ? 'INACTIVE' : 'ACTIVE';
    try {
      await apiRequest(`/products/${p.id}/status`, { method: 'PATCH', body: { status: next } });
      toast.success(`Đã chuyển sản phẩm sang ${next}`);
      await load();
    } catch (err) {
      toast.error(getUserErrorMessage(err));
    }
  };

  return (
    <div className="space-y-5">
      <div className="flex items-center justify-between">
        <div>
          <h1 className="text-2xl font-bold text-slate-900">Danh mục sản phẩm</h1>
          <p className="text-sm text-slate-500">{isAdmin ? 'Quản lý SKU, giá bán VND và trạng thái' : 'Xem danh mục sản phẩm'}</p>
        </div>
        {isAdmin && (
          <Button onClick={() => setCreateOpen(true)}>
            <Plus className="h-4 w-4" />
            Thêm sản phẩm
          </Button>
        )}
      </div>

      {loading ? (
        <LoadingState />
      ) : error ? (
        <ErrorState message={error} onRetry={() => void load()} />
      ) : items.length === 0 ? (
        <EmptyState title="Chưa có sản phẩm" />
      ) : (
        <Card className="p-0 overflow-x-auto">
          <table className="w-full text-sm">
            <thead className="bg-slate-50 text-left text-xs text-slate-500">
              <tr>
                <th className="px-4 py-3">SKU</th>
                <th className="px-4 py-3">Tên sản phẩm</th>
                <th className="px-4 py-3">Giá bán</th>
                <th className="px-4 py-3">Trạng thái</th>
                {isAdmin && <th className="px-4 py-3 text-right">Thao tác</th>}
              </tr>
            </thead>
            <tbody className="divide-y divide-slate-100">
              {items.map((p) => (
                <tr key={p.id}>
                  <td className="px-4 py-3 font-mono text-xs">{p.sku}</td>
                  <td className="px-4 py-3 font-medium text-slate-900">{p.name}</td>
                  <td className="px-4 py-3 font-semibold text-[#14532D]">{formatVnd(p.price)}</td>
                  <td className="px-4 py-3">
                    <Badge tone={statusTone(p.status)}>{p.status}</Badge>
                  </td>
                  {isAdmin && (
                    <td className="px-4 py-3 text-right">
                      <Button size="sm" variant="outline" onClick={() => void toggleStatus(p)}>
                        {p.status === 'ACTIVE' ? 'Ngừng bán' : 'Kích hoạt'}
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

      <ModalDialog open={createOpen} onOpenChange={setCreateOpen} title="Thêm sản phẩm" maxWidthClass="max-w-md">
        <form onSubmit={(e) => void handleCreate(e)} className="space-y-4">
          <input
            type="text"
            placeholder="Mã SKU"
            value={sku}
            onChange={(e) => setSku(e.target.value)}
            className="w-full rounded-xl border border-slate-300 px-3 py-2 text-sm"
          />
          <input
            type="text"
            placeholder="Tên sản phẩm"
            value={name}
            onChange={(e) => setName(e.target.value)}
            className="w-full rounded-xl border border-slate-300 px-3 py-2 text-sm"
          />
          <input
            type="number"
            min={1000}
            step={1000}
            value={price}
            onChange={(e) => setPrice(Number(e.target.value))}
            className="w-full rounded-xl border border-slate-300 px-3 py-2 text-sm"
          />
          <div className="flex justify-end gap-2">
            <Button variant="outline" onClick={() => setCreateOpen(false)}>
              Hủy
            </Button>
            <Button type="submit" loading={saving}>
              Lưu sản phẩm
            </Button>
          </div>
        </form>
      </ModalDialog>
    </div>
  );
}

export function BatchesPage() {
  const [items, setItems] = useState<BatchItem[]>([]);
  const [products, setProducts] = useState<ProductItem[]>([]);
  const [page, setPage] = useState(0);
  const [totalPages, setTotalPages] = useState(0);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);

  const [createOpen, setCreateOpen] = useState(false);
  const [productId, setProductId] = useState('');
  const [batchCode, setBatchCode] = useState('');
  const [quantity, setQuantity] = useState(10);
  const [expiresAt, setExpiresAt] = useState('');
  const [saving, setSaving] = useState(false);

  const load = useCallback(async () => {
    setLoading(true);
    setError(null);
    try {
      const res = await apiRequest<PageResult<BatchItem>>('/product-batches', { query: { page, size: 20 } });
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

  const openCreate = async () => {
    setCreateOpen(true);
    try {
      const res = await apiRequest<PageResult<ProductItem>>('/products', { query: { page: 0, size: 100 } });
      const list = res.data.content ?? [];
      setProducts(list);
      if (list.length > 0 && !productId) setProductId(list[0].id);
    } catch {
      // ignore
    }
  };

  const handleCreate = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!productId || !batchCode.trim() || !expiresAt) {
      toast.error('Vui lòng điền đủ thông tin lô hàng.');
      return;
    }
    setSaving(true);
    try {
      await apiRequest('/product-batches', {
        method: 'POST',
        body: {
          productId,
          batchCode: batchCode.trim(),
          quantity,
          manufacturedAt: new Date().toISOString(),
          expiresAt: new Date(expiresAt).toISOString(),
        },
      });
      toast.success('Đã tạo lô hàng mới');
      setCreateOpen(false);
      setBatchCode('');
      await load();
    } catch (err) {
      toast.error(getUserErrorMessage(err));
    } finally {
      setSaving(false);
    }
  };

  return (
    <div className="space-y-5">
      <div className="flex items-center justify-between">
        <div>
          <h1 className="text-2xl font-bold text-slate-900">Lô sản phẩm</h1>
          <p className="text-sm text-slate-500">Admin & Staff đều có thể tạo lô hàng bất biến để nạp vào máy</p>
        </div>
        <Button onClick={() => void openCreate()}>
          <Plus className="h-4 w-4" />
          Tạo lô mới
        </Button>
      </div>

      {loading ? (
        <LoadingState />
      ) : error ? (
        <ErrorState message={error} onRetry={() => void load()} />
      ) : items.length === 0 ? (
        <EmptyState title="Chưa có lô sản phẩm" />
      ) : (
        <Card className="p-0 overflow-x-auto">
          <table className="w-full text-sm">
            <thead className="bg-slate-50 text-left text-xs text-slate-500">
              <tr>
                <th className="px-4 py-3">Mã lô</th>
                <th className="px-4 py-3">Sản phẩm</th>
                <th className="px-4 py-3">Số lượng</th>
                <th className="px-4 py-3">Hạn sử dụng (VN)</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-slate-100">
              {items.map((b) => (
                <tr key={b.id}>
                  <td className="px-4 py-3 font-mono text-xs font-semibold">{b.batchCode}</td>
                  <td className="px-4 py-3">{b.productName || b.productId}</td>
                  <td className="px-4 py-3">{b.quantity}</td>
                  <td className="px-4 py-3 text-slate-600">{formatVnDateTime(b.expiresAt)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </Card>
      )}

      <Pagination page={page} totalPages={totalPages} onPageChange={setPage} />

      <ModalDialog open={createOpen} onOpenChange={setCreateOpen} title="Tạo lô sản phẩm" maxWidthClass="max-w-md">
        <form onSubmit={(e) => void handleCreate(e)} className="space-y-4">
          <select
            value={productId}
            onChange={(e) => setProductId(e.target.value)}
            className="w-full rounded-xl border border-slate-300 px-3 py-2 text-sm bg-white"
          >
            {products.map((p) => (
              <option key={p.id} value={p.id}>
                {p.sku} — {p.name}
              </option>
            ))}
          </select>
          <input
            type="text"
            placeholder="Mã lô (VD: LOT-20261208-01)"
            value={batchCode}
            onChange={(e) => setBatchCode(e.target.value)}
            className="w-full rounded-xl border border-slate-300 px-3 py-2 text-sm"
          />
          <input
            type="number"
            min={1}
            value={quantity}
            onChange={(e) => setQuantity(Number(e.target.value))}
            className="w-full rounded-xl border border-slate-300 px-3 py-2 text-sm"
          />
          <div>
            <label className="block text-xs font-medium text-slate-600 mb-1">Hạn sử dụng</label>
            <input
              type="datetime-local"
              value={expiresAt}
              onChange={(e) => setExpiresAt(e.target.value)}
              className="w-full rounded-xl border border-slate-300 px-3 py-2 text-sm"
            />
          </div>
          <div className="flex justify-end gap-2">
            <Button variant="outline" onClick={() => setCreateOpen(false)}>
              Hủy
            </Button>
            <Button type="submit" loading={saving}>
              Tạo lô
            </Button>
          </div>
        </form>
      </ModalDialog>
    </div>
  );
}

export function InventoryPage() {
  const [statusFilter, setStatusFilter] = useState('');
  const [items, setItems] = useState<InventoryBox[]>([]);
  const [page, setPage] = useState(0);
  const [totalPages, setTotalPages] = useState(0);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);

  const load = useCallback(async () => {
    setLoading(true);
    setError(null);
    try {
      const res = await apiRequest<PageResult<InventoryBox>>('/inventory', {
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
        <h1 className="text-2xl font-bold text-slate-900">Tồn kho từng hộp</h1>
        <p className="text-sm text-slate-500">Theo dõi trạng thái từng hộp vật lý trong hệ thống (FEFO)</p>
      </div>

      <Card className="p-4 flex gap-3">
        <select
          value={statusFilter}
          onChange={(e) => {
            setStatusFilter(e.target.value);
            setPage(0);
          }}
          className="rounded-xl border border-slate-200 px-3 py-2 text-sm bg-white"
        >
          <option value="">Tất cả trạng thái</option>
          <option value="AVAILABLE">AVAILABLE</option>
          <option value="RESERVED">RESERVED</option>
          <option value="SOLD">SOLD</option>
          <option value="EXPIRED">EXPIRED</option>
          <option value="REMOVED">REMOVED</option>
          <option value="DISPENSE_FAILED">DISPENSE_FAILED</option>
        </select>
      </Card>

      {loading ? (
        <LoadingState />
      ) : error ? (
        <ErrorState message={error} onRetry={() => void load()} />
      ) : items.length === 0 ? (
        <EmptyState title="Không có dữ liệu tồn kho" />
      ) : (
        <Card className="p-0 overflow-x-auto">
          <table className="w-full text-sm">
            <thead className="bg-slate-50 text-left text-xs text-slate-500">
              <tr>
                <th className="px-4 py-3">Máy / Ngăn</th>
                <th className="px-4 py-3">Sản phẩm</th>
                <th className="px-4 py-3">Mã lô</th>
                <th className="px-4 py-3">Trạng thái</th>
                <th className="px-4 py-3">Hết hạn (VN)</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-slate-100">
              {items.map((box) => (
                <tr key={box.id}>
                  <td className="px-4 py-3 font-medium">
                    {box.machineCode || '—'} / {box.slotCode || '—'}
                  </td>
                  <td className="px-4 py-3">{box.productName || '—'}</td>
                  <td className="px-4 py-3 font-mono text-xs">{box.batchCode || '—'}</td>
                  <td className="px-4 py-3">
                    <Badge tone={statusTone(box.status)}>{box.status}</Badge>
                  </td>
                  <td className="px-4 py-3 text-slate-600">{formatVnDateTime(box.expiresAt)}</td>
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

export function PricingPage() {
  const { isAdmin } = useAuth();
  const [config, setConfig] = useState<PricingConfig | null>(null);
  const [enabled, setEnabled] = useState(false);
  const [percent, setPercent] = useState(50);
  const [loading, setLoading] = useState(true);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const load = useCallback(async () => {
    setLoading(true);
    setError(null);
    try {
      const res = await apiRequest<PricingConfig>('/pricing/near-expiry-discount');
      setConfig(res.data);
      setEnabled(res.data.enabled);
      setPercent(res.data.percent);
    } catch (err) {
      setError(getUserErrorMessage(err));
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    void load();
  }, [load]);

  const handleSave = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!config) return;
    setSaving(true);
    try {
      await apiRequest('/pricing/near-expiry-discount', {
        method: 'PUT',
        body: { enabled, percent, version: config.version },
      });
      toast.success('Đã cập nhật cấu hình giảm giá hết hạn trong ngày');
      await load();
    } catch (err) {
      if (err instanceof ApiError && err.status === 409) {
        toast.error('Cấu hình vừa được người khác cập nhật. Đã tải lại bản mới nhất.');
        await load();
      } else {
        toast.error(getUserErrorMessage(err));
      }
    } finally {
      setSaving(false);
    }
  };

  if (loading) return <LoadingState />;
  if (error || !config) return <ErrorState message={error || 'Không tải được cấu hình.'} onRetry={() => void load()} />;

  return (
    <div className="space-y-5 max-w-xl">
      <div>
        <h1 className="text-2xl font-bold text-slate-900">Giảm giá hàng hết hạn trong ngày</h1>
        <p className="text-sm text-slate-500">Áp dụng theo ngày kinh doanh Asia/Ho_Chi_Minh; giá được chốt lúc tạo đơn</p>
      </div>

      <Card>
        <CardHeader title="Cấu hình hiện tại" subtitle={`Phiên bản khóa lạc quan (version): ${config.version}`} />
        <form onSubmit={(e) => void handleSave(e)} className="space-y-4">
          <label className="flex items-center gap-3 text-sm font-medium text-slate-800">
            <input
              type="checkbox"
              disabled={!isAdmin}
              checked={enabled}
              onChange={(e) => setEnabled(e.target.checked)}
              className="h-4 w-4 accent-[#14532D]"
            />
            Bật tự động giảm giá cho hộp hết hạn trong ngày
          </label>

          <div>
            <label className="block text-sm font-medium text-slate-700 mb-1">Phần trăm giảm (1–90%)</label>
            <input
              type="number"
              min={1}
              max={90}
              disabled={!isAdmin}
              value={percent}
              onChange={(e) => setPercent(Number(e.target.value))}
              className="w-full rounded-xl border border-slate-300 px-3 py-2 text-sm disabled:bg-slate-50"
            />
          </div>

          {isAdmin && (
            <Button type="submit" loading={saving}>
              Lưu cấu hình
            </Button>
          )}
        </form>
      </Card>
    </div>
  );
}
