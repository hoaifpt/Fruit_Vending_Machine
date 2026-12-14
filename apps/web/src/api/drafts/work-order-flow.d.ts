// Hand-written draft of the V33 work order flow (ĐX-3, "Đợt 0" API table agreed with the backend, 2026-12). Replace with
// the generated types once api-contract/api.yaml carries these paths. Until then the mock (src/api/mock/work-orders.ts)
// implements exactly this.
//
// Lifecycle: OPEN → ASSIGNED → ACCEPTED (accept) → IN_PROGRESS (check-in with a photo) → DONE (check-out with photos).
// Decline sends an ASSIGNED work order back to OPEN. No review step: PENDING_REVIEW is gone. The machine is back ACTIVE
// on check-out when no other work order of it is in progress.
import type { components } from '../schema'

type S = components['schemas']

export type WorkOrderFlowStatus = 'OPEN' | 'ASSIGNED' | 'ACCEPTED' | 'IN_PROGRESS' | 'DONE' | 'CANCELLED'
/** Status as read: PENDING_REVIEW may still come from rows written before V33. */
export type WorkOrderStatusRead = WorkOrderFlowStatus | 'PENDING_REVIEW'

export type WorkOrderFlowEventType = NonNullable<S['WorkOrderEventResponse']['type']> | 'ACCEPTED' | 'DECLINED' | 'CHECKED_IN' | 'CHECKED_OUT'

/** WorkOrderResponse of V33: the new status and the times of each step. */
export type WorkOrderFlow = Omit<S['WorkOrderResponse'], 'status'> & {
  status?: WorkOrderStatusRead
  acceptedAt?: string | null
  checkedInAt?: string | null
  checkedOutAt?: string | null
}
export type WorkOrderFlowEvent = Omit<S['WorkOrderEventResponse'], 'type' | 'statusBefore' | 'statusAfter'> & {
  type?: WorkOrderFlowEventType
  statusBefore?: WorkOrderStatusRead | null
  statusAfter?: WorkOrderStatusRead | null
}

/** POST /work-orders/{id}/accept: ASSIGNED → ACCEPTED, the assignee only. */
export interface AcceptWorkOrderRequest { version: number }
/** POST /work-orders/{id}/decline: ASSIGNED → OPEN (unassigned), the assignee only; reason 1..500. */
export interface DeclineWorkOrderRequest { version: number; reason: string }
/**
 * POST /work-orders/{id}/check-in, multipart: `photo` (required, JPEG/PNG ≤ 10 MB), `version`, `stopMachine` (INCIDENT
 * only; RESTOCK/MAINTENANCE always stop the machine). ACCEPTED → IN_PROGRESS. 400 CHECK_IN_PHOTO_REQUIRED.
 */
export interface CheckInInput { photo: File | Blob; version: number; stopMachine?: boolean }
/**
 * POST /work-orders/{id}/check-out, multipart: `photos` (repeated, at least 1), `version`, `note` (1..2000),
 * `resolveLinkedAlerts` (default true), `lineVariances` (RESTOCK, JSON text of LineVariance[]). IN_PROGRESS → DONE.
 * 400 CHECK_OUT_PHOTO_REQUIRED; 409 COLUMN_OPEN, MACHINE_COMMAND_IN_PROGRESS, REFILL_GATE_OPEN, TASKS_INCOMPLETE,
 * RESTOCK_VARIANCE_REASON_REQUIRED.
 */
export interface CheckOutInput {
  photos: readonly (File | Blob)[]; version: number; note: string; resolveLinkedAlerts?: boolean
  lineVariances?: readonly { lineId: string; reason: string }[]
}
export type CheckOutResponse = WorkOrderFlow & { machineStatus?: NonNullable<S['MachineResponse']['status']> }

/** WorkOrderAttachmentResponse of the backend (the fields the log uses). */
export interface WorkLogPhoto { id: string; url: string; thumbnailUrl?: string | null; capturedAt?: string | null; uploadedAt: string; uploadedBy?: { id?: string; fullName?: string | null } | null }
export interface WorkLogCommand { at: string; columnCode: string | null; operation: string; status: string; bowlCount?: number | null }
export interface WorkLogSlot { columnCode: string; loaded: number; removed: number; handedToCustomer: number; sensorCount?: number | null }
export interface WorkLogNote { at: string; author?: { id?: string; fullName?: string | null } | null; note: string }
export interface WorkLogAlert { id: string; type?: string | null }
/** GET /work-orders/{id}/work-log: what the assignee did, for the admin to check later (read access of the work order). */
export interface WorkLog {
  assignee: { id: string; fullName?: string | null } | null
  acceptedAt: string | null
  checkedInAt: string | null
  checkedOutAt: string | null
  /** Check-in to check-out (or to now while in progress), whole minutes. */
  durationMinutes: number | null
  checkInPhoto: WorkLogPhoto | null
  checkOutPhotos: WorkLogPhoto[]
  commands: WorkLogCommand[]
  slots: WorkLogSlot[]
  notes: WorkLogNote[]
  resolvedAlerts: WorkLogAlert[]
}
