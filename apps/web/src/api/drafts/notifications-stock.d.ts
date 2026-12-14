// Hand-written draft of "Đợt 2" (ĐX-8 notifications with a target page, ĐX-4 stock thresholds), as agreed with the
// backend in the "Đợt 0" API table (2026-12). Replace with the generated types once api-contract/api.yaml carries these
// fields. Until then the mock (src/api/mock/notifications.ts, src/api/mock/stock.ts) implements exactly this.
import type { components } from '../schema'

type S = components['schemas']

/** What a notification is about (V33 notifications.type). */
export type NotificationType =
  | 'ALERT' | 'LOW_STOCK' | 'CUSTOMER_REPORT' | 'REFUND_CANDIDATE'
  | 'WORK_ORDER_ASSIGNED' | 'WORK_ORDER_CHANGED' | 'WORK_ORDER_CANCELLED' | 'WORK_ORDER_DECLINED' | 'GATE_OPEN_TOO_LONG'
/** The record the target page shows (notifications.target_type / target_id). */
export type NotificationTargetType = 'ALERT' | 'WORK_ORDER' | 'CUSTOMER_REPORT' | 'PAYMENT' | 'MACHINE'

/**
 * NotificationResponse of V33: the old fields plus `type`, `targetType`, `targetId` and `actionPath`, the page of the
 * management web to open, computed by the backend for the recipient's role (the FE only navigates).
 */
export type NotificationWithTarget = S['NotificationResponse'] & {
  type?: NotificationType | null
  targetType?: NotificationTargetType | null
  targetId?: string | null
  /** e.g. "/admin/tickets?new=restock&machineId=…", "/admin/refunds?paymentId=…". */
  actionPath?: string | null
  /** Draft (BE spec 9f): machine of the target, for the "Thông báo" page. */
  machineId?: string | null
  machineCode?: string | null
}
export interface NotificationPage { content: NotificationWithTarget[]; page: number; size: number; totalElements: number; totalPages: number }
export interface NotificationQuery {
  unreadOnly?: boolean; page?: number; size?: number
  /** Draft (BE spec 9f): one type / one machine, for the "Thông báo" page. */
  type?: NotificationType; machineId?: string
  /** Draft (BE spec 9f): `createdAt,desc` (default) or `severity,desc|asc` (then newest first). */
  sort?: string
}

/** GET / PUT /inventory-settings (ADMIN): the system-wide low-stock threshold (sellable bowls ≤ it raise LOW_STOCK). */
export interface InventorySettings { defaultLowStockThreshold: number; updatedAt?: string | null; updatedBy?: { id?: string; fullName?: string | null } | null }

/** PUT /machines/{id}/slots/{slotId} of V33: two optional fields; null = use the default (threshold) / capacity (target). */
export type UpdateSlotWithStock = S['UpdateMachineSlotRequest'] & { lowStockThreshold?: number | null; refillTarget?: number | null }
/** MachineSlotResponse of V33: the two stored values (null when not set). */
export type SlotWithStock = S['MachineSlotResponse'] & { lowStockThreshold?: number | null; refillTarget?: number | null }

/** One slot of GET /machines/{id}/stock-map (one query instead of one summary call per slot). */
export interface StockMapSlot {
  slotId: string
  columnCode: string
  capacity: number
  status: S['MachineSlotResponse']['status']
  product: { id: string; name: string } | null
  counts: { available: number; reserved: number; expired: number; dispenseFailed: number }
  /** Bowls the kiosk can sell now (0 while the head is blocked, the slot or machine is not ACTIVE). */
  sellable: number
  head: { status: string; expired: boolean } | null
  lowerOpen: boolean
  upperOpen: boolean
  /** Effective threshold: the slot's, else the default of the settings. */
  lowStockThreshold: number
  /** Effective refill target: the slot's, else the capacity. */
  refillTarget: number
  /** Bowls to bring: refillTarget − bowls present, or refillTarget when the column must be emptied first; 0 = nothing. */
  suggestedQty: number
  /** FEFO batch of the same product with enough bowls, if any. */
  suggestedBatch: { id: string; batchCode: string; expiresAt: string; quantity: number } | null
}
export interface StockMap {
  machine: { id: string; code: string; name: string; status: S['MachineResponse']['status'] }
  slots: StockMapSlot[]
  asOf: string
}

/** AlertResponse.details of a LOW_STOCK alert (V33). */
export interface LowStockDetails { sellable: number; threshold: number; suggestedQty: number; productId?: string | null; batchId?: string | null; batchCode?: string | null }
export type AlertWithDetails = S['AlertResponse'] & { details?: (Partial<LowStockDetails> & Record<string, unknown>) | null }
