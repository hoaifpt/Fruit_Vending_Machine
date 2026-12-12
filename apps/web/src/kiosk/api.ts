// Kiosk-facing API (tags Kiosk, Kiosk Orders, Kiosk Payments, Kiosk Pairing). Authenticated only by the machine-bound
// X-Kiosk-Key header — never a user JWT. The key comes from pairing (backend #78, stored on the device; see pairing.ts)
// and is never logged or rendered.
import type { KioskReportLinkV33 } from '../api/drafts/incident-refund'
import { requestWithMeta } from '../api/client.ts'
import type { ApiResult, RequestOptions } from '../api/client.ts'
import type { components } from '../api/schema'

type S = components['schemas']
export type KioskIdentity = S['KioskIdentityResponse']
export type KioskCatalog = S['KioskCatalogResponse']
// Near-expiry discount (backend #61): catalog price/originalPrice/discountPercent/discountReason, order lines
// originalUnitPrice/discountPercent/discountReason and the order's discountAmount, all in api.yaml.
export type KioskProduct = S['KioskCatalogProductResponse']
export type KioskOrderLine = S['KioskOrderItemResponse']
export type KioskOrder = S['KioskOrderResponse']
export type KioskPayment = S['KioskPaymentResponse']
/** URL of this machine's public report form (backend #74), shown as the "Báo sự cố" QR. */
export type KioskReportLink = KioskReportLinkV33

/**
 * Dev fallback key (VITE_KIOSK_API_KEY): only in a dev server (`npm run dev`, `--mode mock`), never in a production build
 * (`import.meta.env.DEV` is false there, so the minifier drops the value). Production kiosks are paired with a code.
 */
export function configuredKioskKey(): string {
  // By its full name, so Vite inlines only this value (never the whole env object); undefined outside Vite.
  try { return import.meta.env.DEV ? (import.meta.env.VITE_KIOSK_API_KEY ?? '').trim() : '' } catch { return '' }
}

// The pairing exchange itself (POST /public/kiosk-pairings, no credential) is kioskPairingApi.pair in api/resources.ts.

export interface KioskApi {
  /** Machine of the key plus credentialId, deviceLabel and issuedVia (backend #78). */
  me: (signal?: AbortSignal) => Promise<ApiResult<KioskIdentity>>
  /** GET /kiosk/orders/current: the machine's open order (PENDING_PAYMENT, PAID, DISPENSING) or `data` undefined on 204. */
  currentOrder: (signal?: AbortSignal) => Promise<ApiResult<KioskOrder | undefined>>
  /** POST /kiosk/unpair: revokes this key; every later call with it is 401. */
  unpair: () => Promise<ApiResult<unknown>>
  catalog: (signal?: AbortSignal) => Promise<ApiResult<KioskCatalog>>
  createOrder: (productId: string) => Promise<ApiResult<KioskOrder>>
  getOrder: (orderId: string, signal?: AbortSignal) => Promise<ApiResult<KioskOrder>>
  cancelOrder: (orderId: string) => Promise<ApiResult<KioskOrder>>
  createPayment: (orderId: string) => Promise<ApiResult<KioskPayment>>
  /** GET /kiosk/incident-report-link; orderCode is kept by the server only when it is an order of this machine. 409 REPORT_LINK_NOT_CONFIGURED. */
  /** Đợt 3 (ĐX-6): with `orderId` a V33 backend answers the order's own link (`kind: ORDER`); `orderCode` is the older form. */
  incidentReportLink: (orderCode?: string, signal?: AbortSignal, orderId?: string) => Promise<ApiResult<KioskReportLink>>
}

export function createKioskApi(key: string): KioskApi {
  const call = <T>(method: string, path: string, options: RequestOptions = {}) =>
    requestWithMeta<T>(method, path, { ...options, auth: false, headers: { 'X-Kiosk-Key': key } })
  const id = encodeURIComponent
  return {
    me: signal => call('GET', '/kiosk/me', { signal }),
    currentOrder: signal => call('GET', '/kiosk/orders/current', { signal, timeoutMs: 8_000 }),
    unpair: () => call('POST', '/kiosk/unpair'),
    catalog: signal => call('GET', '/kiosk/catalog', { signal }),
    // Exactly { productId }: never price, quantity or machine. Not retried automatically (the order may exist and hold a bowl).
    createOrder: productId => call('POST', '/kiosk/orders', { body: { productId } satisfies S['CreateOrderRequest'] }),
    getOrder: (orderId, signal) => call('GET', `/kiosk/orders/${id(orderId)}`, { signal, timeoutMs: 8_000 }),
    cancelOrder: orderId => call('POST', `/kiosk/orders/${id(orderId)}/cancel`),
    createPayment: orderId => call('POST', `/kiosk/orders/${id(orderId)}/payments`, { timeoutMs: 30_000 }),
    incidentReportLink: (orderCode, signal, orderId) => call('GET', '/kiosk/incident-report-link', { query: { orderCode: orderCode || undefined, orderId: orderId || undefined }, signal, timeoutMs: 8_000 }),
  }
}
