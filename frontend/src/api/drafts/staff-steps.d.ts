// Hand-written draft of the Staff flows agreed in Đợt 4 (2026-12): the six gate buttons are free while working, and
// what was done is typed once afterwards. Replace with the generated types once api-contract/api.yaml carries them.
// Until then the mock (src/api/mock/work-orders.ts, src/api/mock/work-order-tasks.ts) implements exactly this.
//
// - Restock line: the Admin sets the batch (`batchId` on POST/PATCH .../restock-lines); a line without one is read with
//   the batch of its product that expires first (`batchChosen` false). The Staff loads with POST .../loads using it.
// - Task REMOVE_DAMAGED: POST /work-orders/{id}/tasks/{taskId}/inspection { count, note } before the gates (409
//   INSPECTION_REQUIRED otherwise).
// - Tasks REMOVE_EXPIRED, REMOVE_DAMAGED, EMPTY_COLUMN: POST /work-orders/{id}/tasks/{taskId}/result { count, note? } once
//   every gate of the column is closed (409 COLUMN_OPEN): the bowls are written REMOVED (expired ones first), the count
//   is compared with `expectedCount` (a difference needs `note`, 400) and the task is DONE. "done" answers 409
//   RESULT_REQUIRED for these types.
import type { components } from '../schema'

type S = components['schemas']

export type RestockLineV = S['RestockLineResponse'] & {
  batchId?: string | null; batchCode?: string | null; batchExpiresAt?: string | null
  /** The Admin chose the batch (false: the batch that expires first, picked by the system). */
  batchChosen?: boolean
}
export type RestockViewV = Omit<S['RestockViewResponse'], 'lines'> & { lines?: RestockLineV[] }
export type RestockLineInputV = S['RestockLineInput'] & { batchId?: string }
export type UpdateRestockLineBodyV = S['UpdateRestockLineRequest'] & { batchId?: string }

export type WorkOrderTaskV = S['WorkOrderTaskResponse'] & {
  inspectedCount?: number | null; inspectionNote?: string | null
  /** Bowls the system expects the task to take out (now while OPEN, as compared when DONE). */
  expectedCount?: number | null
  reportedCount?: number | null; resultNote?: string | null
  /** Finished by POST .../result (REMOVE_EXPIRED, REMOVE_DAMAGED, EMPTY_COLUMN). */
  needsResult?: boolean
}
export interface TaskInspectionBody { count: number; note: string }
export interface TaskResultBody { count: number; note?: string }
