import { apiRequest } from '@/api/client';

export interface KioskMachineMe {
  machineId: string;
  code: string;
  name: string;
  location?: string | null;
  status: 'ACTIVE' | 'MAINTENANCE' | 'INACTIVE' | string;
}

export interface KioskCatalogItem {
  productId: string;
  name: string;
  sku?: string;
  description?: string | null;
  price: number;
  originalPrice?: number | null;
  discountPercent?: number | null;
  discountReason?: string | null;
  availableQuantity: number;
  imageUrl?: string | null;
  thumbnailUrl?: string | null;
}

export interface KioskPaymentAttempt {
  id: string;
  status: 'PENDING' | 'SUCCESS' | 'FAILED' | 'EXPIRED' | 'REFUNDED' | string;
  amount: number;
  qrCode?: string | null;
  checkoutUrl?: string | null;
  expiresAt?: string | null;
}

export interface KioskOrder {
  id: string;
  orderCode: string;
  status:
    | 'PENDING_PAYMENT'
    | 'PAID'
    | 'DISPENSING'
    | 'COMPLETED'
    | 'CANCELLED'
    | 'PAYMENT_FAILED'
    | 'DISPENSE_FAILED'
    | 'REFUNDED'
    | string;
  productId?: string;
  productName?: string;
  amount: number;
  expiresAt?: string | null;
  currentPayment?: KioskPaymentAttempt | null;
}

export interface IncidentReportLink {
  url: string;
  reportToken?: string;
}

export const kioskApi = {
  getMe: () => apiRequest<KioskMachineMe>('/kiosk/me', { auth: 'kiosk' }),

  getCurrentOrder: () => apiRequest<KioskOrder | undefined>('/kiosk/orders/current', { auth: 'kiosk' }),

  getCatalog: () => apiRequest<KioskCatalogItem[]>('/kiosk/catalog', { auth: 'kiosk' }),

  createOrder: (productId: string) =>
    apiRequest<KioskOrder>('/kiosk/orders', {
      auth: 'kiosk',
      method: 'POST',
      body: { productId },
    }),

  getOrder: (orderId: string) => apiRequest<KioskOrder>(`/kiosk/orders/${orderId}`, { auth: 'kiosk' }),

  cancelOrder: (orderId: string) =>
    apiRequest<KioskOrder>(`/kiosk/orders/${orderId}/cancel`, {
      auth: 'kiosk',
      method: 'POST',
    }),

  createOrReusePayment: (orderId: string) =>
    apiRequest<KioskOrder>(`/kiosk/orders/${orderId}/payments`, {
      auth: 'kiosk',
      method: 'POST',
    }),

  getIncidentReportLink: (orderCode?: string) =>
    apiRequest<IncidentReportLink>('/kiosk/incident-report-link', {
      auth: 'kiosk',
      query: orderCode ? { orderCode } : undefined,
    }),

  pairDevice: (code: string, deviceLabel: string) =>
    apiRequest<{ kioskKey: string }>('/public/kiosk-pairings', {
      auth: 'public',
      method: 'POST',
      body: { code, deviceLabel },
    }),

  unpairDevice: () =>
    apiRequest<void>('/kiosk/unpair', {
      auth: 'kiosk',
      method: 'POST',
    }),
};
