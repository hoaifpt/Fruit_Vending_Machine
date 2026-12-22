// Rules of "Hồ sơ làm việc" (V33, ĐX-3, work-log-parts.tsx) that do not need React, unit-tested in tests/work-log.test.mjs.
import type { WorkLog, WorkOrder, WorkOrderAttachment } from '../api/resources.ts'

/** The work log exists once the work order was checked in (or finished by the old flow). */
export function hasWorkLog(ticket: Pick<WorkOrder, 'status' | 'startedAt' | 'checkedInAt'>): boolean {
  // The backend serves it once the work order is DONE or CANCELLED (409 WORK_ORDER_NOT_FINISHED before); a cancelled one only if it was started.
  return ticket.status === 'DONE' || (ticket.status === 'CANCELLED' && (!!ticket.checkedInAt || !!ticket.startedAt))
}

/** "1 giờ 25 phút", "40 phút", with "(đang làm)" while not checked out; "—" when unknown. */
export function durationText(minutes: number | null | undefined, running = false): string {
  if (minutes === null || minutes === undefined || !Number.isFinite(minutes) || minutes < 0) return '—'
  const hours = Math.floor(minutes / 60), rest = Math.round(minutes % 60)
  const text = hours ? `${hours} giờ${rest ? ` ${rest} phút` : ''}` : `${rest} phút`
  return running ? `${text} (đang làm)` : text
}

type Photo = WorkLog['checkOutPhotos'][number]
const asAttachment = (photo: Photo, who: WorkLog['assignee']): WorkOrderAttachment => ({
  id: photo.id, url: photo.url, thumbnailUrl: photo.thumbnailUrl ?? undefined, uploadedAt: photo.uploadedAt, capturedAt: photo.capturedAt ?? undefined,
  uploadedBy: photo.uploadedBy?.id ? { id: photo.uploadedBy.id, fullName: photo.uploadedBy.fullName ?? undefined } : who ? { id: who.id, fullName: who.fullName ?? undefined } : undefined,
})
/** Photos of the log in the shape the photo grid shows. */
export function workLogPhotos(log: WorkLog): { checkIn: WorkOrderAttachment[]; checkOut: WorkOrderAttachment[] } {
  return {
    checkIn: log.checkInPhoto ? [asAttachment(log.checkInPhoto, log.assignee)] : [],
    checkOut: log.checkOutPhotos.map(photo => asAttachment(photo, log.assignee)),
  }
}
