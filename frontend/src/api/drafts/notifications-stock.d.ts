// Hand-written draft of "Đợt 2" (ĐX-8 notifications with a target page, ĐX-4 stock thresholds), as agreed with the
// backend in the "Đợt 0" API table (2026-12). Replace with the generated types once api-contract/api.yaml carries these
// fields. Until then the mock (src/api/mock/notifications.ts, src/api/mock/stock.ts) implements exactly this.
import type { components } from '../schema'

type S = components['schemas']

/** What a notification is about (V33 notifications.type). */
/** NotificationResponse.type of the backend (#124 and later). */
export type NotificationType = NonNullable<S['NotificationResponse']['type']>
/** The record the target page shows (notifications.target_type / target_id). */
export type NotificationTargetType = NonNullable<S['NotificationResponse']['targetType']>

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

/**
 * One slot of GET /machines/{id}/stock-map, as api.yaml has it (issue #110): `counts.sellable`, the effective threshold and
 * refill target, `belowThreshold`, `headReady` (#118) and the products present. No refill suggestion here: that is
 * GET /machines/{id}/restock-suggestions.
 */
export type StockMapSlot = S['StockMapSlot']
export type StockMap = S['StockMapResponse']

/** AlertResponse.details of a LOW_STOCK alert (V33). */
export interface LowStockDetails { sellable: number; threshold: number; suggestedQty: number; productId?: string | null; batchId?: string | null; batchCode?: string | null }
export type AlertWithDetails = S['AlertResponse'] & { details?: (Partial<LowStockDetails> & Record<string, unknown>) | null }
