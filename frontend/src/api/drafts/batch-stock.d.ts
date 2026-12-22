// Draft of the backend addition asked in the BE spec (dac-ta-luong-staff-va-api.md, section 9c): stock of each batch
// in the warehouse. Admin creates a batch (declared quantity), staff loads its boxes into machines through restock work
// orders; what has not been loaded yet is still in the warehouse. Replace with the generated schema once
// api-contract/api.yaml has it.

/** Which batches GET /inventory/batch-stock returns (`stock`). */
export type BatchStockFilterV = 'IN_STOCK' | 'EMPTY' | 'EXPIRED_IN_STOCK'

/** One batch, counted from its inventory items (all statuses) at `asOf`. */
export interface BatchStockV {
  batchId: string
  batchCode: string
  productId: string
  productSku: string
  productName: string
  manufacturedAt: string
  expiresAt: string
  /** Batch expiry is past: the boxes left in the warehouse cannot be loaded any more. */
  expired: boolean
  /** Declared quantity of the batch (`quantity` of the batch). */
  declared: number
  /** Boxes created by loads, every status (= what the backend counts against `declared`). */
  loaded: number
  /** Loaded boxes still in a machine: AVAILABLE, RESERVED, EXPIRED, DISPENSE_FAILED. */
  inMachine: number
  /** Loaded boxes sold (SOLD). */
  sold: number
  /** Loaded boxes taken out (REMOVED). */
  removed: number
  /** Still in the warehouse: max(0, declared - loaded). */
  remaining: number
}

/** Totals over every batch (the `productId` filter applies). */
export interface BatchStockSummaryV {
  asOf: string
  /** Batches with remaining > 0 and not expired. */
  batchesInStock: number
  /** Boxes in the warehouse of those batches. */
  boxesInStock: number
  /** Of those boxes, the ones whose batch expires within 2 days. */
  boxesExpiringSoon: number
  /** Boxes left in the warehouse of expired batches (to throw away). */
  boxesExpired: number
}

export type BatchStockQueryV = {
  page?: number
  size?: number
  productId?: string
  stock?: BatchStockFilterV
  /** One of expiresAt, remaining, batchCode, createdAt; asc or desc. Default expiresAt,asc (first expiring first). */
  sort?: string
}
