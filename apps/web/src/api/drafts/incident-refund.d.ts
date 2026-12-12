// Đợt 3 (ĐX-6, ĐX-7) API drafts, until the backend ships V33 and api.yaml carries them:
// - ĐX-6: a report link per order (`/report/o/{orderToken}`, 7 days from the order's creation); the backend fills in
//   the order and the machine, the customer never types an order code.
// - ĐX-7: two forms. Form 1 "Sự cố đơn hàng" (by order: PAID_NOT_RECEIVED, WRONG_ITEM, SPOILED_FRUIT) needs name,
//   phone, details and the bank account to refund to (and a photo for WRONG_ITEM / SPOILED_FRUIT). Form 2 "Sự cố máy"
//   (by machine token: MACHINE_FAULT, SCREEN_FAULT, OTHER) needs the details only. Admin: confirm the refund, reject with
//   a reason, check the batch (stop selling it, a work order to take its bowls out).
import type { components } from '../schema'

type S = components['schemas']

export type OrderReportType = 'PAID_NOT_RECEIVED' | 'WRONG_ITEM' | 'SPOILED_FRUIT'
export type MachineReportType = 'MACHINE_FAULT' | 'SCREEN_FAULT' | 'OTHER'
/** Every type, with the ones of the current backend (PRODUCT_QUALITY is replaced by SPOILED_FRUIT in V33). */
export type AnyReportType = OrderReportType | MachineReportType | NonNullable<S['PublicReportRequest']['type']>
export type ReportFormKind = 'ORDER' | 'MACHINE'

/** GET /public/report-forms/{reportToken} (Form 2) with V33's `kind`; older backends send no kind and the old types. */
export type MachineReportForm = Omit<S['ReportFormResponse'], 'types'> & { kind?: 'MACHINE'; types?: AnyReportType[] }

/** GET /public/order-reports/{orderToken} (Form 1): the order, read-only; 410 once the 7 days are over. */
export interface OrderReportForm {
  kind: 'ORDER'
  machineCode: string
  machineName?: string | null
  order: {
    orderCode: string
    status: string
    createdAt: string
    totalAmount: number
    items: { productName: string; quantity: number }[]
  }
  /** orders.created_at + 7 days. */
  expiresAt: string
  types: OrderReportType[]
  maxPhotos: number
  maxPhotoBytes: number
  /** The order already has an open report: a new submission is added to it. */
  openReportCode?: string | null
}

/** Part `report` of POST /public/order-reports/{orderToken}/reports (no orderCode: the token names the order). */
export interface OrderReportBody {
  type: OrderReportType
  description: string
  contactName: string
  contactPhone: string
  contactEmail?: string
  bankName: string
  bankAccountNumber: string
  bankAccountHolder: string
  consent: true
  website?: string
}
/** 201; `appended` when the report was added to the order's open report (same code). */
export interface OrderReportSubmitted { reportCode: string; message?: string; appended?: boolean }

/** GET /kiosk/incident-report-link?orderId=: `kind` says which form the URL opens. */
export type KioskReportLinkV33 = S['ReportLinkResponse'] & { kind?: ReportFormKind; expiresAt?: string | null }

/** The bank account the customer gave (Form 1). Number masked unless the caller has PAYMENT_REFUND. */
export interface ReportBankAccount { bankName: string; accountNumber: string; accountHolder: string; masked: boolean }
export interface ReportBatchV33 {
  id?: string; batchCode?: string; productName?: string; expiresAt?: string
  saleBlocked?: boolean
  /** Other open or recent SPOILED_FRUIT reports of the same batch. */
  sameBatchReports?: { id: string; code: string; createdAt: string; status: string }[]
}
export type CustomerReportDetailV33 = Omit<S['CustomerReportDetailResponse'], 'type' | 'batch' | 'resolution'> & {
  type?: AnyReportType
  resolution?: NonNullable<S['CustomerReportDetailResponse']['resolution']> | 'NOT_VALID'
  batch?: ReportBatchV33
  bankAccount?: ReportBankAccount | null
  /** The paying payment of the order, when a refund can be recorded from the report. */
  refundablePaymentId?: string | null
  refundedAmount?: number | null
}

/** POST /customer-reports/{id}/confirm-refund: the money was transferred; the order becomes REFUNDED. */
export interface ConfirmRefundBody { transferReference: string; note?: string | null }
/** POST /customer-reports/{id}/reject with V33's NOT_VALID (a reason is required). */
export interface RejectReportBody { resolution: 'SPAM' | 'DUPLICATE' | 'NOT_VALID'; note?: string | null }
/** POST /customer-reports/{id}/check-batch: the batch stops selling, one work order per machine holding its bowls. */
export interface CheckBatchResult {
  batch: { id: string; batchCode: string; saleBlocked: true }
  workOrders: { id: string; code: string; machineCode: string; bowls: number }[]
}

/** product_batches.sale_blocked (V33). */
export type BatchV33 = S['ProductBatchResponse'] & { saleBlocked?: boolean; saleBlockedReason?: string | null; saleBlockedAt?: string | null }
export type RefundReasonV33 = NonNullable<S['RefundPaymentRequest']['reason']> | 'WRONG_ITEM' | 'SPOILED_FRUIT'
/** The candidate's report with the bank account the customer gave (masked number). */
export type RefundCandidateReportV33 = S['RefundCandidateReportResponse'] & { type?: AnyReportType; bankAccount?: ReportBankAccount | null }
