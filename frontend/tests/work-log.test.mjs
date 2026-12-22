// "Hồ sơ làm việc" (V33, ĐX-3): pure rules of src/admin/work-log.ts, and the GET /work-orders/{id}/work-log of the mock.
import test from 'node:test'
import assert from 'node:assert/strict'
import { durationText, hasWorkLog, workLogPhotos } from '../src/admin/work-log.ts'

test('work log shows once checked in (or for an order finished by the old flow)', () => {
  assert.equal(hasWorkLog({ status: 'ACCEPTED' }), false)
  assert.equal(hasWorkLog({ status: 'ASSIGNED' }), false)
  assert.equal(hasWorkLog({ status: 'IN_PROGRESS', checkedInAt: '2026-12-04T03:00:00Z' }), false, 'BE: 409 WORK_ORDER_NOT_FINISHED until DONE or CANCELLED')
  assert.equal(hasWorkLog({ status: 'CANCELLED' }), false)
  assert.equal(hasWorkLog({ status: 'DONE' }), true)
  assert.equal(hasWorkLog({ status: 'CANCELLED', startedAt: '2026-12-04T03:00:00Z' }), true)
})

test('duration in Vietnamese, running while not checked out', () => {
  assert.equal(durationText(40), '40 phút')
  assert.equal(durationText(85), '1 giờ 25 phút')
  assert.equal(durationText(120), '2 giờ')
  assert.equal(durationText(5, true), '5 phút (đang làm)')
  for (const bad of [null, undefined, -1, Number.NaN]) assert.equal(durationText(bad), '—')
})

test('photos of the log in the shape of the photo grid, with the assignee as uploader', () => {
  const log = {
    assignee: { id: 'u1', fullName: 'Nhân viên A' },
    checkInPhoto: { id: 'p1', url: 'https://x/p1.jpg', thumbnailUrl: null, uploadedAt: '2026-12-04T03:00:00Z', capturedAt: null },
    checkOutPhotos: [{ id: 'p2', url: 'https://x/p2.jpg', thumbnailUrl: 'https://x/t2.jpg', uploadedAt: '2026-12-04T04:00:00Z', capturedAt: '2026-12-04T03:59:00Z' }],
  }
  const photos = workLogPhotos(log)
  assert.deepEqual(photos.checkIn.map(photo => [photo.id, photo.uploadedBy.fullName, photo.thumbnailUrl]), [['p1', 'Nhân viên A', undefined]])
  assert.deepEqual(photos.checkOut.map(photo => [photo.id, photo.thumbnailUrl, photo.capturedAt]), [['p2', 'https://x/t2.jpg', '2026-12-04T03:59:00Z']])
  assert.deepEqual(workLogPhotos({ ...log, checkInPhoto: null, checkOutPhotos: [] }), { checkIn: [], checkOut: [] })
})
