import { apiRequest, type PageResult } from '@/api/client';

export interface AlertItem {
  id: string;
  code?: string;
  type: string;
  severity: 'INFO' | 'WARNING' | 'CRITICAL' | string;
  status: 'OPEN' | 'ACKNOWLEDGED' | 'RESOLVED' | string;
  machineId?: string;
  machineCode?: string;
  machineName?: string;
  slotCode?: string | null;
  errorCode?: string | null;
  message: string;
  workOrderId?: string | null;
  workOrderCode?: string | null;
  createdAt: string;
  acknowledgedAt?: string | null;
  resolvedAt?: string | null;
}

export const alertsApi = {
  list: (params: { status?: string; type?: string; severity?: string; machineId?: string; page?: number; size?: number } = {}) =>
    apiRequest<PageResult<AlertItem>>('/alerts', { query: params }),

  getById: (id: string) => apiRequest<AlertItem>(`/alerts/${id}`),

  acknowledge: (id: string) => apiRequest<AlertItem>(`/alerts/${id}/acknowledge`, { method: 'POST' }),

  resolve: (id: string, note: string) =>
    apiRequest<AlertItem>(`/alerts/${id}/resolve`, {
      method: 'POST',
      body: { note },
    }),

  createWorkOrder: (alertId: string, body?: { priority?: string; assigneeId?: string | null; dueAt?: string | null }) =>
    apiRequest<{ id: string; code: string }>(`/alerts/${alertId}/work-orders`, {
      method: 'POST',
      body: body ?? {},
    }),
};
