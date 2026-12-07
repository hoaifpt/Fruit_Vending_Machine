import * as Tabs from '@radix-ui/react-tabs';
import { useCallback, useEffect, useState } from 'react';
import { KeyRound, QrCode, RefreshCw, RotateCcw, Thermometer } from 'lucide-react';
import { useParams } from 'react-router-dom';
import { toast } from 'sonner';
import { apiRequest, type PageResult } from '@/api/client';
import { getUserErrorMessage } from '@/api/errors';
import { useAuth } from '@/features/auth/useAuth';
import { formatVnDateTime } from '@/shared/lib/format';
import { Badge, statusTone } from '@/shared/ui/Badge';
import { Button } from '@/shared/ui/Button';
import { Card, CardHeader } from '@/shared/ui/Card';
import { ConfirmDialog } from '@/shared/ui/ConfirmDialog';
import { QrCodeBox } from '@/shared/ui/QrCodeBox';
import { ErrorState, LoadingState } from '@/shared/ui/StateViews';

interface MachineDetail {
  id: string;
  code: string;
  name: string;
  location?: string | null;
  status: string;
  connectivityStatus?: string;
  reportToken?: string | null;
  temperatureMin?: number | null;
  temperatureMax?: number | null;
}

interface SlotItem {
  id: string;
  slotCode: string;
  capacity: number;
  status: string;
  refillGateOpen?: boolean;
}

interface TelemetryPoint {
  id: string;
  temperature: number;
  recordedAt: string;
}

interface MachineEvent {
  id: string;
  source: string;
  eventType: string;
  details?: string;
  createdAt: string;
}

interface PairingCode {
  id: string;
  status: string;
  expiresAt: string;
  createdAt: string;
}

export function MachineDetailPage() {
  const { id = '' } = useParams();
  const { isAdmin } = useAuth();

  const [machine, setMachine] = useState<MachineDetail | null>(null);
  const [slots, setSlots] = useState<SlotItem[]>([]);
  const [telemetry, setTelemetry] = useState<TelemetryPoint[]>([]);
  const [events, setEvents] = useState<MachineEvent[]>([]);
  const [pairingCodes, setPairingCodes] = useState<PairingCode[]>([]);
  const [generatedCode, setGeneratedCode] = useState<string | null>(null);

  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [resetOpen, setResetOpen] = useState(false);
  const [rotateQrOpen, setRotateQrOpen] = useState(false);

  const load = useCallback(async () => {
    setLoading(true);
    setError(null);
    try {
      const mRes = await apiRequest<MachineDetail>(`/machines/${id}`);
      setMachine(mRes.data);

      const [slotRes, telRes, evRes, pairRes] = await Promise.all([
        apiRequest<SlotItem[]>(`/machines/${id}/slots`).catch(() => null),
        apiRequest<PageResult<TelemetryPoint>>(`/machines/${id}/telemetry`, { query: { page: 0, size: 20 } }).catch(() => null),
        apiRequest<PageResult<MachineEvent>>(`/machines/${id}/events`, { query: { page: 0, size: 20 } }).catch(() => null),
        isAdmin ? apiRequest<PairingCode[]>(`/machines/${id}/kiosk-pairing-codes`).catch(() => null) : Promise.resolve(null),
      ]);
      setSlots(slotRes?.data ?? []);
      setTelemetry(telRes?.data?.content ?? []);
      setEvents(evRes?.data?.content ?? []);
      setPairingCodes(pairRes?.data ?? []);
    } catch (err) {
      setError(getUserErrorMessage(err));
    } finally {
      setLoading(false);
    }
  }, [id, isAdmin]);

  useEffect(() => {
    void load();
  }, [load]);

  const handleStatusChange = async (status: string) => {
    if (!machine) return;
    setBusy(true);
    try {
      await apiRequest(`/machines/${machine.id}/status`, { method: 'PATCH', body: { status } });
      toast.success(`Đã chuyển trạng thái máy sang ${status}`);
      await load();
    } catch (err) {
      toast.error(getUserErrorMessage(err));
    } finally {
      setBusy(false);
    }
  };

  const handleReset = async () => {
    if (!machine) return;
    setBusy(true);
    try {
      await apiRequest(`/machines/${machine.id}/reset`, { method: 'POST' });
      toast.success('Đã gửi lệnh RESET bộ điều khiển');
      setResetOpen(false);
      await load();
    } catch (err) {
      toast.error(getUserErrorMessage(err));
    } finally {
      setBusy(false);
    }
  };

  const handleGeneratePairingCode = async () => {
    if (!machine) return;
    setBusy(true);
    try {
      const res = await apiRequest<{ code: string }>(`/machines/${machine.id}/kiosk-pairing-codes`, {
        method: 'POST',
      });
      setGeneratedCode(res.data.code);
      toast.success('Đã tạo mã ghép Kiosk (hiển thị 1 lần, hạn 10 phút)');
      await load();
    } catch (err) {
      toast.error(getUserErrorMessage(err));
    } finally {
      setBusy(false);
    }
  };

  const handleRotateReportQr = async () => {
    if (!machine) return;
    setBusy(true);
    try {
      await apiRequest(`/machines/${machine.id}/report-token/rotate`, { method: 'POST' });
      toast.success('Đã đổi mã QR báo sự cố của máy');
      setRotateQrOpen(false);
      await load();
    } catch (err) {
      toast.error(getUserErrorMessage(err));
    } finally {
      setBusy(false);
    }
  };

  if (loading) return <LoadingState />;
  if (error || !machine) return <ErrorState message={error || 'Không tìm thấy máy.'} onRetry={() => void load()} />;

  const reportUrl = machine.reportToken ? `${window.location.origin}/report/${machine.reportToken}` : '';

  return (
    <div className="space-y-6">
      <div className="flex flex-wrap items-start justify-between gap-4">
        <div>
          <div className="flex items-center gap-2">
            <span className="font-mono text-sm font-bold text-slate-500">{machine.code}</span>
            <Badge tone={statusTone(machine.status)}>{machine.status}</Badge>
            {machine.connectivityStatus && <Badge tone={statusTone(machine.connectivityStatus)}>{machine.connectivityStatus}</Badge>}
          </div>
          <h1 className="mt-1 text-2xl font-bold text-slate-900">{machine.name}</h1>
          <p className="text-sm text-slate-500">{machine.location || 'Chưa cập nhật vị trí'}</p>
        </div>

        {isAdmin && (
          <div className="flex flex-wrap gap-2">
            {machine.status !== 'ACTIVE' && (
              <Button size="sm" loading={busy} onClick={() => void handleStatusChange('ACTIVE')}>
                Kích hoạt ACTIVE
              </Button>
            )}
            {machine.status === 'ACTIVE' && (
              <Button size="sm" variant="outline" loading={busy} onClick={() => void handleStatusChange('MAINTENANCE')}>
                Chuyển MAINTENANCE
              </Button>
            )}
            <Button size="sm" variant="danger" loading={busy} onClick={() => setResetOpen(true)}>
              <RotateCcw className="h-4 w-4" />
              RESET bộ điều khiển
            </Button>
          </div>
        )}
      </div>

      <Tabs.Root defaultValue="slots" className="space-y-4">
        <Tabs.List className="flex flex-wrap gap-2 border-b border-slate-200 pb-2">
          <Tabs.Trigger
            value="slots"
            className="rounded-full px-4 py-1.5 text-sm font-medium text-slate-600 data-[state=active]:bg-[#14532D] data-[state=active]:text-white cursor-pointer"
          >
            Ngăn & Sức chứa
          </Tabs.Trigger>
          <Tabs.Trigger
            value="telemetry"
            className="rounded-full px-4 py-1.5 text-sm font-medium text-slate-600 data-[state=active]:bg-[#14532D] data-[state=active]:text-white cursor-pointer"
          >
            Nhiệt độ (°C)
          </Tabs.Trigger>
          <Tabs.Trigger
            value="events"
            className="rounded-full px-4 py-1.5 text-sm font-medium text-slate-600 data-[state=active]:bg-[#14532D] data-[state=active]:text-white cursor-pointer"
          >
            Sự kiện MQTT
          </Tabs.Trigger>
          {isAdmin && (
            <>
              <Tabs.Trigger
                value="pairing"
                className="rounded-full px-4 py-1.5 text-sm font-medium text-slate-600 data-[state=active]:bg-[#14532D] data-[state=active]:text-white cursor-pointer"
              >
                Ghép Kiosk
              </Tabs.Trigger>
              <Tabs.Trigger
                value="qr"
                className="rounded-full px-4 py-1.5 text-sm font-medium text-slate-600 data-[state=active]:bg-[#14532D] data-[state=active]:text-white cursor-pointer"
              >
                QR Báo sự cố
              </Tabs.Trigger>
            </>
          )}
        </Tabs.List>

        <Tabs.Content value="slots">
          <div className="grid grid-cols-1 md:grid-cols-2 gap-4">
            {slots.map((s) => (
              <Card key={s.id}>
                <div className="flex items-center justify-between">
                  <h3 className="text-base font-bold text-slate-900">Ngăn {s.slotCode}</h3>
                  <div className="flex gap-1.5">
                    <Badge tone={statusTone(s.status)}>{s.status}</Badge>
                    {s.refillGateOpen && <Badge tone="amber">Cổng nạp mở</Badge>}
                  </div>
                </div>
                <p className="mt-2 text-sm text-slate-600">Sức chứa tối đa: {s.capacity} hộp</p>
              </Card>
            ))}
          </div>
        </Tabs.Content>

        <Tabs.Content value="telemetry">
          <Card>
            <CardHeader
              title="Lịch sử nhiệt độ (°C)"
              subtitle={`Ngưỡng cấu hình: ${machine.temperatureMin ?? '—'}°C đến ${machine.temperatureMax ?? '—'}°C`}
              action={<Thermometer className="h-5 w-5 text-[#14532D]" />}
            />
            {telemetry.length === 0 ? (
              <p className="text-sm text-slate-500">Chưa có dữ liệu nhiệt độ.</p>
            ) : (
              <div className="divide-y divide-slate-100 text-sm">
                {telemetry.map((t) => (
                  <div key={t.id} className="flex justify-between py-2">
                    <span className="text-slate-600">{formatVnDateTime(t.recordedAt)}</span>
                    <strong className="text-slate-900">{t.temperature} °C</strong>
                  </div>
                ))}
              </div>
            )}
          </Card>
        </Tabs.Content>

        <Tabs.Content value="events">
          <Card>
            <CardHeader title="Dòng thời gian sự kiện MQTT" />
            {events.length === 0 ? (
              <p className="text-sm text-slate-500">Chưa có sự kiện nào.</p>
            ) : (
              <div className="divide-y divide-slate-100 text-xs">
                {events.map((ev) => (
                  <div key={ev.id} className="py-2.5 flex flex-wrap items-center justify-between gap-2">
                    <div className="flex items-center gap-2">
                      <Badge tone="slate">{ev.source}</Badge>
                      <span className="font-semibold text-slate-800">{ev.eventType}</span>
                    </div>
                    <span className="text-slate-400">{formatVnDateTime(ev.createdAt)}</span>
                  </div>
                ))}
              </div>
            )}
          </Card>
        </Tabs.Content>

        {isAdmin && (
          <>
            <Tabs.Content value="pairing">
              <Card className="space-y-4">
                <CardHeader
                  title="Ghép Kiosk Tablet"
                  subtitle="Mã ghép chỉ hiển thị một lần và có hiệu lực 10 phút"
                  action={
                    <Button size="sm" loading={busy} onClick={() => void handleGeneratePairingCode()}>
                      <KeyRound className="h-4 w-4" />
                      Tạo mã ghép
                    </Button>
                  }
                />
                {generatedCode && (
                  <div className="rounded-xl border border-emerald-200 bg-emerald-50 p-4 text-center">
                    <p className="text-xs text-emerald-800">Mã ghép vừa tạo (chỉ hiện 1 lần):</p>
                    <p className="mt-1 font-mono text-3xl font-extrabold tracking-widest text-[#14532D]">{generatedCode}</p>
                  </div>
                )}
                <div className="divide-y divide-slate-100 text-xs">
                  {pairingCodes.map((p) => (
                    <div key={p.id} className="flex justify-between py-2">
                      <Badge tone={statusTone(p.status)}>{p.status}</Badge>
                      <span className="text-slate-500">Hết hạn: {formatVnDateTime(p.expiresAt)}</span>
                    </div>
                  ))}
                </div>
              </Card>
            </Tabs.Content>

            <Tabs.Content value="qr">
              <Card className="flex flex-col items-center text-center space-y-4">
                <CardHeader title="Mã QR báo sự cố công khai" />
                {reportUrl ? <QrCodeBox value={reportUrl} size={220} /> : <p className="text-sm text-slate-500">Chưa có token QR.</p>}
                <Button variant="outline" size="sm" onClick={() => setRotateQrOpen(true)}>
                  <RefreshCw className="h-4 w-4" />
                  <QrCode className="h-4 w-4" />
                  Đổi mã QR sự cố
                </Button>
              </Card>
            </Tabs.Content>
          </>
        )}
      </Tabs.Root>

      <ConfirmDialog
        open={resetOpen}
        onOpenChange={setResetOpen}
        title="Xác nhận RESET bộ điều khiển"
        description="Gửi lệnh RESET để xóa trạng thái lỗi phần cứng trên ESP32. Chỉ thực hiện khi đã kiểm tra an toàn tại máy."
        confirmLabel="Gửi RESET"
        danger
        loading={busy}
        onConfirm={handleReset}
      />

      <ConfirmDialog
        open={rotateQrOpen}
        onOpenChange={setRotateQrOpen}
        title="Đổi mã QR báo sự cố?"
        description="Mã QR cũ dán trên máy sẽ hết hiệu lực ngay lập tức sau khi đổi."
        confirmLabel="Xác nhận đổi QR"
        danger
        loading={busy}
        onConfirm={handleRotateReportQr}
      />
    </div>
  );
}
