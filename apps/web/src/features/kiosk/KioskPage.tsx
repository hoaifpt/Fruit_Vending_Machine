import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { AlertCircle, CheckCircle2, HelpCircle, Loader2, RefreshCw, Settings, ShoppingBag, Sparkles, XCircle } from 'lucide-react';
import { toast } from 'sonner';
import { getServerClockSkewMs } from '@/api/client';
import { ApiError, getUserErrorMessage } from '@/api/errors';
import { clearKioskKey, getKioskKey, setKioskKey } from '@/api/session';
import { useRateLimitCooldown } from '@/shared/hooks/usePolling';
import { formatDurationSeconds, formatVnd } from '@/shared/lib/format';
import { Button } from '@/shared/ui/Button';
import { ModalDialog } from '@/shared/ui/ModalDialog';
import { QrCodeBox } from '@/shared/ui/QrCodeBox';
import { kioskApi, type KioskCatalogItem, type KioskMachineMe, type KioskOrder } from './api';

type KioskScreenState = 'BOOTING' | 'PAIRING' | 'CATALOG' | 'ORDER_PAYMENT' | 'DISPENSING' | 'RESULT';

const IDLE_TIMEOUT_SECONDS = Number(import.meta.env.VITE_KIOSK_PAYMENT_IDLE_SECONDS || 120);

function normalizePairingCode(raw: string): string {
  const cleaned = raw.toUpperCase().replace(/[^A-Z0-9]/g, '').slice(0, 8);
  if (cleaned.length <= 4) return cleaned;
  return `${cleaned.slice(0, 4)}-${cleaned.slice(4)}`;
}

function mapOrderToScreen(order: KioskOrder): KioskScreenState {
  if (order.status === 'PENDING_PAYMENT') return 'ORDER_PAYMENT';
  if (order.status === 'PAID' || order.status === 'DISPENSING') return 'DISPENSING';
  return 'RESULT';
}

export function KioskPage() {
  const [screen, setScreen] = useState<KioskScreenState>('BOOTING');
  const [machine, setMachine] = useState<KioskMachineMe | null>(null);
  const [catalog, setCatalog] = useState<KioskCatalogItem[]>([]);
  const [selectedProduct, setSelectedProduct] = useState<KioskCatalogItem | null>(null);
  const [activeOrder, setActiveOrder] = useState<KioskOrder | null>(null);

  // Pairing form
  const [pairingCode, setPairingCode] = useState('');
  const [deviceLabel, setDeviceLabel] = useState('Kiosk Tablet');
  const [pairingLoading, setPairingLoading] = useState(false);
  const [pairingError, setPairingError] = useState<string | null>(null);
  const { cooldownSeconds, startCooldown } = useRateLimitCooldown();

  // Order / Payment actions
  const [submittingOrder, setSubmittingOrder] = useState(false);
  const [paymentBusy, setPaymentBusy] = useState(false);
  const [paymentBannerError, setPaymentBannerError] = useState<string | null>(null);
  const [remainingSeconds, setRemainingSeconds] = useState<number>(0);

  // Incident QR Modal
  const [incidentOpen, setIncidentOpen] = useState(false);
  const [incidentUrl, setIncidentUrl] = useState<string>('');
  const [incidentLoading, setIncidentLoading] = useState(false);

  // Hidden settings / unpair gesture (5 taps on machine title)
  const tapCountRef = useRef(0);
  const tapTimerRef = useRef<number | null>(null);
  const [settingsOpen, setSettingsOpen] = useState(false);
  const [unpairing, setUnpairing] = useState(false);

  // Idle timer on payment screen
  const lastTouchRef = useRef<number>(Date.now());
  const pollErrorStreakRef = useRef(0);

  const loadCatalogAndMachine = useCallback(async () => {
    const meRes = await kioskApi.getMe();
    setMachine(meRes.data);
    const catRes = await kioskApi.getCatalog();
    setCatalog(catRes.data ?? []);
  }, []);

  const boot = useCallback(async () => {
    if (!getKioskKey()) {
      setScreen('PAIRING');
      return;
    }
    setScreen('BOOTING');
    try {
      const meRes = await kioskApi.getMe();
      setMachine(meRes.data);

      try {
        const currentRes = await kioskApi.getCurrentOrder();
        if (currentRes.data) {
          setActiveOrder(currentRes.data);
          setScreen(mapOrderToScreen(currentRes.data));
          return;
        }
      } catch (err) {
        // Older backend snapshot without /kiosk/orders/current returns 404 -> fall back to catalog
        if (!(err instanceof ApiError && err.status === 404)) {
          throw err;
        }
      }

      const catRes = await kioskApi.getCatalog();
      setCatalog(catRes.data ?? []);
      setScreen('CATALOG');
    } catch (err) {
      if (err instanceof ApiError && err.status === 401) {
        clearKioskKey();
        setScreen('PAIRING');
        return;
      }
      toast.error(getUserErrorMessage(err, { isKiosk: true }));
      setScreen('CATALOG');
    }
  }, []);

  useEffect(() => {
    void boot();
  }, [boot]);

  const handleOpenIncidentQr = async (orderCode?: string) => {
    setIncidentOpen(true);
    setIncidentLoading(true);
    try {
      const res = await kioskApi.getIncidentReportLink(orderCode);
      setIncidentUrl(res.data.url);
    } catch (err) {
      toast.error(getUserErrorMessage(err, { isKiosk: true }));
    } finally {
      setIncidentLoading(false);
    }
  };

  // Fetch QR for DISPENSE_FAILED automatically
  useEffect(() => {
    if (screen === 'RESULT' && activeOrder?.status === 'DISPENSE_FAILED') {
      void kioskApi
        .getIncidentReportLink(activeOrder.orderCode)
        .then((res) => setIncidentUrl(res.data.url))
        .catch(() => {});
    }
  }, [screen, activeOrder?.status, activeOrder?.orderCode]);

  // Auto-return to catalog after COMPLETED
  useEffect(() => {
    if (screen !== 'RESULT' || activeOrder?.status !== 'COMPLETED') return;
    const timer = window.setTimeout(() => {
      setActiveOrder(null);
      void loadCatalogAndMachine().then(() => setScreen('CATALOG')).catch(() => setScreen('CATALOG'));
    }, 8000);
    return () => window.clearTimeout(timer);
  }, [screen, activeOrder?.status, loadCatalogAndMachine]);

  // Clock-skew-adjusted countdown on ORDER_PAYMENT
  useEffect(() => {
    if (screen !== 'ORDER_PAYMENT' || !activeOrder) return;
    const updateRemaining = () => {
      const candidates = [activeOrder.expiresAt, activeOrder.currentPayment?.expiresAt]
        .filter((x): x is string => Boolean(x))
        .map((x) => Date.parse(x))
        .filter((x) => !Number.isNaN(x));
      if (candidates.length === 0) {
        setRemainingSeconds(0);
        return;
      }
      const target = Math.min(...candidates);
      const serverNow = Date.now() + getServerClockSkewMs();
      setRemainingSeconds(Math.max(0, Math.floor((target - serverNow) / 1000)));
    };
    updateRemaining();
    const id = window.setInterval(updateRemaining, 1000);
    return () => window.clearInterval(id);
  }, [screen, activeOrder]);

  const handleCancelOrder = useCallback(async () => {
    if (!activeOrder) return;
    setPaymentBusy(true);
    try {
      const res = await kioskApi.cancelOrder(activeOrder.id);
      setActiveOrder(res.data);
      setScreen(mapOrderToScreen(res.data));
    } catch (err) {
      if (err instanceof ApiError && err.status === 409) {
        // Likely transitioned to PAID; re-fetch order
        try {
          const latest = await kioskApi.getOrder(activeOrder.id);
          setActiveOrder(latest.data);
          setScreen(mapOrderToScreen(latest.data));
          return;
        } catch {
          // ignore
        }
      }
      toast.error(getUserErrorMessage(err, { isKiosk: true }));
    } finally {
      setPaymentBusy(false);
    }
  }, [activeOrder]);

  // Idle auto-cancel on ORDER_PAYMENT
  useEffect(() => {
    if (screen !== 'ORDER_PAYMENT' || !activeOrder) return;
    lastTouchRef.current = Date.now();
    const id = window.setInterval(() => {
      if (Date.now() - lastTouchRef.current >= IDLE_TIMEOUT_SECONDS * 1000) {
        void handleCancelOrder();
      }
    }, 1000);
    return () => window.clearInterval(id);
  }, [screen, activeOrder, handleCancelOrder]);

  // Order polling with backoff (2.5s -> 5s -> 10s on network error)
  useEffect(() => {
    if ((screen !== 'ORDER_PAYMENT' && screen !== 'DISPENSING') || !activeOrder) return;
    let cancelled = false;
    let timerId: number | null = null;

    const scheduleNext = (delayMs: number) => {
      if (cancelled) return;
      timerId = window.setTimeout(async () => {
        try {
          const res = await kioskApi.getOrder(activeOrder.id);
          pollErrorStreakRef.current = 0;
          if (cancelled) return;
          setActiveOrder(res.data);
          const nextScreen = mapOrderToScreen(res.data);
          if (nextScreen !== screen) {
            setScreen(nextScreen);
          } else {
            scheduleNext(2500);
          }
        } catch (err) {
          if (err instanceof ApiError && err.status === 401) {
            clearKioskKey();
            setScreen('PAIRING');
            return;
          }
          pollErrorStreakRef.current += 1;
          const backoff = pollErrorStreakRef.current >= 2 ? 10000 : 5000;
          scheduleNext(backoff);
        }
      }, delayMs);
    };

    scheduleNext(2500);
    return () => {
      cancelled = true;
      if (timerId !== null) window.clearTimeout(timerId);
    };
  }, [screen, activeOrder]);

  const handlePairSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    setPairingError(null);
    const normalized = normalizePairingCode(pairingCode);
    if (normalized.length < 9) {
      setPairingError('Vui lòng nhập đủ 8 ký tự mã ghép.');
      return;
    }
    setPairingLoading(true);
    try {
      const res = await kioskApi.pairDevice(normalized, deviceLabel.trim() || 'Kiosk Tablet');
      setKioskKey(res.data.kioskKey);
      setPairingCode('');
      await boot();
    } catch (err) {
      if (err instanceof ApiError && err.status === 429) {
        startCooldown(err.retryAfterSeconds);
        setPairingError(getUserErrorMessage(err, { isKiosk: true }));
      } else {
        setPairingError('Mã ghép không hợp lệ hoặc đã hết hạn.');
      }
    } finally {
      setPairingLoading(false);
    }
  };

  const handleCreateOrder = async () => {
    if (!selectedProduct || submittingOrder) return;
    setSubmittingOrder(true);
    setPaymentBannerError(null);
    try {
      // Never auto-retry order creation on network failure
      const orderRes = await kioskApi.createOrder(selectedProduct.productId);
      setSelectedProduct(null);
      let order = orderRes.data;
      try {
        const payRes = await kioskApi.createOrReusePayment(order.id);
        order = payRes.data;
      } catch (payErr) {
        setPaymentBannerError(getUserErrorMessage(payErr, { isKiosk: true }));
      }
      setActiveOrder(order);
      setScreen(mapOrderToScreen(order));
    } catch (err) {
      if (err instanceof ApiError && err.status === 409) {
        if (err.businessCode === 'KIOSK_ORDER_IN_PROGRESS') {
          const existing = (err.rawBody as { data?: KioskOrder } | null)?.data;
          if (existing) {
            setSelectedProduct(null);
            setActiveOrder(existing);
            setScreen(mapOrderToScreen(existing));
            return;
          }
        }
        toast.error('Sản phẩm vừa hết hàng.');
        setSelectedProduct(null);
        void loadCatalogAndMachine();
        return;
      }
      toast.error(getUserErrorMessage(err, { isKiosk: true }));
    } finally {
      setSubmittingOrder(false);
    }
  };

  const handleRegenerateQr = async () => {
    if (!activeOrder) return;
    setPaymentBusy(true);
    setPaymentBannerError(null);
    try {
      const res = await kioskApi.createOrReusePayment(activeOrder.id);
      setActiveOrder(res.data);
    } catch (err) {
      setPaymentBannerError(getUserErrorMessage(err, { isKiosk: true }));
    } finally {
      setPaymentBusy(false);
    }
  };

  const handleSecretHeaderTap = () => {
    tapCountRef.current += 1;
    if (tapTimerRef.current) window.clearTimeout(tapTimerRef.current);
    if (tapCountRef.current >= 5) {
      tapCountRef.current = 0;
      setSettingsOpen(true);
      return;
    }
    tapTimerRef.current = window.setTimeout(() => {
      tapCountRef.current = 0;
    }, 2000);
  };

  const handleUnpair = async () => {
    setUnpairing(true);
    try {
      await kioskApi.unpairDevice();
    } catch {
      // Clear local key regardless so tablet can re-pair
    } finally {
      clearKioskKey();
      setUnpairing(false);
      setSettingsOpen(false);
      setMachine(null);
      setActiveOrder(null);
      setScreen('PAIRING');
    }
  };

  const qrContent = useMemo(() => {
    return activeOrder?.currentPayment?.qrCode || activeOrder?.currentPayment?.checkoutUrl || '';
  }, [activeOrder]);

  const paymentFailedOrExpired =
    activeOrder?.currentPayment?.status === 'FAILED' || activeOrder?.currentPayment?.status === 'EXPIRED';

  return (
    <div
      className="min-h-screen w-full overflow-hidden select-none bg-[#F7F8F7] text-slate-900 flex flex-col"
      onPointerDown={() => {
        lastTouchRef.current = Date.now();
      }}
    >
      {/* Top Bar */}
      {screen !== 'PAIRING' && (
        <header className="flex items-center justify-between px-6 py-4 bg-white border-b border-slate-200/70">
          <div onClick={handleSecretHeaderTap} className="flex items-center gap-3 cursor-pointer">
            <div className="flex h-11 w-11 items-center justify-center rounded-2xl bg-[#14532D] text-white font-bold text-xl">
              F
            </div>
            <div>
              <h1 className="text-xl font-bold text-slate-900">{machine?.name || 'FreshVend Kiosk'}</h1>
              <p className="text-sm text-slate-500">{machine?.location || machine?.code || 'Trái cây cắt sẵn tự động'}</p>
            </div>
          </div>

          <Button variant="outline" size="lg" onClick={() => void handleOpenIncidentQr()}>
            <HelpCircle className="h-5 w-5 text-[#14532D]" />
            Báo sự cố
          </Button>
        </header>
      )}

      {/* Main Content */}
      <main className="flex-1 flex flex-col items-center justify-center p-6">
        {screen === 'BOOTING' && (
          <div className="flex flex-col items-center gap-4 text-center">
            <Loader2 className="h-12 w-12 animate-spin text-[#14532D]" />
            <p className="text-xl font-medium text-slate-700">Đang khởi tạo máy bán hàng...</p>
          </div>
        )}

        {screen === 'PAIRING' && (
          <div className="w-full max-w-md rounded-2xl bg-white p-8 shadow-sm border border-slate-200/70">
            <div className="flex items-center gap-3 mb-6">
              <div className="flex h-12 w-12 items-center justify-center rounded-2xl bg-[#14532D] text-white font-bold text-xl">
                F
              </div>
              <div>
                <h1 className="text-2xl font-bold text-slate-900">Kết nối máy bán hàng</h1>
                <p className="text-sm text-slate-500">Nhập mã ghép 8 ký tự do Admin cấp</p>
              </div>
            </div>

            <form onSubmit={(e) => void handlePairSubmit(e)} className="space-y-4">
              <div>
                <label className="block text-sm font-medium text-slate-700 mb-1.5">Mã ghép thiết bị</label>
                <input
                  type="text"
                  value={pairingCode}
                  onChange={(e) => setPairingCode(normalizePairingCode(e.target.value))}
                  placeholder="XXXX-XXXX"
                  className="w-full rounded-xl border border-slate-300 px-4 py-3 text-center text-2xl font-mono tracking-widest uppercase focus:border-[#14532D] focus:outline-none"
                />
              </div>
              <div>
                <label className="block text-sm font-medium text-slate-700 mb-1.5">Tên thiết bị</label>
                <input
                  type="text"
                  value={deviceLabel}
                  onChange={(e) => setDeviceLabel(e.target.value)}
                  className="w-full rounded-xl border border-slate-300 px-4 py-3 text-base focus:border-[#14532D] focus:outline-none"
                />
              </div>

              {pairingError && (
                <div className="rounded-xl bg-rose-50 border border-rose-200 p-3 text-sm text-rose-700">
                  {pairingError}
                </div>
              )}

              <Button
                type="submit"
                size="kiosk"
                className="w-full"
                loading={pairingLoading}
                disabled={cooldownSeconds > 0}
              >
                {cooldownSeconds > 0 ? `Thử lại sau ${cooldownSeconds}s` : 'Kết nối Kiosk'}
              </Button>
            </form>
          </div>
        )}

        {screen === 'CATALOG' && (
          <div className="w-full max-w-6xl">
            {machine && machine.status !== 'ACTIVE' ? (
              <div className="mx-auto max-w-xl rounded-2xl bg-white p-10 text-center shadow-sm border border-slate-200/70">
                <AlertCircle className="mx-auto h-16 w-16 text-amber-500" />
                <h2 className="mt-4 text-3xl font-bold text-slate-900">Máy tạm ngừng phục vụ</h2>
                <p className="mt-2 text-lg text-slate-600">
                  Thiết bị đang được bảo trì hoặc kiểm tra. Quý khách vui lòng quay lại sau.
                </p>
              </div>
            ) : catalog.length === 0 ? (
              <div className="mx-auto max-w-xl rounded-2xl bg-white p-10 text-center shadow-sm border border-slate-200/70">
                <ShoppingBag className="mx-auto h-16 w-16 text-slate-300" />
                <h2 className="mt-4 text-2xl font-bold text-slate-900">Hiện chưa có sản phẩm sẵn sàng</h2>
                <p className="mt-2 text-lg text-slate-500">Vui lòng kiểm tra lại sau ít phút.</p>
                <Button size="lg" variant="outline" className="mt-6" onClick={() => void loadCatalogAndMachine()}>
                  <RefreshCw className="h-5 w-5" />
                  Tải lại danh mục
                </Button>
              </div>
            ) : (
              <div className="grid grid-cols-1 md:grid-cols-2 lg:grid-cols-3 gap-6">
                {catalog.map((item) => {
                  const soldOut = item.availableQuantity <= 0;
                  const hasDiscount = Boolean(item.discountPercent && item.discountPercent > 0);
                  return (
                    <button
                      key={item.productId}
                      type="button"
                      disabled={soldOut}
                      onClick={() => setSelectedProduct(item)}
                      className={`group relative flex flex-col text-left rounded-2xl bg-white p-5 border border-slate-200/80 shadow-sm transition-all cursor-pointer ${
                        soldOut ? 'opacity-55 cursor-not-allowed' : 'hover:border-[#14532D] hover:shadow-md active:scale-[0.99]'
                      }`}
                    >
                      {hasDiscount && (
                        <span className="absolute left-7 top-7 z-10 inline-flex items-center gap-1 rounded-full bg-[#14532D] px-3 py-1 text-sm font-bold text-white shadow">
                          <Sparkles className="h-4 w-4" />-{item.discountPercent}%
                        </span>
                      )}
                      <div className="aspect-square w-full overflow-hidden rounded-xl bg-slate-100 mb-4 flex items-center justify-center">
                        {item.thumbnailUrl || item.imageUrl ? (
                          <img
                            src={item.thumbnailUrl || item.imageUrl || ''}
                            alt={item.name}
                            className="h-full w-full object-cover"
                          />
                        ) : (
                          <ShoppingBag className="h-16 w-16 text-slate-300" />
                        )}
                      </div>
                      <h3 className="text-2xl font-bold text-slate-900 line-clamp-2">{item.name}</h3>
                      {item.discountReason && hasDiscount && (
                        <p className="mt-1 text-sm font-medium text-emerald-700">{item.discountReason}</p>
                      )}
                      <div className="mt-auto pt-4 flex items-end justify-between gap-2">
                        <div>
                          {hasDiscount && item.originalPrice && (
                            <p className="text-base text-slate-400 line-through">{formatVnd(item.originalPrice)}</p>
                          )}
                          <p className="text-3xl font-extrabold text-[#14532D]">{formatVnd(item.price)}</p>
                        </div>
                        <span
                          className={`rounded-full px-3 py-1 text-sm font-semibold ${
                            soldOut ? 'bg-slate-200 text-slate-600' : 'bg-emerald-50 text-emerald-800'
                          }`}
                        >
                          {soldOut ? 'Hết hàng' : `Còn ${item.availableQuantity} hộp`}
                        </span>
                      </div>
                    </button>
                  );
                })}
              </div>
            )}
          </div>
        )}

        {screen === 'ORDER_PAYMENT' && activeOrder && (
          <div className="w-full max-w-2xl rounded-2xl bg-white p-8 shadow-sm border border-slate-200/70 text-center">
            <p className="text-base font-medium text-slate-500">Mã đơn hàng</p>
            <h2 className="text-3xl font-extrabold tracking-tight text-slate-900 mt-1">{activeOrder.orderCode}</h2>
            <p className="mt-2 text-lg text-slate-700">
              {activeOrder.productName || 'Sản phẩm đã chọn'} •{' '}
              <strong className="text-[#14532D] text-2xl">{formatVnd(activeOrder.amount)}</strong>
            </p>

            <div className="mt-6 flex flex-col items-center">
              {paymentBannerError && (
                <div className="mb-4 w-full rounded-xl bg-amber-50 border border-amber-200 p-4 text-base text-amber-800">
                  {paymentBannerError}
                </div>
              )}

              {qrContent && !paymentFailedOrExpired ? (
                <QrCodeBox value={qrContent} size={280} />
              ) : (
                <div className="flex h-[280px] w-[280px] flex-col items-center justify-center rounded-2xl border border-dashed border-slate-300 bg-slate-50 p-6">
                  <p className="text-base text-slate-600 mb-4">
                    {paymentFailedOrExpired ? 'Mã QR đã hết hạn hoặc gặp lỗi.' : 'Chưa tạo được mã QR thanh toán.'}
                  </p>
                  <Button size="kiosk" loading={paymentBusy} onClick={() => void handleRegenerateQr()}>
                    Tạo mã QR mới
                  </Button>
                </div>
              )}

              <div className="mt-5 inline-flex items-center gap-2 rounded-full bg-emerald-50 px-5 py-2 text-lg font-semibold text-[#14532D]">
                Thời gian còn lại: {formatDurationSeconds(remainingSeconds)}
              </div>
              <p className="mt-3 text-base text-slate-500">Quét mã VietQR bằng ứng dụng ngân hàng để thanh toán</p>
            </div>

            <div className="mt-8 flex justify-center gap-4">
              <Button variant="outline" size="kiosk" loading={paymentBusy} onClick={() => void handleCancelOrder()}>
                Hủy đơn
              </Button>
            </div>
          </div>
        )}

        {screen === 'DISPENSING' && activeOrder && (
          <div className="w-full max-w-lg rounded-2xl bg-white p-10 text-center shadow-sm border border-slate-200/70">
            <Loader2 className="mx-auto h-16 w-16 animate-spin text-[#14532D]" />
            <h2 className="mt-5 text-3xl font-bold text-slate-900">Đã thanh toán!</h2>
            <p className="mt-3 text-xl text-slate-600">
              Máy đang nhả hàng cho đơn <strong>{activeOrder.orderCode}</strong>. Quý khách vui lòng đợi trong giây lát...
            </p>
          </div>
        )}

        {screen === 'RESULT' && activeOrder && (
          <div className="w-full max-w-xl rounded-2xl bg-white p-10 text-center shadow-sm border border-slate-200/70">
            {activeOrder.status === 'COMPLETED' ? (
              <>
                <CheckCircle2 className="mx-auto h-20 w-20 text-emerald-600" />
                <h2 className="mt-4 text-3xl font-bold text-slate-900">Cảm ơn quý khách!</h2>
                <p className="mt-3 text-xl text-slate-600">Vui lòng nhận hộp trái cây tại khay phía dưới.</p>
                <p className="mt-2 text-base text-slate-400">Tự động quay về trang chủ sau 8 giây...</p>
                <Button
                  size="kiosk"
                  className="mt-8"
                  onClick={() => {
                    setActiveOrder(null);
                    void loadCatalogAndMachine().then(() => setScreen('CATALOG'));
                  }}
                >
                  Mua tiếp
                </Button>
              </>
            ) : activeOrder.status === 'DISPENSE_FAILED' ? (
              <>
                <AlertCircle className="mx-auto h-20 w-20 text-rose-500" />
                <h2 className="mt-4 text-3xl font-bold text-slate-900">Nhả hàng chưa thành công</h2>
                <p className="mt-2 text-lg text-slate-600">
                  Vui lòng giữ lại mã đơn dưới đây và quét mã QR để được hoàn tiền/hỗ trợ ngay:
                </p>
                <div className="mt-4 inline-block rounded-xl bg-rose-50 border border-rose-200 px-6 py-3 text-2xl font-extrabold text-rose-700">
                  {activeOrder.orderCode}
                </div>
                {incidentUrl && (
                  <div className="mt-6 flex justify-center">
                    <QrCodeBox value={incidentUrl} size={220} />
                  </div>
                )}
                <Button
                  size="kiosk"
                  variant="outline"
                  className="mt-8"
                  onClick={() => {
                    setActiveOrder(null);
                    void loadCatalogAndMachine().then(() => setScreen('CATALOG'));
                  }}
                >
                  Về màn hình chính
                </Button>
              </>
            ) : (
              <>
                <XCircle className="mx-auto h-16 w-16 text-slate-400" />
                <h2 className="mt-4 text-2xl font-bold text-slate-900">Đơn hàng đã kết thúc</h2>
                <p className="mt-2 text-lg text-slate-600">Mã đơn: {activeOrder.orderCode}</p>
                <Button
                  size="kiosk"
                  className="mt-8"
                  onClick={() => {
                    setActiveOrder(null);
                    void loadCatalogAndMachine().then(() => setScreen('CATALOG'));
                  }}
                >
                  Về danh mục
                </Button>
              </>
            )}
          </div>
        )}
      </main>

      {/* Confirm Product Modal */}
      <ModalDialog
        open={Boolean(selectedProduct)}
        onOpenChange={(open) => {
          if (!open && !submittingOrder) setSelectedProduct(null);
        }}
        title="Xác nhận chọn 1 hộp"
        maxWidthClass="max-w-md"
      >
        {selectedProduct && (
          <div className="space-y-5">
            <div className="rounded-xl bg-slate-50 p-4">
              <p className="text-xl font-bold text-slate-900">{selectedProduct.name}</p>
              <p className="mt-1 text-2xl font-extrabold text-[#14532D]">{formatVnd(selectedProduct.price)}</p>
            </div>
            <div className="flex gap-3">
              <Button
                variant="outline"
                size="kiosk"
                className="flex-1"
                disabled={submittingOrder}
                onClick={() => setSelectedProduct(null)}
              >
                Đóng
              </Button>
              <Button size="kiosk" className="flex-1" loading={submittingOrder} onClick={() => void handleCreateOrder()}>
                Thanh toán QR
              </Button>
            </div>
          </div>
        )}
      </ModalDialog>

      {/* Incident QR Modal */}
      <ModalDialog
        open={incidentOpen}
        onOpenChange={setIncidentOpen}
        title="Quét mã QR để báo sự cố"
        description="Dùng điện thoại quét mã QR bên dưới để gửi phản hồi nhanh cho nhân viên hỗ trợ."
        maxWidthClass="max-w-sm"
      >
        <div className="flex flex-col items-center py-2">
          {incidentLoading ? (
            <Loader2 className="h-10 w-10 animate-spin text-[#14532D]" />
          ) : incidentUrl ? (
            <QrCodeBox value={incidentUrl} size={240} />
          ) : (
            <p className="text-sm text-slate-500">Không tải được liên kết báo sự cố.</p>
          )}
        </div>
      </ModalDialog>

      {/* Hidden Kiosk Settings Modal */}
      <ModalDialog
        open={settingsOpen}
        onOpenChange={setSettingsOpen}
        title="Cài đặt Kiosk"
        description="Khu vực kỹ thuật dành cho quản trị viên."
        maxWidthClass="max-w-sm"
      >
        <div className="space-y-4">
          <div className="rounded-xl bg-slate-50 p-3 text-sm text-slate-700">
            <div className="flex items-center gap-2 font-medium">
              <Settings className="h-4 w-4" />
              Máy hiện tại: {machine?.code || 'Chưa xác định'}
            </div>
          </div>
          <Button variant="danger" size="lg" className="w-full" loading={unpairing} onClick={() => void handleUnpair()}>
            Gỡ ghép Kiosk khỏi máy này
          </Button>
        </div>
      </ModalDialog>
    </div>
  );
}
