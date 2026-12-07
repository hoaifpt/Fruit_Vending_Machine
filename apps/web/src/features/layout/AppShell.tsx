import { useCallback, useEffect, useMemo, useState } from 'react';
import {
  Activity,
  AlertTriangle,
  BarChart3,
  Bell,
  Boxes,
  CalendarClock,
  ClipboardList,
  Cpu,
  CreditCard,
  FileText,
  History,
  LayoutDashboard,
  LogOut,
  Menu,
  MessageSquareWarning,
  Package,
  Percent,
  RotateCcw,
  Search,
  Shield,
  ShoppingCart,
  UserCircle2,
  Users,
  Webhook,
  X,
} from 'lucide-react';
import { Link, NavLink, Outlet, useNavigate } from 'react-router-dom';
import { useAuth } from '@/features/auth/useAuth';
import { notificationsApi } from '@/features/notifications/api';
import { usePolling } from '@/shared/hooks/usePolling';
import { Badge } from '@/shared/ui/Badge';
import { ModalDialog } from '@/shared/ui/ModalDialog';

interface NavItem {
  to: string;
  label: string;
  icon: React.ComponentType<{ className?: string }>;
  adminOnly?: boolean;
  end?: boolean;
}

const MENU_ITEMS: NavItem[] = [
  { to: '/admin', label: 'Tổng quan', icon: LayoutDashboard, end: true },
  { to: '/admin/alerts', label: 'Cảnh báo', icon: AlertTriangle },
  { to: '/admin/work-orders', label: 'Phiếu công việc', icon: ClipboardList },
  { to: '/admin/machines', label: 'Máy bán hàng', icon: Cpu },
  { to: '/admin/products', label: 'Sản phẩm', icon: Package },
  { to: '/admin/batches', label: 'Lô hàng', icon: Boxes },
  { to: '/admin/inventory', label: 'Tồn kho', icon: Activity },
  { to: '/admin/orders', label: 'Đơn hàng', icon: ShoppingCart },
  { to: '/admin/payments', label: 'Thanh toán', icon: CreditCard, adminOnly: true },
  { to: '/admin/webhook-logs', label: 'Webhook Logs', icon: Webhook, adminOnly: true },
  { to: '/admin/refunds', label: 'Hoàn tiền', icon: RotateCcw, adminOnly: true },
  { to: '/admin/customer-reports', label: 'Báo cáo sự cố', icon: MessageSquareWarning },
  { to: '/admin/reports', label: 'Báo cáo doanh thu', icon: BarChart3, adminOnly: true },
];

const GENERAL_ITEMS: NavItem[] = [
  { to: '/admin/pricing', label: 'Giảm giá hết hạn', icon: Percent },
  { to: '/admin/maintenance-plans', label: 'Lịch bảo trì', icon: CalendarClock },
  { to: '/admin/users', label: 'Người dùng', icon: Users, adminOnly: true },
  { to: '/admin/roles', label: 'Phân quyền', icon: Shield, adminOnly: true },
  { to: '/admin/audit-logs', label: 'Audit Logs', icon: History, adminOnly: true },
  { to: '/admin/notifications', label: 'Thông báo', icon: Bell },
  { to: '/admin/account', label: 'Tài khoản', icon: UserCircle2 },
];

export function AppShell() {
  const { session, isAdmin, logout } = useAuth();
  const navigate = useNavigate();
  const [unreadCount, setUnreadCount] = useState(0);
  const [mobileMenuOpen, setMobileMenuOpen] = useState(false);
  const [quickSearchOpen, setQuickSearchOpen] = useState(false);
  const [quickQuery, setQuickQuery] = useState('');

  const fetchUnread = useCallback(async () => {
    try {
      const res = await notificationsApi.unreadCount();
      setUnreadCount(res.data?.count ?? 0);
    } catch {
      // Ignore silent polling errors
    }
  }, []);

  useEffect(() => {
    void fetchUnread();
  }, [fetchUnread]);

  usePolling(fetchUnread, 30_000, Boolean(session));

  useEffect(() => {
    const onKeyDown = (e: KeyboardEvent) => {
      if ((e.metaKey || e.ctrlKey) && e.key.toLowerCase() === 'k') {
        e.preventDefault();
        setQuickSearchOpen(true);
      }
    };
    window.addEventListener('keydown', onKeyDown);
    return () => window.removeEventListener('keydown', onKeyDown);
  }, []);

  const visibleMenu = useMemo(
    () => MENU_ITEMS.filter((item) => !item.adminOnly || isAdmin),
    [isAdmin],
  );
  const visibleGeneral = useMemo(
    () => GENERAL_ITEMS.filter((item) => !item.adminOnly || isAdmin),
    [isAdmin],
  );
  const searchableItems = useMemo(
    () => [...visibleMenu, ...visibleGeneral].filter((i) => i.label.toLowerCase().includes(quickQuery.trim().toLowerCase())),
    [visibleMenu, visibleGeneral, quickQuery],
  );

  const renderNavSection = (title: string, items: NavItem[]) => (
    <div className="space-y-1">
      <p className="px-3 text-[11px] font-semibold uppercase tracking-wider text-slate-400">{title}</p>
      {items.map((item) => {
        const Icon = item.icon;
        return (
          <NavLink
            key={item.to}
            to={item.to}
            end={item.end}
            onClick={() => setMobileMenuOpen(false)}
            className={({ isActive }) =>
              `relative flex items-center gap-3 rounded-xl px-3 py-2 text-sm font-medium transition-colors ${
                isActive
                  ? 'bg-emerald-50 text-[#14532D] font-semibold before:absolute before:left-0 before:top-2 before:bottom-2 before:w-1 before:rounded-r-full before:bg-[#14532D]'
                  : 'text-slate-600 hover:bg-slate-100/80 hover:text-slate-900'
              }`
            }
          >
            <Icon className="h-4 w-4 shrink-0" />
            <span className="truncate">{item.label}</span>
            {item.to === '/admin/notifications' && unreadCount > 0 && (
              <span className="ml-auto rounded-full bg-[#14532D] px-2 py-0.5 text-[11px] font-semibold text-white">
                {unreadCount}
              </span>
            )}
          </NavLink>
        );
      })}
    </div>
  );

  return (
    <div className="min-h-screen bg-[#F7F8F7] text-slate-900 flex">
      {/* Desktop Sidebar */}
      <aside className="hidden lg:flex lg:w-64 lg:flex-col lg:fixed lg:inset-y-0 bg-white border-r border-slate-200/70">
        <div className="flex h-16 items-center gap-3 px-5 border-b border-slate-100">
          <div className="flex h-9 w-9 items-center justify-center rounded-xl bg-[#14532D] text-white font-bold">
            F
          </div>
          <div>
            <p className="text-sm font-bold text-slate-900">FreshVend</p>
            <p className="text-[11px] text-slate-500">{isAdmin ? 'Admin Console' : 'Staff Operations'}</p>
          </div>
        </div>

        <nav className="flex-1 overflow-y-auto px-3 py-4 space-y-6">
          {renderNavSection('MENU', visibleMenu)}
          {renderNavSection('GENERAL', visibleGeneral)}
        </nav>

        <div className="border-t border-slate-100 p-3">
          <button
            type="button"
            onClick={() => {
              logout();
              navigate('/login', { replace: true });
            }}
            className="flex w-full items-center gap-3 rounded-xl px-3 py-2 text-sm font-medium text-rose-600 hover:bg-rose-50 cursor-pointer"
          >
            <LogOut className="h-4 w-4" />
            Đăng xuất
          </button>
        </div>
      </aside>

      {/* Mobile Drawer */}
      {mobileMenuOpen && (
        <div className="fixed inset-0 z-50 lg:hidden flex">
          <div className="fixed inset-0 bg-slate-900/40" onClick={() => setMobileMenuOpen(false)} />
          <div className="relative z-10 flex w-72 flex-col bg-white h-full shadow-xl">
            <div className="flex h-16 items-center justify-between px-4 border-b border-slate-100">
              <span className="font-bold text-slate-900">FreshVend</span>
              <button
                type="button"
                onClick={() => setMobileMenuOpen(false)}
                className="p-2 rounded-lg text-slate-500 hover:bg-slate-100"
              >
                <X className="h-5 w-5" />
              </button>
            </div>
            <nav className="flex-1 overflow-y-auto px-3 py-4 space-y-6">
              {renderNavSection('MENU', visibleMenu)}
              {renderNavSection('GENERAL', visibleGeneral)}
            </nav>
          </div>
        </div>
      )}

      {/* Main Column */}
      <div className="flex-1 lg:pl-64 flex flex-col min-w-0">
        <header className="sticky top-0 z-30 h-16 bg-white/85 backdrop-blur border-b border-slate-200/70 px-4 lg:px-6 flex items-center justify-between gap-3">
          <div className="flex items-center gap-3">
            <button
              type="button"
              onClick={() => setMobileMenuOpen(true)}
              className="lg:hidden rounded-xl p-2 text-slate-600 hover:bg-slate-100"
              aria-label="Mở menu"
            >
              <Menu className="h-5 w-5" />
            </button>
            <button
              type="button"
              onClick={() => setQuickSearchOpen(true)}
              className="hidden sm:flex items-center gap-2 rounded-full border border-slate-200 bg-slate-50 px-3.5 py-1.5 text-xs text-slate-500 hover:bg-slate-100 cursor-pointer"
            >
              <Search className="h-3.5 w-3.5" />
              <span>Tìm nhanh màn hình...</span>
              <kbd className="ml-2 rounded bg-white px-1.5 py-0.5 text-[10px] font-semibold text-slate-400 border border-slate-200">
                Ctrl K
              </kbd>
            </button>
          </div>

          <div className="flex items-center gap-3">
            <Link
              to="/admin/notifications"
              className="relative rounded-full p-2 text-slate-600 hover:bg-slate-100"
              aria-label="Thông báo"
            >
              <Bell className="h-5 w-5" />
              {unreadCount > 0 && (
                <span className="absolute right-1 top-1 flex h-4 min-w-[16px] items-center justify-center rounded-full bg-rose-600 px-1 text-[10px] font-bold text-white">
                  {unreadCount > 99 ? '99+' : unreadCount}
                </span>
              )}
            </Link>

            <Link
              to="/admin/account"
              className="flex items-center gap-2.5 rounded-full border border-slate-200 bg-white px-3 py-1.5 hover:bg-slate-50"
            >
              <span className="hidden sm:inline text-xs font-medium text-slate-700 max-w-[160px] truncate">
                {session?.email || 'Tài khoản'}
              </span>
              <Badge tone={isAdmin ? 'green' : 'blue'}>{isAdmin ? 'ADMIN' : 'STAFF'}</Badge>
            </Link>
          </div>
        </header>

        <main className="flex-1 p-4 lg:p-6 pb-20 lg:pb-8">
          <Outlet />
        </main>

        {/* Mobile Bottom Bar for Staff field operations */}
        {!isAdmin && (
          <nav className="fixed bottom-0 inset-x-0 z-30 lg:hidden bg-white border-t border-slate-200 flex justify-around py-2">
            <NavLink
              to="/admin"
              end
              className={({ isActive }) =>
                `flex flex-col items-center gap-0.5 text-[11px] ${isActive ? 'text-[#14532D] font-semibold' : 'text-slate-500'}`
              }
            >
              <LayoutDashboard className="h-5 w-5" />
              Tổng quan
            </NavLink>
            <NavLink
              to="/admin/work-orders"
              className={({ isActive }) =>
                `flex flex-col items-center gap-0.5 text-[11px] ${isActive ? 'text-[#14532D] font-semibold' : 'text-slate-500'}`
              }
            >
              <ClipboardList className="h-5 w-5" />
              Việc của tôi
            </NavLink>
            <NavLink
              to="/admin/alerts"
              className={({ isActive }) =>
                `flex flex-col items-center gap-0.5 text-[11px] ${isActive ? 'text-[#14532D] font-semibold' : 'text-slate-500'}`
              }
            >
              <AlertTriangle className="h-5 w-5" />
              Cảnh báo
            </NavLink>
            <NavLink
              to="/admin/notifications"
              className={({ isActive }) =>
                `flex flex-col items-center gap-0.5 text-[11px] ${isActive ? 'text-[#14532D] font-semibold' : 'text-slate-500'}`
              }
            >
              <FileText className="h-5 w-5" />
              Thông báo
            </NavLink>
          </nav>
        )}
      </div>

      {/* Quick Search Modal */}
      <ModalDialog open={quickSearchOpen} onOpenChange={setQuickSearchOpen} title="Đi tới nhanh" maxWidthClass="max-w-md">
        <input
          type="text"
          autoFocus
          value={quickQuery}
          onChange={(e) => setQuickQuery(e.target.value)}
          placeholder="Nhập tên màn hình..."
          className="w-full rounded-xl border border-slate-300 px-3.5 py-2.5 text-sm focus:border-[#14532D] focus:outline-none"
        />
        <div className="mt-3 max-h-72 overflow-y-auto divide-y divide-slate-100">
          {searchableItems.map((item) => {
            const Icon = item.icon;
            return (
              <button
                key={item.to}
                type="button"
                onClick={() => {
                  setQuickSearchOpen(false);
                  setQuickQuery('');
                  navigate(item.to);
                }}
                className="flex w-full items-center gap-3 px-3 py-2.5 text-left text-sm text-slate-700 hover:bg-emerald-50/50 rounded-lg cursor-pointer"
              >
                <Icon className="h-4 w-4 text-[#14532D]" />
                <span>{item.label}</span>
              </button>
            );
          })}
        </div>
      </ModalDialog>
    </div>
  );
}
