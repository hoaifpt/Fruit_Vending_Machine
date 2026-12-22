// Pure purchase-flow rules (issue #40 §6–7). The backend decides payment state; the kiosk only maps
// GET /kiosk/orders/{id} to a screen and never marks an order paid itself.
import type { KioskOrder, KioskProduct } from './api.ts'

export const POLL_MS = 2_500
export const MAX_POLL_BACKOFF_MS = 10_000
export const CATALOG_REFRESH_MS = 45_000
export const PAID_RETURN_MS = 12_000
/** Đợt 3 (ĐX-7): with the report button on, the "lấy hàng" screen stays 2 minutes so Form 1 can be scanned there. */
export const PAID_REPORT_HOLD_MS = 120_000
export const ENDED_RETURN_MS = 10_000
/** A failed dispense stays up long enough for the customer to write down or photograph the order code. */
export const DISPENSE_FAILED_RETURN_MS = 60_000
/** Past this, a PAID/DISPENSING order gets an explanation instead of an unchanging spinner. */
export const DISPENSE_SLOW_MS = 45_000
/** Past this without COMPLETED/DISPENSE_FAILED the kiosk stops waiting and shows the order code (like a failed dispense). */
export const DISPENSE_STUCK_MS = 150_000
/** Retry interval while the machine is offline, paused or out of stock. */
export const SERVICE_RETRY_MS = 15_000
/** Countdown turns to a warning colour in the last minute. */
export const COUNTDOWN_WARN_SECONDS = 60

export type OrderView =
  | { kind: 'create-payment' }
  | { kind: 'waiting-qr' }
  | { kind: 'qr'; qrCode: string; amount: number | undefined; deadline: number | undefined }
  | { kind: 'qr-expired'; canRenew: boolean }
  /** `sending`: paid, the backend is sending the command (PAID); `dispensing`: the machine is releasing the box. */
  | { kind: 'dispensing'; phase: 'sending' | 'dispensing' }
  | { kind: 'paid' }
  | { kind: 'dispense-failed' }
  | { kind: 'cancelled' }
  | { kind: 'ended' }

// After payment the backend sends the dispense command to the machine (MQTT) and reports the outcome on the order.
const time = (value: string | undefined) => { const parsed = value ? Date.parse(value) : NaN; return Number.isFinite(parsed) ? parsed : undefined }

/** Screen for a polled order. `serverNow` is the client clock corrected by the server offset. */
export function viewForOrder(order: KioskOrder, serverNow: number): OrderView {
  const status = order.status
  if (status === 'PAID') return { kind: 'dispensing', phase: 'sending' }
  if (status === 'DISPENSING') return { kind: 'dispensing', phase: 'dispensing' }
  if (status === 'COMPLETED') return { kind: 'paid' }
  if (status === 'DISPENSE_FAILED') return { kind: 'dispense-failed' }
  // The reservation sweep also ends an unpaid order as CANCELLED: past its hold deadline it reads as expired.
  if (status === 'CANCELLED') { const deadline = time(order.expiresAt); return deadline !== undefined && deadline <= serverNow ? { kind: 'ended' } : { kind: 'cancelled' } }
  if (status !== 'PENDING_PAYMENT') return { kind: 'ended' }
  const payment = order.currentPayment
  const orderDeadline = time(order.expiresAt)
  if (!payment) return { kind: 'create-payment' }
  if (payment.status === 'PENDING') {
    if (!payment.qrCode) return { kind: 'waiting-qr' }
    return { kind: 'qr', qrCode: payment.qrCode, amount: payment.amount ?? order.totalAmount, deadline: earliest(time(payment.expiresAt), orderDeadline) }
  }
  // FAILED / EXPIRED attempt (or SUCCESS not yet reflected on the order): a new QR only while the reservation lives.
  if (payment.status === 'SUCCESS') return { kind: 'waiting-qr' }
  return { kind: 'qr-expired', canRenew: orderDeadline === undefined || orderDeadline > serverNow }
}

function earliest(a: number | undefined, b: number | undefined) {
  return a === undefined ? b : b === undefined ? a : Math.min(a, b)
}

/**
 * Whole seconds left until `deadline` on the server clock; 0 once passed. `maxSeconds` (the hold of the order) caps it,
 * so rounding up and a clock offset measured a little late never show more than the hold (600 s → `10:00`, not `10:01`).
 */
export function secondsLeft(deadline: number | undefined, serverNow: number, maxSeconds?: number): number | undefined {
  if (deadline === undefined) return undefined
  const left = Math.max(0, Math.ceil((deadline - serverNow) / 1000))
  return maxSeconds !== undefined && maxSeconds >= 0 ? Math.min(left, maxSeconds) : left
}

/** Hold of an order in whole seconds (expiresAt − createdAt, both server times), or undefined when one is missing. */
export function holdSeconds(order: Pick<KioskOrder, 'createdAt' | 'expiresAt'>): number | undefined {
  const created = time(order.createdAt), expires = time(order.expiresAt)
  return created === undefined || expires === undefined || expires < created ? undefined : Math.round((expires - created) / 1000)
}

/** Server-minus-client offset measured from the envelope timestamp at receipt time. */
export function clockOffset(serverTime: number | undefined, clientNow: number): number {
  return serverTime === undefined ? 0 : serverTime - clientNow
}

/** Poll every 2.5 s; after network failures back off exponentially up to 10 s. */
export function pollDelay(consecutiveFailures: number): number {
  return consecutiveFailures <= 0 ? POLL_MS : Math.min(MAX_POLL_BACKOFF_MS, POLL_MS * 2 ** consecutiveFailures)
}

/**
 * Delay before the next status poll. A 429 (backend #78: 120 reads per minute per key) waits its Retry-After when that is
 * longer than the back-off, so polling spreads out instead of piling requests onto the limit.
 */
export function nextPollDelay(consecutiveFailures: number, retryAfterMs?: number): number {
  const delay = pollDelay(consecutiveFailures)
  return retryAfterMs !== undefined && retryAfterMs > delay ? retryAfterMs : delay
}

/**
 * The product of a resumed order (GET /kiosk/orders/current, or the order named by a 409 KIOSK_ORDER_IN_PROGRESS): the
 * catalog card when the catalog still lists it (for its image), otherwise built from the order's own line.
 */
export function productFromOrder(order: Pick<KioskOrder, 'items' | 'totalAmount'>, catalog: readonly KioskProduct[] = []): KioskProduct {
  const line = order.items?.[0]
  const listed = line?.productId ? catalog.find(product => product.productId === line.productId) : undefined
  if (listed) return listed
  return { productId: line?.productId, sku: line?.sku, name: line?.productName ?? 'Sản phẩm', price: line?.unitPrice ?? order.totalAmount, availableQuantity: 0 }
}

/** Open order statuses GET /kiosk/orders/current can answer; anything else (or 204) means there is nothing to resume. */
export const RESUMABLE_STATUSES: readonly string[] = ['PENDING_PAYMENT', 'PAID', 'DISPENSING']
export const isResumable = (order: Pick<KioskOrder, 'status'> | undefined | null): order is KioskOrder => !!order && RESUMABLE_STATUSES.includes(order.status ?? '')

export function formatCountdown(seconds: number): string {
  return `${Math.floor(seconds / 60)}:${String(seconds % 60).padStart(2, '0')}`
}

/**
 * Money message for an order that ended without a box. The backend only records money through a SUCCESS payment
 * attempt, so anything else means nothing was charged; a SUCCESS on a cancelled/expired order is a late payment that
 * staff must refund.
 */
export function chargeOutcome(order: Pick<KioskOrder, 'currentPayment'>): 'not-charged' | 'paid-late' {
  return order.currentPayment?.status === 'SUCCESS' ? 'paid-late' : 'not-charged'
}

export type MachineState = 'unconfigured' | 'offline' | 'busy' | 'maintenance' | 'inactive' | 'paused' | 'sold-out'

/** The catalog's `reason` (BE #151) as a kiosk state: OFFLINE, MAINTENANCE or INACTIVE; null for none or an unknown one. */
export function stateOfReason(reason: string | null | undefined): MachineState | null {
  return reason === 'OFFLINE' ? 'offline' : reason === 'MAINTENANCE' ? 'maintenance' : reason === 'INACTIVE' ? 'inactive' : null
}

/**
 * Why the kiosk cannot sell right now, from GET /kiosk/me and GET /kiosk/catalog. The catalog is the live answer: its
 * `reason` (BE #151) says why it refuses; without one, the machine status (from /kiosk/me) explains the refusal.
 */
export function machineStateOf(machineStatus: string | undefined, acceptingOrders: boolean | undefined, productCount: number, reason?: string | null): MachineState | null {
  if (acceptingOrders === false) return stateOfReason(reason) ?? (machineStatus === 'MAINTENANCE' ? 'maintenance' : machineStatus === 'INACTIVE' ? 'inactive' : 'paused')
  return productCount === 0 ? 'sold-out' : null
}

/** Customer-facing explanation and next step for every state in which the kiosk cannot sell. */
export const MACHINE_STATE_COPY: Record<MachineState, { title: string; text: string; next: string }> = {
  unconfigured: {
    title: 'Máy chưa được cấu hình',
    text: 'Máy chưa được kết nối với hệ thống bán hàng nên chưa thể bán.',
    next: 'Vui lòng liên hệ nhân viên vận hành. Kỹ thuật viên: tạo mã ghép trong trang quản trị (Máy bán hàng → Ghép kiosk) rồi nhập mã trên màn hình này.',
  },
  offline: {
    title: 'Máy đang mất kết nối',
    text: 'Máy chưa liên lạc được với hệ thống nên tạm thời chưa nhận đơn. Bạn chưa bị trừ tiền.',
    next: 'Máy tự kết nối lại sau mỗi 15 giây. Vui lòng quay lại sau ít phút.',
  },
  busy: {
    title: 'Máy đang bận',
    text: 'Hệ thống đang nhận quá nhiều yêu cầu từ máy này nên tạm dừng trong giây lát. Bạn chưa bị trừ tiền.',
    next: 'Máy tự thử lại sau ít giây. Vui lòng chờ một chút.',
  },
  maintenance: {
    title: 'Máy đang bảo trì',
    text: 'Nhân viên đang kiểm tra hoặc nạp hàng cho máy nên máy tạm ngừng bán.',
    next: 'Máy sẽ mở bán lại ngay khi bảo trì xong. Vui lòng quay lại sau.',
  },
  inactive: {
    title: 'Máy tạm ngừng phục vụ',
    text: 'Máy đã được tạm ngừng hoạt động.',
    next: 'Vui lòng dùng máy khác hoặc liên hệ nhân viên vận hành.',
  },
  paused: {
    title: 'Máy tạm ngừng nhận đơn',
    text: 'Máy tạm thời chưa nhận đơn mới.',
    next: 'Máy tự kiểm tra lại sau mỗi 15 giây. Vui lòng quay lại sau ít phút.',
  },
  'sold-out': {
    title: 'Máy đã hết hàng',
    text: 'Hiện không còn hộp trái cây nào bán được trong máy.',
    next: 'Nhân viên sẽ sớm nạp thêm. Danh sách tự cập nhật khi có hàng.',
  },
}

/** Reads a positive whole number of seconds from configuration, falling back to `fallback`. */
export function configuredSeconds(raw: string | undefined, fallback: number): number {
  const value = Number(raw)
  return Number.isInteger(value) && value > 0 ? value : fallback
}

/** Image of a catalog card: the product's own `imageUrl`, else the neutral placeholder (never another product's photo). */
export function productImage(imageUrl: string | null | undefined, placeholder: string): string {
  return imageUrl?.trim() || placeholder
}
