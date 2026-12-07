import { apiRequest } from '@/api/client';
import { ApiError } from '@/api/errors';

export interface DashboardOverview {
  todayOrdersCount?: number;
  todayCompletedOrdersCount?: number;
  todayNetRevenue?: number;
  todayNetSales?: number;
  machinesTotal?: number;
  machinesOnline?: number;
  machinesMaintenance?: number;
  machinesOffline?: number;
  openAlertsCount?: number;
  criticalAlertsCount?: number;
  openWorkOrdersCount?: number;
  overdueWorkOrdersCount?: number;
  myActiveWorkOrdersCount?: number;
  lowStockSlotsCount?: number;
  expiringTodayBowlsCount?: number;
  pendingRefundsCount?: number;
}

export const dashboardApi = {
  getOverview: async (): Promise<{ data: DashboardOverview; fallbackUsed: boolean }> => {
    try {
      const res = await apiRequest<DashboardOverview>('/dashboard/overview');
      return { data: res.data ?? {}, fallbackUsed: false };
    } catch (err) {
      // Fallback for backend snapshots before /dashboard/overview is merged
      if (err instanceof ApiError && err.status === 404) {
        const [machinesRes, alertsRes] = await Promise.all([
          apiRequest<{ content: Array<{ status: string; connectivityStatus?: string }> }>('/machines', {
            query: { page: 0, size: 100 },
          }).catch(() => null),
          apiRequest<{ content: Array<{ severity: string; status: string }> }>('/alerts', {
            query: { page: 0, size: 100 },
          }).catch(() => null),
        ]);

        const machines = machinesRes?.data?.content ?? [];
        const alerts = alertsRes?.data?.content ?? [];
        return {
          fallbackUsed: true,
          data: {
            machinesTotal: machines.length,
            machinesOnline: machines.filter((m) => m.connectivityStatus === 'ONLINE').length,
            machinesMaintenance: machines.filter((m) => m.status === 'MAINTENANCE').length,
            machinesOffline: machines.filter((m) => m.connectivityStatus === 'OFFLINE').length,
            openAlertsCount: alerts.filter((a) => a.status !== 'RESOLVED').length,
            criticalAlertsCount: alerts.filter((a) => a.severity === 'CRITICAL' && a.status !== 'RESOLVED').length,
          },
        };
      }
      throw err;
    }
  },
};
