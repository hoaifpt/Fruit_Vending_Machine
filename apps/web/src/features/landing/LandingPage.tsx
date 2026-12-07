import { ArrowRight, Mail, Phone, ShieldCheck, ShoppingBag, Smartphone } from 'lucide-react';
import { Link } from 'react-router-dom';
import { Button } from '@/shared/ui/Button';
import { Card } from '@/shared/ui/Card';

const PARTNER_EMAIL = import.meta.env.VITE_PARTNERSHIP_EMAIL || 'contact@freshvend.vn';
const PARTNER_PHONE = import.meta.env.VITE_PARTNERSHIP_PHONE || '1900 0000';

export function LandingPage() {
  return (
    <div className="min-h-screen bg-[#F7F8F7] text-slate-900">
      <header className="mx-auto flex max-w-6xl items-center justify-between px-6 py-5">
        <div className="flex items-center gap-3">
          <div className="flex h-10 w-10 items-center justify-center rounded-xl bg-[#14532D] text-white font-bold">
            F
          </div>
          <span className="text-lg font-bold tracking-tight">FreshVend</span>
        </div>
        <div className="flex items-center gap-3">
          <Link to="/buy">
            <Button variant="outline">Mở Kiosk</Button>
          </Link>
          <Link to="/login">
            <Button>Đăng nhập quản trị</Button>
          </Link>
        </div>
      </header>

      <main className="mx-auto max-w-6xl px-6 py-12">
        <div className="grid grid-cols-1 lg:grid-cols-12 gap-8 items-center">
          <div className="lg:col-span-7 space-y-6">
            <span className="inline-flex items-center rounded-full bg-emerald-50 border border-emerald-200 px-3.5 py-1 text-xs font-semibold text-[#14532D]">
              Hệ thống máy bán trái cây cắt sẵn tự động
            </span>
            <h1 className="text-4xl sm:text-5xl font-extrabold tracking-tight text-slate-900 leading-tight">
              Trái cây tươi mỗi ngày, thanh toán VietQR trong vài giây
            </h1>
            <p className="text-base text-slate-600 max-w-xl">
              FreshVend kết hợp bảo quản lạnh chuẩn FEFO, thanh toán không tiền mặt qua payOS VietQR và điều hành vận
              hành thời gian thực cho đội ngũ Admin & Staff.
            </p>
            <div className="flex flex-wrap gap-3">
              <Link to="/buy">
                <Button size="lg">
                  Trải nghiệm Kiosk (/buy)
                  <ArrowRight className="h-4 w-4" />
                </Button>
              </Link>
              <Link to="/login">
                <Button size="lg" variant="outline">
                  Cổng vận hành (/admin)
                </Button>
              </Link>
            </div>
          </div>

          <div className="lg:col-span-5 grid grid-cols-1 gap-4">
            <Card variant="hero" className="p-6">
              <ShoppingBag className="h-7 w-7 text-emerald-200" />
              <h2 className="mt-3 text-lg font-bold">Kiosk cảm ứng thông minh</h2>
              <p className="mt-1 text-sm text-emerald-100/90">
                Chọn hộp, quét QR, nhận hàng tự động theo thứ tự FEFO và giảm giá hàng hết hạn trong ngày.
              </p>
            </Card>
            <div className="grid grid-cols-2 gap-4">
              <Card>
                <Smartphone className="h-6 w-6 text-[#14532D]" />
                <h3 className="mt-2 text-sm font-semibold">Staff hiện trường</h3>
                <p className="mt-1 text-xs text-slate-500">Nạp hàng, thao tác ngăn và chụp minh chứng ngay trên điện thoại.</p>
              </Card>
              <Card>
                <ShieldCheck className="h-6 w-6 text-[#14532D]" />
                <h3 className="mt-2 text-sm font-semibold">Giám sát tập trung</h3>
                <p className="mt-1 text-xs text-slate-500">Theo dõi nhiệt độ, cảnh báo, hoàn tiền và doanh thu theo thời gian thực.</p>
              </Card>
            </div>
          </div>
        </div>

        <Card className="mt-12 flex flex-wrap items-center justify-between gap-4 p-6">
          <div>
            <h3 className="text-base font-bold text-slate-900">Hợp tác đặt máy FreshVend</h3>
            <p className="text-sm text-slate-500">Liên hệ để lắp đặt tại văn phòng, trường học, bệnh viện hoặc chung cư.</p>
          </div>
          <div className="flex flex-wrap items-center gap-4 text-sm font-medium text-slate-700">
            <span className="inline-flex items-center gap-1.5">
              <Mail className="h-4 w-4 text-[#14532D]" />
              {PARTNER_EMAIL}
            </span>
            <span className="inline-flex items-center gap-1.5">
              <Phone className="h-4 w-4 text-[#14532D]" />
              {PARTNER_PHONE}
            </span>
          </div>
        </Card>
      </main>
    </div>
  );
}
