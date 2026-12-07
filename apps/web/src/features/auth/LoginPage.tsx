import { useState } from 'react';
import { Navigate, useLocation, useNavigate } from 'react-router-dom';
import { Lock, Mail } from 'lucide-react';
import { toast } from 'sonner';
import { apiRequest } from '@/api/client';
import { getUserErrorMessage } from '@/api/errors';
import { setAuthSession } from '@/api/session';
import { Button } from '@/shared/ui/Button';
import { Card } from '@/shared/ui/Card';
import { useAuth } from './useAuth';

interface LoginResponse {
  accessToken: string;
  tokenType: string;
  expiresIn: number;
}

export function LoginPage() {
  const { session } = useAuth();
  const navigate = useNavigate();
  const location = useLocation();
  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [loading, setLoading] = useState(false);

  if (session) {
    return <Navigate to="/admin" replace />;
  }

  const from = (location.state as { from?: string } | null)?.from || '/admin';

  const handleSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!email.trim() || !password) {
      toast.error('Vui lòng nhập đầy đủ email và mật khẩu.');
      return;
    }
    setLoading(true);
    try {
      const res = await apiRequest<LoginResponse>('/auth/login', {
        auth: 'public',
        method: 'POST',
        body: { email: email.trim(), password },
      });
      setAuthSession(res.data.accessToken, res.data.tokenType, res.data.expiresIn);
      toast.success('Đăng nhập thành công');
      navigate(from, { replace: true });
    } catch (err) {
      toast.error(getUserErrorMessage(err, { fallback: 'Email hoặc mật khẩu không đúng.' }));
    } finally {
      setLoading(false);
    }
  };

  return (
    <div className="min-h-screen bg-[#F7F8F7] flex items-center justify-center p-4">
      <Card className="w-full max-w-md p-8">
        <div className="flex items-center gap-3 mb-6">
          <div className="flex h-11 w-11 items-center justify-center rounded-2xl bg-[#14532D] text-white font-bold text-lg">
            F
          </div>
          <div>
            <h1 className="text-xl font-bold text-slate-900">FreshVend Console</h1>
            <p className="text-xs text-slate-500">Đăng nhập dành cho Quản trị viên & Nhân viên</p>
          </div>
        </div>

        <form onSubmit={(e) => void handleSubmit(e)} className="space-y-4">
          <div>
            <label className="block text-sm font-medium text-slate-700 mb-1.5">Email</label>
            <div className="relative">
              <Mail className="absolute left-3.5 top-1/2 -translate-y-1/2 h-4 w-4 text-slate-400" />
              <input
                type="email"
                autoComplete="email"
                value={email}
                onChange={(e) => setEmail(e.target.value)}
                placeholder="name@freshvend.vn"
                className="w-full rounded-xl border border-slate-300 pl-10 pr-4 py-2.5 text-sm focus:border-[#14532D] focus:outline-none"
              />
            </div>
          </div>

          <div>
            <label className="block text-sm font-medium text-slate-700 mb-1.5">Mật khẩu</label>
            <div className="relative">
              <Lock className="absolute left-3.5 top-1/2 -translate-y-1/2 h-4 w-4 text-slate-400" />
              <input
                type="password"
                autoComplete="current-password"
                value={password}
                onChange={(e) => setPassword(e.target.value)}
                placeholder="••••••••••••"
                className="w-full rounded-xl border border-slate-300 pl-10 pr-4 py-2.5 text-sm focus:border-[#14532D] focus:outline-none"
              />
            </div>
          </div>

          <Button type="submit" size="lg" className="w-full" loading={loading}>
            Đăng nhập
          </Button>
        </form>
      </Card>
    </div>
  );
}
