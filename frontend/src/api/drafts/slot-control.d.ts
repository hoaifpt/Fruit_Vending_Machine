// Hand-written draft of Đợt 4 (ĐX-5 six gate buttons, ĐX-9 paging), from the "Đợt 0" API table agreed with the backend
// (2026-12). Replace with the generated types once api-contract/api.yaml carries them. Until then the mock
// (src/api/mock/work-orders.ts, src/api/mock/handlers.ts) implements exactly this.
//
// POST /machines/{machineId}/slots/{slotId}/maintenance-commands takes one of six gate operations. No command closes a
// gate by itself: an opened gate stays open until its close command. When closing, the person says what they did and the
// backend records that number (the machine's drop sensor `bowlCount` is only compared, never blocking):
// - CLOSE_UPPER: `loads[]`, bowls put in by batch (a restock line when there is one);
// - CLOSE_ALL: `removedCount` (bowls taken out from the head of the column) with `reason` and `note` beside it;
// - CLOSE_LOWER: `handedToCustomer` (the stuck bowl given to the customer of the failed order: bowl SOLD, order
//   COMPLETED with deliveredManually, off "Cần hoàn tiền", its reports closed) or `removedCount` 1 (bowl REMOVED, order
//   waits for its refund).
// The backend (CreateMaintenanceCommandRequest) also takes `removed {count, reason}` with CLOSE_LOWER only and no note
// inside it, so the frontend always sends the flat fields. The response gives removedCount, reason and handedToOrderId.
// While any gate of the machine is open the machine does not sell and the work order cannot be checked out (409
// COLUMN_OPEN). Gate commands and RESET run in any order, so a gate can always be closed.
import type { components } from '../schema'

type S = components['schemas']

export type GateOperation = 'OPEN_LOWER' | 'CLOSE_LOWER' | 'OPEN_UPPER' | 'CLOSE_UPPER' | 'OPEN_ALL' | 'CLOSE_ALL'
/** Issue #118: drops one bowl into the selling position (gates closed, at least one bowl); not one of the six gate buttons. */
export type FeedOperation = 'FEED_ONE'
/** Operations as read: commands written before V33 keep their old names. */
/** Names of commands sent before #118, still found in the history of a machine. */
export type LegacyOperation = 'OPEN_REFILL' | 'CLOSE_REFILL' | 'EMPTY_COLUMN' | 'CLOSE_COLUMN'
export type MaintenanceOperationV33 = NonNullable<S['MaintenanceCommandResponse']['operation']> | GateOperation | FeedOperation | LegacyOperation
export type RemovalReason = NonNullable<S['CreateMaintenanceCommandRequest']['reason']>

export interface RemovedBowls { count: number; reason: RemovalReason; note?: string }
export interface LoadedBowls { lineId?: string; batchId: string; quantity: number }
export interface HandedToCustomer { orderId: string }

/** Request of a gate command. Close commands carry at most one of removed / loads / handedToCustomer. */
export interface GateCommandBody {
  operation: GateOperation | FeedOperation
  workOrderId: string
  taskId?: string
  note?: string
  /** CLOSE_ALL, or CLOSE_LOWER (0 or 1): bowls taken out. */
  removedCount?: number
  /** Only with removedCount > 0; left out, the backend takes the reason of the task. */
  reason?: RemovalReason
  loads?: LoadedBowls[]
  handedToCustomer?: HandedToCustomer
}

export type MaintenanceCommandV33 = Omit<S['MaintenanceCommandResponse'], 'operation'> & {
  operation?: MaintenanceOperationV33
  /** What the close recorded. */
  removed?: RemovedBowls | null
  loads?: (LoadedBowls & { batchCode?: string | null })[] | null
  handedToCustomer?: (HandedToCustomer & { orderCode?: string | null }) | null
}

/** Slot of V33: the two gates (machine_slots.lower_open / upper_open replace column_open / refill_gate_open). */
export interface SlotGates { lowerOpen?: boolean; upperOpen?: boolean; gateOpenedAt?: string | null }

/** An order of the column whose bowl got stuck (DISPENSE_FAILED), the ones "Giao tay" can complete. */
export interface StuckOrder { orderId: string; orderCode: string; amount?: number | null; createdAt?: string | null; inventoryItemId?: string | null }

/** OrderDetailResponse of V33: the stuck bowl was handed over by staff. */
export interface OrderDeliveredManually { deliveredManually?: boolean; deliveredManuallyAt?: string | null; deliveredManuallyBy?: { id?: string; fullName?: string | null } | null }

// ---- ĐX-9

/** GET /machines/options?q, /products/options?q, /batches/options?productId&q, /users/options?role&q: at most 20 rows. */
export interface OptionRow { id: string; code?: string | null; name: string; detail?: string | null }
export interface OptionsQuery { q?: string; productId?: string; role?: string; activeOnly?: boolean }
