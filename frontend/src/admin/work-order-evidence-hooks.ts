// Hooks of the work order evidence screens (backend #82): the viewer and the photo list of a work order. Kept apart from work-order-evidence-parts.tsx so that file only exports components (fast refresh).
import { workOrderEvidenceApi } from '../api/resources.ts'
import type { WorkOrder } from '../api/resources.ts'
import { useApi } from './useApi.ts'
import { useTicketViewer } from './useTicketViewer.ts'
import type { EvidenceViewer } from './work-order-evidence.ts'

/** Signed links live 5 minutes: read the list again a little before. */
export const URL_REFRESH_MS = 4 * 60_000

/** The ticket viewer (the review step and WORK_ORDER_REVIEW are gone since V33). */
export function useEvidenceViewer(): EvidenceViewer {
  return useTicketViewer()
}

/** A work order has photos to read once it was checked in. */
export const hasEvidence = (ticket: WorkOrder) => !!ticket.startedAt || (ticket.status !== 'OPEN' && ticket.status !== 'ASSIGNED' && ticket.status !== 'ACCEPTED')

/** GET /attachments of a started work order, refreshed before the signed links expire. */
export function useAttachments(ticket: WorkOrder | undefined) {
  const id = ticket?.id
  const active = !!ticket && hasEvidence(ticket)
  return useApi(signal => (id && active ? workOrderEvidenceApi.listAttachments(id, signal) : Promise.resolve(undefined)),
    `${id ?? ''}|attachments|${active}|${ticket?.version ?? ''}|${ticket?.updatedAt ?? ''}`, { pollMs: active ? URL_REFRESH_MS : undefined })
}
export type AttachmentsState = ReturnType<typeof useAttachments>
