import { LogOut, ShieldCheck, UserCircle2 } from 'lucide-react';
import { useEffect, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { formatDurationSeconds, formatVnDateTime } from '@/shared/lib/format';
import { Badge } from '@/shared/ui/Badge';
import { Button } from '@/shared/ui/Button';
import { Card, CardHeader } from '@/shared/ui/Card';
import { useAuth } from '@/features/auth/useAuth';

export function AccountPage() {
  const { session, isAdmin, isStaff, logout } = useAuth();
  const navigate = useNavigate();
  const [remainingSec, setRemainingSec] = useState(0);

  useEffect(() => {
    if (!session) return;
    const update = () => {
      setRemainingSec(Math.max(0, Math.floor((session.expiresAtMs - Date.now()) / 1000)));
    };
    update();
    const id = window.setInterval(update, 1000);
    return () => window.clearInterval(id);
  }, [session]);

  if (!session) return null;

  return (
    <div className="space-y-6">
      <div>
        <h1 className="text-2xl font-bold text-slate-900">Tài khoản của tôi</h1>
        <p className="text-sm text-slate-500">Thông tin phiên đăng nhập và phân quyền hiện tại</p>
      </div>

      <div className="grid grid-cols-1 lg:grid-cols-2 gap-6">
        <Card>
          <CardHeader title="Hồ sơ & Vai trò" subtitle="Dữ liệu được giải mã từ JWT Bearer phiên hiện tại" />
          <div className="flex items-center gap-4 mb-5">
            <div className="flex h-14 w-14 items-center justify-center rounded-2xl bg-emerald-50 text-[#14532D]">
              <UserCircle2 className="h-8 w-8" />
            </div>
            <div>
              <p className="text-base font-bold text-slate-900">{session.email || 'Người dùng hệ thống'}</p>
              <p className="text-xs text-slate-500 font-mono">ID: {session.sub || '—'}</p>
            </div>
          </div>

          <div className="flex flex-wrap gap-2 mb-4">
            {isAdmin && <Badge tone="green">ADMIN — Quản trị viên</Badge>}
            {isStaff && <Badge tone="blue">STAFF — Nhân viên vận hành</Badge>}
          </div>

          <div className="rounded-xl bg-slate-50 border border-slate-200/70 p-3.5 text-xs text-slate-600 space-y-1.5">
            <p className="font-semibold text-slate-800 flex items-center gap-1.5">
              <ShieldCheck className="h-4 w-4 text-[#14532D]" />
              Nguyên tắc phân quyền thực thi
            </p>
            <p>
              Menu hiển thị dựa theo vai trò của bạn. Mọi thao tác đều được Backend kiểm tra quyền trực tiếp theo từng
              request; nếu Admin cập nhật quyền tại mục Phân quyền, thay đổi có hiệu lực ngay lập tức.
            </p>
          </div>
        </Card>

        <Card>
          <CardHeader title="Bảo mật phiên làm việc" subtitle="Hệ thống sử dụng JWT stateless (không có refresh token)" />
          <dl className="space-y-3 text-sm">
            <div className="flex justify-between py-2 border-b border-slate-100">
              <dt className="text-slate-500">Hết hạn lúc (giờ VN)</dt>
              <dd className="font-medium text-slate-900">{formatVnDateTime(session.expiresAtMs)}</dd>
            </div>
            <div className="flex justify-between py-2 border-b border-slate-100">
              <dt className="text-slate-500">Thời gian còn lại</dt>
              <dd className="font-mono font-semibold text-[#14532D]">{formatDurationSeconds(remainingSec)}</dd>
            </div>
          </dl>

          <div className="mt-6 flex flex-wrap gap-3">
            <Button
              variant="danger"
              onClick={() => {
                logout();
                navigate('/login', { replace: true });
              }}
            >
              <LogOut className="h-4 w-4" />
              Đăng xuất ngay
            </Button>
          </div>
        </Card>
      </div>
    </div>
  );
}
