import { useCallback, useEffect, useState } from 'react';
import { Plus, Shield } from 'lucide-react';
import { toast } from 'sonner';
import { apiRequest, type PageResult } from '@/api/client';
import { getUserErrorMessage } from '@/api/errors';
import { formatVnDateTime } from '@/shared/lib/format';
import { Badge, statusTone } from '@/shared/ui/Badge';
import { Button } from '@/shared/ui/Button';
import { Card, CardHeader } from '@/shared/ui/Card';
import { ModalDialog } from '@/shared/ui/ModalDialog';
import { Pagination } from '@/shared/ui/Pagination';
import { EmptyState, ErrorState, LoadingState } from '@/shared/ui/StateViews';

interface ManagementUser {
  id: string;
  email: string;
  fullName: string;
  status: string;
  roles: string[];
}

interface RoleItem {
  id: string;
  name: string;
  permissions: string[];
}

interface PermissionItem {
  code: string;
  description?: string;
}

interface AuditLogItem {
  id: string;
  actorEmail?: string;
  action: string;
  entityType?: string;
  entityId?: string;
  createdAt: string;
}

const STAFF_ONLY_PERMISSIONS = new Set(['MAINTENANCE_COMMAND_EXECUTE', 'INVENTORY_REMOVE_EXECUTE']);

export function UsersPage() {
  const [items, setItems] = useState<ManagementUser[]>([]);
  const [page, setPage] = useState(0);
  const [totalPages, setTotalPages] = useState(0);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);

  const [createOpen, setCreateOpen] = useState(false);
  const [email, setEmail] = useState('');
  const [fullName, setFullName] = useState('');
  const [password, setPassword] = useState('');
  const [saving, setSaving] = useState(false);

  const load = useCallback(async () => {
    setLoading(true);
    setError(null);
    try {
      const res = await apiRequest<PageResult<ManagementUser>>('/users', { query: { page, size: 20 } });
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

  const handleCreateStaff = async (e: React.FormEvent) => {
    e.preventDefault();
    setSaving(true);
    try {
      await apiRequest('/users', {
        method: 'POST',
        body: { email: email.trim(), fullName: fullName.trim(), password },
      });
      toast.success('Đã tạo tài khoản STAFF mới');
      setCreateOpen(false);
      setEmail('');
      setFullName('');
      setPassword('');
      await load();
    } catch (err) {
      toast.error(getUserErrorMessage(err));
    } finally {
      setSaving(false);
    }
  };

  const toggleStatus = async (u: ManagementUser) => {
    const next = u.status === 'ACTIVE' ? 'INACTIVE' : 'ACTIVE';
    try {
      await apiRequest(`/users/${u.id}/status`, { method: 'PATCH', body: { status: next } });
      toast.success(`Đã chuyển trạng thái tài khoản sang ${next}`);
      await load();
    } catch (err) {
      toast.error(getUserErrorMessage(err));
    }
  };

  return (
    <div className="space-y-5">
      <div className="flex items-center justify-between">
        <div>
          <h1 className="text-2xl font-bold text-slate-900">Quản lý người dùng (Admin)</h1>
          <p className="text-sm text-slate-500">Tạo và quản lý tài khoản nhân viên vận hành (STAFF)</p>
        </div>
        <Button onClick={() => setCreateOpen(true)}>
          <Plus className="h-4 w-4" />
          Tạo tài khoản STAFF
        </Button>
      </div>

      {loading ? (
        <LoadingState />
      ) : error ? (
        <ErrorState message={error} onRetry={() => void load()} />
      ) : (
        <Card className="p-0 overflow-x-auto">
          <table className="w-full text-sm">
            <thead className="bg-slate-50 text-left text-xs text-slate-500">
              <tr>
                <th className="px-4 py-3">Họ tên</th>
                <th className="px-4 py-3">Email</th>
                <th className="px-4 py-3">Vai trò</th>
                <th className="px-4 py-3">Trạng thái</th>
                <th className="px-4 py-3 text-right">Thao tác</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-slate-100">
              {items.map((u) => (
                <tr key={u.id}>
                  <td className="px-4 py-3 font-medium">{u.fullName}</td>
                  <td className="px-4 py-3 text-slate-600">{u.email}</td>
                  <td className="px-4 py-3 space-x-1">
                    {u.roles?.map((r) => (
                      <Badge key={r} tone={r === 'ADMIN' || r === 'ROLE_ADMIN' ? 'green' : 'blue'}>
                        {r}
                      </Badge>
                    ))}
                  </td>
                  <td className="px-4 py-3">
                    <Badge tone={statusTone(u.status)}>{u.status}</Badge>
                  </td>
                  <td className="px-4 py-3 text-right">
                    <Button size="sm" variant="outline" onClick={() => void toggleStatus(u)}>
                      {u.status === 'ACTIVE' ? 'Khóa' : 'Mở khóa'}
                    </Button>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </Card>
      )}

      <Pagination page={page} totalPages={totalPages} onPageChange={setPage} />

      <ModalDialog open={createOpen} onOpenChange={setCreateOpen} title="Tạo tài khoản STAFF" maxWidthClass="max-w-md">
        <form onSubmit={(e) => void handleCreateStaff(e)} className="space-y-4">
          <input
            type="text"
            placeholder="Họ và tên"
            value={fullName}
            onChange={(e) => setFullName(e.target.value)}
            className="w-full rounded-xl border border-slate-300 px-3 py-2 text-sm"
          />
          <input
            type="email"
            placeholder="Email"
            value={email}
            onChange={(e) => setEmail(e.target.value)}
            className="w-full rounded-xl border border-slate-300 px-3 py-2 text-sm"
          />
          <input
            type="password"
            placeholder="Mật khẩu (tối thiểu 12 ký tự)"
            value={password}
            onChange={(e) => setPassword(e.target.value)}
            className="w-full rounded-xl border border-slate-300 px-3 py-2 text-sm"
          />
          <div className="flex justify-end gap-2">
            <Button variant="outline" onClick={() => setCreateOpen(false)}>
              Hủy
            </Button>
            <Button type="submit" loading={saving}>
              Tạo tài khoản
            </Button>
          </div>
        </form>
      </ModalDialog>
    </div>
  );
}

export function RolesPage() {
  const [roles, setRoles] = useState<RoleItem[]>([]);
  const [permissions, setPermissions] = useState<PermissionItem[]>([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [savingRoleId, setSavingRoleId] = useState<string | null>(null);

  const load = useCallback(async () => {
    setLoading(true);
    setError(null);
    try {
      const [rolesRes, permsRes] = await Promise.all([
        apiRequest<RoleItem[]>('/roles'),
        apiRequest<PermissionItem[]>('/permissions'),
      ]);
      setRoles(rolesRes.data ?? []);
      setPermissions(permsRes.data ?? []);
    } catch (err) {
      setError(getUserErrorMessage(err));
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    void load();
  }, [load]);

  const togglePermission = (roleId: string, permCode: string) => {
    setRoles((prev) =>
      prev.map((r) => {
        if (r.id !== roleId) return r;
        const has = r.permissions.includes(permCode);
        return {
          ...r,
          permissions: has ? r.permissions.filter((p) => p !== permCode) : [...r.permissions, permCode],
        };
      }),
    );
  };

  const handleSaveRole = async (role: RoleItem) => {
    setSavingRoleId(role.id);
    try {
      await apiRequest(`/roles/${role.id}/permissions`, {
        method: 'PUT',
        body: { permissions: role.permissions },
      });
      toast.success(`Đã lưu quyền cho vai trò ${role.name}`);
    } catch (err) {
      toast.error(getUserErrorMessage(err));
    } finally {
      setSavingRoleId(null);
    }
  };

  if (loading) return <LoadingState />;
  if (error) return <ErrorState message={error} onRetry={() => void load()} />;

  return (
    <div className="space-y-5">
      <div>
        <h1 className="text-2xl font-bold text-slate-900">Phân quyền vai trò (Admin)</h1>
        <p className="text-sm text-slate-500">Không cấp quyền thao tác vật lý trên ngăn cho ADMIN</p>
      </div>

      <div className="grid grid-cols-1 lg:grid-cols-2 gap-6">
        {roles.map((role) => {
          const isAdminRole = role.name === 'ADMIN' || role.name === 'ROLE_ADMIN';
          return (
            <Card key={role.id}>
              <CardHeader
                title={`Vai trò: ${role.name}`}
                action={
                  <Button size="sm" loading={savingRoleId === role.id} onClick={() => void handleSaveRole(role)}>
                    <Shield className="h-3.5 w-3.5" />
                    Lưu quyền
                  </Button>
                }
              />
              <div className="space-y-2 max-h-96 overflow-y-auto pr-1">
                {permissions.map((perm) => {
                  const disabled = isAdminRole && STAFF_ONLY_PERMISSIONS.has(perm.code);
                  return (
                    <label
                      key={perm.code}
                      className={`flex items-start gap-2.5 rounded-lg p-2 text-xs ${
                        disabled ? 'opacity-50 cursor-not-allowed' : 'hover:bg-slate-50 cursor-pointer'
                      }`}
                    >
                      <input
                        type="checkbox"
                        disabled={disabled}
                        checked={role.permissions.includes(perm.code)}
                        onChange={() => togglePermission(role.id, perm.code)}
                        className="mt-0.5 accent-[#14532D]"
                      />
                      <div>
                        <p className="font-mono font-semibold text-slate-800">{perm.code}</p>
                        {perm.description && <p className="text-slate-500">{perm.description}</p>}
                      </div>
                    </label>
                  );
                })}
              </div>
            </Card>
          );
        })}
      </div>
    </div>
  );
}

export function AuditLogsPage() {
  const [items, setItems] = useState<AuditLogItem[]>([]);
  const [page, setPage] = useState(0);
  const [totalPages, setTotalPages] = useState(0);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);

  const load = useCallback(async () => {
    setLoading(true);
    setError(null);
    try {
      const res = await apiRequest<PageResult<AuditLogItem>>('/audit-logs', { query: { page, size: 20 } });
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

  return (
    <div className="space-y-5">
      <h1 className="text-2xl font-bold text-slate-900">Nhật ký Audit Log (Admin)</h1>
      {loading ? (
        <LoadingState />
      ) : error ? (
        <ErrorState message={error} onRetry={() => void load()} />
      ) : items.length === 0 ? (
        <EmptyState title="Chưa có bản ghi audit" />
      ) : (
        <Card className="p-0 overflow-x-auto">
          <table className="w-full text-sm">
            <thead className="bg-slate-50 text-left text-xs text-slate-500">
              <tr>
                <th className="px-4 py-3">Người thực hiện</th>
                <th className="px-4 py-3">Hành động</th>
                <th className="px-4 py-3">Đối tượng</th>
                <th className="px-4 py-3">Thời gian (VN)</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-slate-100">
              {items.map((log) => (
                <tr key={log.id}>
                  <td className="px-4 py-3 text-slate-700">{log.actorEmail || 'System'}</td>
                  <td className="px-4 py-3 font-mono text-xs font-semibold">{log.action}</td>
                  <td className="px-4 py-3 text-xs text-slate-500">
                    {log.entityType || '—'} {log.entityId ? `(${log.entityId.slice(0, 8)}...)` : ''}
                  </td>
                  <td className="px-4 py-3 text-slate-600">{formatVnDateTime(log.createdAt)}</td>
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
