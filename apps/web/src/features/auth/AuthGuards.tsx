import { ShieldAlert } from 'lucide-react';
import type { ReactNode } from 'react';
import { Link, Navigate, useLocation } from 'react-router-dom';
import type { UserRole } from '@/api/session';
import { Button } from '@/shared/ui/Button';
import { Card } from '@/shared/ui/Card';
import { useAuth } from './useAuth';

export function RequireAuth({ children }: { children: ReactNode }) {
  const { session } = useAuth();
  const location = useLocation();

  if (!session) {
    return <Navigate to="/login" state={{ from: location.pathname }} replace />;
  }
  return <>{children}</>;
}

export function RequireRole({ roles, children }: { roles: UserRole[]; children: ReactNode }) {
  const { session } = useAuth();

  if (!session) {
    return <Navigate to="/login" replace />;
  }

  const allowed = roles.some((role) => session.roles.includes(role));
  if (!allowed) {
    return (
      <div className="mx-auto max-w-lg py-12">
        <Card className="p-8 text-center">
          <ShieldAlert className="mx-auto h-12 w-12 text-amber-500" />
          <h2 className="mt-4 text-lg font-bold text-slate-900">Không có quyền truy cập</h2>
          <p className="mt-1.5 text-sm text-slate-600">
            Tài khoản hiện tại không có quyền mở trang này. Nếu cần thay đổi phân quyền, vui lòng liên hệ Quản trị viên.
          </p>
          <div className="mt-6 flex justify-center gap-3">
            <Link to="/admin/work-orders">
              <Button>Về Phiếu công việc</Button>
            </Link>
            <Link to="/admin">
              <Button variant="outline">Về Tổng quan</Button>
            </Link>
          </div>
        </Card>
      </div>
    );
  }

  return <>{children}</>;
}
