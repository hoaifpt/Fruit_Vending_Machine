import { useEffect, useState } from 'react';
import { useParams, useSearchParams } from 'react-router-dom';
import { Camera, CheckCircle2, Copy, Trash2 } from 'lucide-react';
import { toast } from 'sonner';
import { ApiError, getUserErrorMessage } from '@/api/errors';
import { useRateLimitCooldown } from '@/shared/hooks/usePolling';
import { prepareImageForUpload } from '@/shared/lib/image';
import { Button } from '@/shared/ui/Button';
import { Card } from '@/shared/ui/Card';
import { ErrorState, LoadingState } from '@/shared/ui/StateViews';
import { publicReportApi, type CustomerReportType, type PublicReportFormInfo } from './api';

const REPORT_TYPE_LABELS: Record<CustomerReportType, { title: string; desc: string }> = {
  PAID_NOT_RECEIVED: {
    title: 'Đã thanh toán nhưng chưa nhận hàng',
    desc: 'Máy không nhả hộp sau khi chuyển khoản thành công',
  },
  PRODUCT_QUALITY: {
    title: 'Chất lượng sản phẩm',
    desc: 'Trái cây hư hỏng, bao bì rách hoặc bất thường',
  },
  MACHINE_FAULT: {
    title: 'Lỗi máy / Màn hình',
    desc: 'Kiosk đơ, kẹt khay hoặc lỗi phần cứng',
  },
  OTHER: {
    title: 'Vấn đề khác',
    desc: 'Góp ý hoặc sự cố ngoài các mục trên',
  },
};

export function PublicReportPage() {
  const { reportToken = '' } = useParams();
  const [searchParams] = useSearchParams();

  const [formInfo, setFormInfo] = useState<PublicReportFormInfo | null>(null);
  const [loading, setLoading] = useState(true);
  const [loadError, setLoadError] = useState<string | null>(null);

  const [type, setType] = useState<CustomerReportType>('PAID_NOT_RECEIVED');
  const [orderCode, setOrderCode] = useState(searchParams.get('order') || '');
  const [description, setDescription] = useState('');
  const [customerName, setCustomerName] = useState('');
  const [customerPhone, setCustomerPhone] = useState('');
  const [customerEmail, setCustomerEmail] = useState('');
  const [photos, setPhotos] = useState<File[]>([]);
  const [agreedToTerms, setAgreedToTerms] = useState(false);
  const [honeypot, setHoneypot] = useState('');

  const [submitting, setSubmitting] = useState(false);
  const [fieldErrors, setFieldErrors] = useState<Record<string, string>>({});
  const [submittedCode, setSubmittedCode] = useState<string | null>(null);
  const { cooldownSeconds, startCooldown } = useRateLimitCooldown();

  useEffect(() => {
    setLoading(true);
    setLoadError(null);
    publicReportApi
      .getFormInfo(reportToken)
      .then((res) => {
        setFormInfo(res.data);
        if (res.data.allowedTypes?.length) {
          setType(res.data.allowedTypes[0]);
        }
      })
      .catch((err) => {
        if (err instanceof ApiError && err.status === 404) {
          setLoadError('Mã QR báo sự cố không hợp lệ hoặc đã hết hạn.');
        } else {
          setLoadError(getUserErrorMessage(err));
        }
      })
      .finally(() => setLoading(false));
  }, [reportToken]);

  const maxPhotos = formInfo?.maxPhotos ?? 3;

  const handlePhotoChange = async (e: React.ChangeEvent<HTMLInputElement>) => {
    const files = Array.from(e.target.files ?? []);
    e.target.value = '';
    if (files.length === 0) return;

    const remaining = maxPhotos - photos.length;
    if (remaining <= 0) {
      toast.error(`Tối đa ${maxPhotos} ảnh.`);
      return;
    }

    const accepted: File[] = [];
    for (const file of files.slice(0, remaining)) {
      try {
        accepted.push(await prepareImageForUpload(file));
      } catch (err) {
        toast.error(err instanceof Error ? err.message : 'Ảnh không hợp lệ.');
      }
    }
    if (accepted.length > 0) {
      setPhotos((prev) => [...prev, ...accepted]);
    }
  };

  const handleSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    const errs: Record<string, string> = {};

    if (type === 'PAID_NOT_RECEIVED' && !orderCode.trim()) {
      errs.orderCode = 'Vui lòng nhập mã đơn hàng.';
    }
    if (type !== 'PAID_NOT_RECEIVED' && !description.trim()) {
      errs.description = 'Vui lòng mô tả chi tiết sự cố.';
    }
    if ((type === 'PAID_NOT_RECEIVED' || type === 'PRODUCT_QUALITY') && !customerPhone.trim() && !customerEmail.trim()) {
      errs.contact = 'Vui lòng cung cấp Số điện thoại hoặc Email để liên hệ hoàn tiền/hỗ trợ.';
    }
    if (!agreedToTerms) {
      errs.agreedToTerms = 'Vui lòng xác nhận đồng ý điều khoản xử lý thông tin.';
    }

    setFieldErrors(errs);
    if (Object.keys(errs).length > 0) return;

    setSubmitting(true);
    try {
      const res = await publicReportApi.submitReport(
        reportToken,
        {
          type,
          orderCode: orderCode.trim() || null,
          description: description.trim() || null,
          customerName: customerName.trim() || null,
          customerPhone: customerPhone.trim() || null,
          customerEmail: customerEmail.trim() || null,
          agreedToTerms,
          website: honeypot,
        },
        photos,
      );
      setSubmittedCode(res.data.reportCode);
    } catch (err) {
      if (err instanceof ApiError) {
        if (err.status === 429) {
          startCooldown(err.retryAfterSeconds);
        }
        if (Object.keys(err.fieldErrors).length > 0) {
          setFieldErrors(err.fieldErrors);
        }
      }
      toast.error(getUserErrorMessage(err));
    } finally {
      setSubmitting(false);
    }
  };

  return (
    <div className="min-h-screen bg-[#F7F8F7] px-4 py-6">
      <div className="mx-auto max-w-lg">
        {loading ? (
          <LoadingState message="Đang tải biểu mẫu báo sự cố..." />
        ) : loadError ? (
          <ErrorState message={loadError} />
        ) : submittedCode ? (
          <Card className="p-8 text-center">
            <CheckCircle2 className="mx-auto h-14 w-14 text-emerald-600" />
            <h1 className="mt-4 text-xl font-bold text-slate-900">Đã tiếp nhận báo cáo sự cố</h1>
            <p className="mt-2 text-sm text-slate-600">
              Cảm ơn bạn đã thông báo. Bộ phận vận hành sẽ kiểm tra và liên hệ lại sớm nhất.
            </p>
            <div className="mt-5 flex items-center justify-center gap-2 rounded-xl bg-emerald-50 border border-emerald-200 px-4 py-3">
              <span className="text-lg font-extrabold tracking-wide text-[#14532D]">{submittedCode}</span>
              <button
                type="button"
                onClick={() => {
                  void navigator.clipboard?.writeText(submittedCode);
                  toast.success('Đã sao chép mã báo cáo');
                }}
                className="rounded-lg p-1.5 text-emerald-800 hover:bg-emerald-100 cursor-pointer"
                aria-label="Sao chép mã báo cáo"
              >
                <Copy className="h-4 w-4" />
              </button>
            </div>
          </Card>
        ) : (
          <Card className="p-6">
            <div className="mb-5">
              <span className="inline-block rounded-full bg-emerald-50 px-3 py-1 text-xs font-semibold text-[#14532D]">
                FreshVend Hỗ trợ khách hàng
              </span>
              <h1 className="mt-2 text-xl font-bold text-slate-900">Báo cáo sự cố</h1>
              <p className="text-sm text-slate-500">Máy: {formInfo?.machineName}</p>
            </div>

            <form onSubmit={(e) => void handleSubmit(e)} className="space-y-4">
              {/* Honeypot */}
              <input
                type="text"
                tabIndex={-1}
                autoComplete="off"
                aria-hidden="true"
                value={honeypot}
                onChange={(e) => setHoneypot(e.target.value)}
                className="hidden"
                name="website"
              />

              <div>
                <label className="block text-sm font-medium text-slate-800 mb-2">Loại sự cố</label>
                <div className="space-y-2">
                  {(formInfo?.allowedTypes ?? (Object.keys(REPORT_TYPE_LABELS) as CustomerReportType[])).map((item) => (
                    <label
                      key={item}
                      className={`flex items-start gap-3 rounded-xl border p-3 cursor-pointer ${
                        type === item ? 'border-[#14532D] bg-emerald-50/50' : 'border-slate-200'
                      }`}
                    >
                      <input
                        type="radio"
                        name="reportType"
                        checked={type === item}
                        onChange={() => setType(item)}
                        className="mt-1 accent-[#14532D]"
                      />
                      <div>
                        <p className="text-sm font-semibold text-slate-900">{REPORT_TYPE_LABELS[item].title}</p>
                        <p className="text-xs text-slate-500">{REPORT_TYPE_LABELS[item].desc}</p>
                      </div>
                    </label>
                  ))}
                </div>
              </div>

              <div>
                <label className="block text-sm font-medium text-slate-800 mb-1">
                  Mã đơn hàng {type === 'PAID_NOT_RECEIVED' && <span className="text-rose-600">*</span>}
                </label>
                <input
                  type="text"
                  value={orderCode}
                  onChange={(e) => setOrderCode(e.target.value)}
                  placeholder="Ví dụ: ORD-20261208-0001"
                  className="w-full rounded-xl border border-slate-300 px-3.5 py-2.5 text-sm focus:border-[#14532D] focus:outline-none"
                />
                {fieldErrors.orderCode && <p className="mt-1 text-xs text-rose-600">{fieldErrors.orderCode}</p>}
              </div>

              <div>
                <label className="block text-sm font-medium text-slate-800 mb-1">
                  Mô tả chi tiết {type !== 'PAID_NOT_RECEIVED' && <span className="text-rose-600">*</span>}
                </label>
                <textarea
                  rows={3}
                  value={description}
                  onChange={(e) => setDescription(e.target.value)}
                  placeholder="Mô tả tình trạng bạn gặp phải..."
                  className="w-full rounded-xl border border-slate-300 px-3.5 py-2.5 text-sm focus:border-[#14532D] focus:outline-none"
                />
                {fieldErrors.description && <p className="mt-1 text-xs text-rose-600">{fieldErrors.description}</p>}
              </div>

              <div className="grid grid-cols-1 sm:grid-cols-2 gap-3">
                <div>
                  <label className="block text-sm font-medium text-slate-800 mb-1">Họ và tên</label>
                  <input
                    type="text"
                    value={customerName}
                    onChange={(e) => setCustomerName(e.target.value)}
                    className="w-full rounded-xl border border-slate-300 px-3.5 py-2.5 text-sm focus:border-[#14532D] focus:outline-none"
                  />
                </div>
                <div>
                  <label className="block text-sm font-medium text-slate-800 mb-1">Số điện thoại</label>
                  <input
                    type="tel"
                    value={customerPhone}
                    onChange={(e) => setCustomerPhone(e.target.value)}
                    className="w-full rounded-xl border border-slate-300 px-3.5 py-2.5 text-sm focus:border-[#14532D] focus:outline-none"
                  />
                </div>
              </div>

              <div>
                <label className="block text-sm font-medium text-slate-800 mb-1">Email</label>
                <input
                  type="email"
                  value={customerEmail}
                  onChange={(e) => setCustomerEmail(e.target.value)}
                  className="w-full rounded-xl border border-slate-300 px-3.5 py-2.5 text-sm focus:border-[#14532D] focus:outline-none"
                />
                {fieldErrors.contact && <p className="mt-1 text-xs text-rose-600">{fieldErrors.contact}</p>}
              </div>

              <div>
                <label className="block text-sm font-medium text-slate-800 mb-1">
                  Hình ảnh minh chứng ({photos.length}/{maxPhotos})
                </label>
                <label className="inline-flex items-center gap-2 rounded-xl border border-dashed border-slate-300 px-4 py-2.5 text-sm text-slate-700 hover:bg-slate-50 cursor-pointer">
                  <Camera className="h-4 w-4 text-[#14532D]" />
                  Chụp hoặc chọn ảnh (tối đa 10 MB/ảnh)
                  <input
                    type="file"
                    accept="image/*"
                    capture="environment"
                    multiple
                    onChange={(e) => void handlePhotoChange(e)}
                    className="hidden"
                  />
                </label>
                {photos.length > 0 && (
                  <div className="mt-2 flex flex-wrap gap-2">
                    {photos.map((file, idx) => (
                      <div
                        key={`${file.name}-${idx}`}
                        className="flex items-center gap-1.5 rounded-lg border border-slate-200 bg-slate-50 px-2.5 py-1 text-xs"
                      >
                        <span className="max-w-[140px] truncate">{file.name}</span>
                        <button
                          type="button"
                          onClick={() => setPhotos((prev) => prev.filter((_, i) => i !== idx))}
                          className="text-rose-600 hover:text-rose-800 cursor-pointer"
                        >
                          <Trash2 className="h-3.5 w-3.5" />
                        </button>
                      </div>
                    ))}
                  </div>
                )}
              </div>

              <div>
                <label className="flex items-start gap-2.5 text-xs text-slate-600 cursor-pointer">
                  <input
                    type="checkbox"
                    checked={agreedToTerms}
                    onChange={(e) => setAgreedToTerms(e.target.checked)}
                    className="mt-0.5 accent-[#14532D]"
                  />
                  <span>
                    Tôi đồng ý cung cấp thông tin trên để FreshVend xác minh đơn hàng và liên hệ xử lý/hoàn tiền.
                  </span>
                </label>
                {fieldErrors.agreedToTerms && (
                  <p className="mt-1 text-xs text-rose-600">{fieldErrors.agreedToTerms}</p>
                )}
              </div>

              <Button
                type="submit"
                size="lg"
                className="w-full"
                loading={submitting}
                disabled={cooldownSeconds > 0}
              >
                {cooldownSeconds > 0 ? `Thử lại sau ${cooldownSeconds}s` : 'Gửi báo cáo sự cố'}
              </Button>
            </form>
          </Card>
        )}
      </div>
    </div>
  );
}
