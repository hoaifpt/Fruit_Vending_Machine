import { apiRequest, type PageResult } from '@/api/client';

export interface NotificationItem {
  id: string;
  title: string;
  message: string;
  read: boolean;
  alertId?: string | null;
  workOrderId?: string | null;
  createdAt: string;
}

export const notificationsApi = {
  list: (params: { unreadOnly?: boolean; page?: number; size?: number } = {}) =>
    apiRequest<PageResult<NotificationItem>>('/notifications/me', { query: params }),

  unreadCount: () => apiRequest<{ count: number }>('/notifications/me/unread-count'),

  markRead: (id: string) => apiRequest<void>(`/notifications/${id}/read`, { method: 'POST' }),

  markAllRead: () => apiRequest<void>('/notifications/me/read-all', { method: 'POST' }),
};
