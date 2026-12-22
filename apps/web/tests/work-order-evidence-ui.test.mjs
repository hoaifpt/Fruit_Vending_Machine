// Work order evidence and review UI (backend #82, docs/work-order-evidence.md): pure rules of src/admin/work-order-evidence.ts
// (what is still missing per type, the EVIDENCE_INCOMPLETE codes in Vietnamese, "Gửi duyệt" / "Hoàn tất", who may do what,
// the rejection banner, checklist and review bodies with only contract fields, error texts).
import test from 'node:test'
import assert from 'node:assert/strict'
import { needsMonorepo, readMonorepoFile } from './monorepo.mjs'
import { ApiError } from '../src/api/client.ts'
import {
  EVIDENCE_CODES, EVIDENCE_CODE_TEXT, EVIDENCE_MAX, EvidenceIncompleteError, MIN_PHOTOS, PHASE_LABELS, PHOTO_ACCEPT, activityRows, approveBody, attemptStart,
  captionError, checklistBody, checklistFieldErrors, checklistRows, completeLabel, countedPhotos, evidenceCodesOf, evidenceIncompleteLines, evidenceNextStep,
  flagTexts, groupPhotos, isEvidenceIncomplete, mayAddEvidence, mayEditChecklist, mayRemovePhoto, mayReview, minPhotos, missingEvidence, moveRow,
  newChecklistRow, photoFileError, photoSrc, rejectBody, rejectionNotice, removeError, reviewActionError, reviewMissingLines, rowField, staleMachinePhotos,
  submitsForReview, uploadError,
} from '../src/admin/work-order-evidence.ts'

const yaml = readMonorepoFile('api-contract/api.yaml')?.replace(/\r\n/g, '\n')
const NEEDS_CONTRACT = needsMonorepo('api-contract/api.yaml')

const STAFF = '11000000-0000-0000-0000-000000000002'
const ADMIN = '11000000-0000-0000-0000-000000000001'
const OTHER = '11000000-0000-0000-0000-000000000007'
const staff = { userId: STAFF, canReadAll: false, canWrite: false, canExecute: true, canReview: false }
const admin = { userId: ADMIN, canReadAll: true, canWrite: true, canExecute: true, canReview: true }
const STARTED = '2026-12-04T02:00:00Z'
const ticket = (patch = {}) => ({ id: 'wo-1', type: 'MAINTENANCE', status: 'IN_PROGRESS', assignee: { id: STAFF, fullName: 'Nhân viên A' }, startedAt: STARTED, rejectionCount: 0, checklist: [], version: 3, ...patch })
let seq = 0
const photo = (phase, patch = {}) => ({ id: `att-${++seq}`, phase, uploadedBy: { id: STAFF }, uploadedAt: '2026-12-04T02:10:00Z', ...patch })

test('minimum photos per type follow the backend defaults', () => {
  assert.deepEqual(MIN_PHOTOS.RESTOCK, { AT_MACHINE: 1, BEFORE: 0, AFTER: 1 })
  assert.deepEqual(MIN_PHOTOS.MAINTENANCE, { AT_MACHINE: 1, BEFORE: 1, AFTER: 1 })
  assert.deepEqual(MIN_PHOTOS.INCIDENT, { AT_MACHINE: 1, BEFORE: 0, AFTER: 1 })
  assert.equal(minPhotos('UNKNOWN', 'BEFORE'), 0)
  assert.equal(minPhotos('UNKNOWN', 'AFTER'), 1)
  assert.equal(EVIDENCE_MAX, 15)
  assert.equal(PHOTO_ACCEPT, 'image/jpeg,image/png')
  assert.equal(PHASE_LABELS.AT_MACHINE, 'Ảnh tại máy')
  assert.equal(PHASE_LABELS.BEFORE, 'Trước khi làm')
  assert.equal(PHASE_LABELS.AFTER, 'Sau khi làm')
})

test('missing evidence per type: what each type still needs', () => {
  assert.deepEqual(missingEvidence(ticket(), []).map(item => [item.code, item.missing]),
    [['AT_MACHINE_PHOTO_REQUIRED', 1], ['BEFORE_PHOTO_REQUIRED', 1], ['AFTER_PHOTO_REQUIRED', 1]])
  assert.deepEqual(missingEvidence(ticket({ type: 'RESTOCK' }), []).map(item => item.code), ['AT_MACHINE_PHOTO_REQUIRED', 'AFTER_PHOTO_REQUIRED'])
  assert.deepEqual(missingEvidence(ticket({ type: 'INCIDENT' }), []).map(item => item.code), ['AT_MACHINE_PHOTO_REQUIRED', 'AFTER_PHOTO_REQUIRED'])
  const full = [photo('AT_MACHINE'), photo('BEFORE'), photo('AFTER')]
  assert.deepEqual(missingEvidence(ticket(), full), [])
  assert.deepEqual(missingEvidence(ticket({ type: 'RESTOCK' }), [photo('AT_MACHINE'), photo('AFTER')]), [])
  assert.match(missingEvidence(ticket(), [photo('AT_MACHINE'), photo('AFTER')])[0].text, /Trước khi làm: cần thêm 1 ảnh/)
})

test('a photo at the machine counts only from the assignee, during the current attempt', () => {
  const t = ticket()
  assert.equal(countedPhotos(t, [photo('AT_MACHINE', { uploadedBy: { id: OTHER } })], 'AT_MACHINE'), 0, 'someone else')
  assert.equal(countedPhotos(t, [photo('AT_MACHINE', { uploadedAt: '2026-12-04T01:59:00Z' })], 'AT_MACHINE'), 0, 'before the start')
  assert.equal(countedPhotos(t, [photo('AT_MACHINE')], 'AT_MACHINE'), 1)
  // Sent back at 03:00: the attempt restarts, the old photo no longer counts.
  const rejected = ticket({ rejectionCount: 1, reviewedAt: '2026-12-04T03:00:00Z' })
  assert.equal(attemptStart(rejected), Date.parse('2026-12-04T03:00:00Z'))
  const list = [photo('AT_MACHINE'), photo('BEFORE'), photo('AFTER')]
  assert.deepEqual(missingEvidence(rejected, list).map(item => item.code), ['AT_MACHINE_PHOTO_REQUIRED'])
  assert.equal(staleMachinePhotos(rejected, list), 1)
  assert.deepEqual(missingEvidence(rejected, [...list, photo('AT_MACHINE', { uploadedAt: '2026-12-04T03:05:00Z' })]), [])
  // BEFORE / AFTER do not depend on who or when.
  assert.equal(countedPhotos(rejected, [photo('AFTER', { uploadedBy: { id: OTHER } })], 'AFTER'), 1)
})

test('checklist: required items ticked and photo items with a photo', () => {
  const checklist = [
    { id: 'c1', position: 1, label: 'Vệ sinh khay', required: true, checked: false, photoRequired: true, photoCount: 0 },
    { id: 'c2', position: 2, label: 'Ghi chú thêm', required: false, checked: false },
    { id: 'c3', position: 3, label: 'Kiểm tra servo', required: true, checked: true },
  ]
  const base = [photo('AT_MACHINE'), photo('BEFORE'), photo('AFTER')]
  const missing = missingEvidence(ticket({ checklist }), base)
  assert.deepEqual(missing.map(item => [item.code, item.missing]), [['CHECKLIST_INCOMPLETE', 1], ['CHECKLIST_PHOTO_REQUIRED', 1]])
  const withPhoto = [...base, photo('CHECKLIST', { checklistItemId: 'c1' })]
  assert.deepEqual(missingEvidence(ticket({ checklist }), withPhoto).map(item => item.code), ['CHECKLIST_INCOMPLETE'])
  assert.equal(groupPhotos(withPhoto).CHECKLIST.length, 1)
})

test('409 EVIDENCE_INCOMPLETE: every code in Vietnamese, from fieldErrors or the message', () => {
  const byFields = new ApiError(409, 'EVIDENCE_INCOMPLETE: missing evidence', { AT_MACHINE_PHOTO_REQUIRED: 'a photo of the machine', CHECKLIST_INCOMPLETE: '2 items' })
  assert.equal(isEvidenceIncomplete(byFields), true)
  assert.deepEqual(evidenceCodesOf(byFields), ['AT_MACHINE_PHOTO_REQUIRED', 'CHECKLIST_INCOMPLETE'])
  assert.deepEqual(evidenceIncompleteLines(byFields), [EVIDENCE_CODE_TEXT.AT_MACHINE_PHOTO_REQUIRED, EVIDENCE_CODE_TEXT.CHECKLIST_INCOMPLETE])
  const byValues = new ApiError(409, 'EVIDENCE_INCOMPLETE: x', { evidence: 'BEFORE_PHOTO_REQUIRED', 'evidence[1]': 'AFTER_PHOTO_REQUIRED' })
  assert.deepEqual(evidenceCodesOf(byValues), ['BEFORE_PHOTO_REQUIRED', 'AFTER_PHOTO_REQUIRED'])
  const byMessage = new ApiError(409, 'EVIDENCE_INCOMPLETE: AFTER_PHOTO_REQUIRED, CHECKLIST_PHOTO_REQUIRED')
  assert.deepEqual(evidenceCodesOf(byMessage), ['AFTER_PHOTO_REQUIRED', 'CHECKLIST_PHOTO_REQUIRED'])
  for (const code of EVIDENCE_CODES) assert.match(EVIDENCE_CODE_TEXT[code], /[ảá]|mục/, code)
  // Unknown detail: the server's message without its code.
  assert.deepEqual(evidenceIncompleteLines(new ApiError(409, 'EVIDENCE_INCOMPLETE: Thiếu ảnh')), ['Thiếu ảnh'])
  assert.equal(isEvidenceIncomplete(new ApiError(409, 'STALE_VERSION: x')), false)
  assert.equal(isEvidenceIncomplete(new ApiError(400, 'EVIDENCE_INCOMPLETE: x')), false)
  assert.match(new EvidenceIncompleteError(['a', 'b']).message, /2 mục còn thiếu/)
})

test('button label: "Gửi duyệt" except a reviewer on their own work', () => {
  assert.equal(completeLabel(ticket(), staff), 'Gửi duyệt')
  assert.equal(submitsForReview(ticket(), staff), true)
  assert.equal(completeLabel(ticket(), admin), 'Gửi duyệt', 'admin submitting for staff still goes to review')
  assert.equal(completeLabel(ticket({ assignee: { id: ADMIN } }), admin), 'Hoàn tất')
  assert.equal(completeLabel(ticket({ assignee: { id: ADMIN } }), { ...admin, canReview: false }), 'Gửi duyệt')
})

test('who may add, remove, edit, review', () => {
  assert.equal(mayAddEvidence(ticket(), staff), true)
  assert.equal(mayAddEvidence(ticket({ status: 'PENDING_REVIEW' }), staff), false)
  assert.equal(mayAddEvidence(ticket({ assignee: { id: OTHER } }), staff), false)
  assert.equal(mayAddEvidence(ticket({ assignee: { id: OTHER } }), admin), true, 'a manager acts for the assignee')
  assert.equal(mayRemovePhoto(photo('AFTER'), ticket(), staff), true)
  assert.equal(mayRemovePhoto(photo('AFTER', { uploadedBy: { id: OTHER } }), ticket(), staff), false)
  assert.equal(mayRemovePhoto(photo('AFTER'), ticket({ status: 'PENDING_REVIEW' }), staff), false)
  assert.equal(mayEditChecklist(ticket({ status: 'ASSIGNED' }), admin), true)
  assert.equal(mayEditChecklist(ticket({ status: 'OPEN' }), admin), true)
  assert.equal(mayEditChecklist(ticket(), admin), false)
  assert.equal(mayEditChecklist(ticket({ status: 'ASSIGNED' }), staff), false)
  assert.equal(mayReview(ticket({ status: 'PENDING_REVIEW' }), admin), true)
  assert.equal(mayReview(ticket({ status: 'PENDING_REVIEW' }), staff), false, 'staff never gets the review buttons')
  assert.equal(mayReview(ticket(), admin), false)
})

test('next step sentences for evidence and review', () => {
  assert.match(evidenceNextStep(ticket(), staff), /Gửi duyệt/)
  assert.match(evidenceNextStep(ticket({ assignee: { id: ADMIN } }), admin), /Hoàn tất/)
  assert.equal(evidenceNextStep(ticket({ type: 'RESTOCK' }), staff), undefined)
  assert.match(evidenceNextStep(ticket({ status: 'PENDING_REVIEW' }), admin), /Duyệt.*Trả lại/)
  assert.match(evidenceNextStep(ticket({ status: 'PENDING_REVIEW' }), staff), /đã gửi duyệt/)
  assert.equal(evidenceNextStep(ticket({ status: 'ASSIGNED' }), staff), undefined)
})

test('rejection banner: reason, who, when; only while back IN_PROGRESS', () => {
  const rejected = ticket({ rejectionCount: 2, reviewNote: 'Ảnh tại máy không thấy mã máy', reviewedAt: '2026-12-04T03:00:00Z', reviewedBy: { fullName: 'Quản trị' } })
  const notice = rejectionNotice(rejected)
  assert.equal(notice.reason, 'Ảnh tại máy không thấy mã máy')
  assert.equal(notice.by, 'Quản trị')
  assert.equal(notice.at, '04/12/2026 10:00')
  assert.equal(notice.count, 2)
  assert.equal(rejectionNotice(ticket()), null)
  assert.equal(rejectionNotice({ ...rejected, status: 'PENDING_REVIEW' }), null)
  // From the history when the response has no rejectionCount.
  const events = [
    { type: 'SUBMITTED', createdAt: '2026-12-04T02:30:00Z' },
    { type: 'REJECTED', createdAt: '2026-12-04T03:00:00Z', note: 'Chụp lại', actor: { fullName: 'Admin' } },
  ]
  assert.equal(rejectionNotice(ticket({ rejectionCount: undefined }), events).reason, 'Chụp lại')
  assert.equal(rejectionNotice(ticket({ rejectionCount: undefined }), [...events, { type: 'SUBMITTED', createdAt: '2026-12-04T04:00:00Z' }]), null)
})

test('photo input checks and upload / remove errors', () => {
  assert.equal(photoFileError({ type: 'image/jpeg', size: 1000 }), undefined)
  assert.match(photoFileError({ type: 'image/heic', size: 1000 }), /JPEG hoặc PNG/)
  assert.match(photoFileError({ type: 'image/png', size: 11 * 1024 * 1024 }), /10 MB/)
  assert.match(photoFileError(undefined), /Chọn hoặc chụp/)
  assert.equal(captionError('x'.repeat(300)), undefined)
  assert.match(captionError('x'.repeat(301)), /300/)
  const limit = uploadError(new ApiError(409, 'EVIDENCE_LIMIT_REACHED: max 15'))
  assert.match(limit.message, /15 ảnh/); assert.equal(limit.reload, true)
  assert.equal(uploadError(new ApiError(409, 'WORK_ORDER_NOT_IN_PROGRESS: x')).reload, true)
  assert.match(uploadError(new ApiError(429, 'Too many', {}, 12)).message, /12 giây/)
  assert.match(uploadError(new ApiError(503, 'MEDIA_STORAGE_UNAVAILABLE: x')).message, /Kho ảnh/)
  assert.match(uploadError(new ApiError(413, 'x')).message, /10 MB/)
  assert.match(uploadError(new ApiError(400, 'x')).message, /JPEG hoặc PNG/)
  assert.match(removeError(new ApiError(403, 'x')).message, /Chỉ người tải ảnh lên/)
})

test('photo links: signed https, localhost, page-made images only', () => {
  assert.equal(photoSrc('https://st.blob.core.windows.net/private/a.jpg?sig=1'), 'https://st.blob.core.windows.net/private/a.jpg?sig=1')
  assert.equal(photoSrc('http://localhost:8080/a.jpg'), 'http://localhost:8080/a.jpg')
  assert.ok(photoSrc('data:image/png;base64,iVBORw0KGgo='))
  assert.equal(photoSrc('data:text/html;base64,PHNjcmlwdD4='), null)
  assert.equal(photoSrc('javascript:alert(1)'), null)
  assert.equal(photoSrc('http://evil.example/a.jpg'), null)
  assert.equal(photoSrc('/relative.jpg'), null)
  assert.equal(photoSrc(null), null)
})

test('flags for the reviewer in words', () => {
  assert.deepEqual(flagTexts({ flags: ['CAPTURE_TIME_MISSING', 'CAPTURE_TIME_MISMATCH', 'DUPLICATE_PHOTO'], duplicateOf: { workOrderCode: 'WO-20261201-AB12' } }), [
    'Ảnh không có giờ chụp (ảnh chụp màn hình hoặc đã chỉnh sửa?)', 'Giờ chụp lệch giờ tải lên hơn 30 phút', 'Ảnh trùng với ảnh của phiếu WO-20261201-AB12',
  ])
  assert.deepEqual(flagTexts({}), [])
})

test('checklist editing: order, validation, only contract fields with the version', () => {
  const rows = checklistRows([
    { id: 'b', position: 2, label: 'Hai', required: false, photoRequired: true },
    { id: 'a', position: 1, label: 'Một' },
  ])
  assert.deepEqual(rows.map(row => row.key), ['a', 'b'])
  assert.deepEqual(rows[0], { key: 'a', label: 'Một', required: true, photoRequired: false })
  assert.deepEqual(moveRow(rows, 1, -1).map(row => row.key), ['b', 'a'])
  assert.deepEqual(moveRow(rows, 0, -1).map(row => row.key), ['a', 'b'])
  const { body } = checklistBody([...rows, { ...newChecklistRow(), label: '  Ba  ' }], 7)
  assert.deepEqual(body, { version: 7, items: [
    { label: 'Một', required: true, photoRequired: false }, { label: 'Hai', required: false, photoRequired: true }, { label: 'Ba', required: true, photoRequired: false },
  ] })
  assert.deepEqual(checklistBody([], 7).body, { version: 7, items: [] })
  const blank = newChecklistRow()
  assert.match(checklistBody([blank], 1).errors[rowField(blank.key)], /Nhập nội dung/)
  assert.match(checklistBody([{ ...blank, label: 'x'.repeat(201) }], 1).errors[rowField(blank.key)], /200/)
  const many = Array.from({ length: 31 }, (_, index) => ({ ...newChecklistRow(), label: `Mục ${index}` }))
  assert.match(checklistBody(many, 1).errors.items, /30/)
  assert.deepEqual(checklistFieldErrors(new ApiError(400, 'x', { 'items[1].label': 'size' }), rows), { [rowField('b')]: 'Nội dung không hợp lệ (tối đa 200 ký tự).' })
})

test('approve / reject bodies and errors', () => {
  assert.deepEqual(approveBody('', 4).body, { version: 4 })
  assert.deepEqual(approveBody('  Ảnh rõ ', 4).body, { version: 4, note: 'Ảnh rõ' })
  assert.match(approveBody('x'.repeat(1001), 4).error, /1000/)
  assert.match(rejectBody('  ', 4).error, /lý do/)
  assert.deepEqual(rejectBody(' Chụp lại ', 4).body, { version: 4, reason: 'Chụp lại' })
  const stale = reviewActionError(new ApiError(409, 'STALE_VERSION: x'))
  assert.equal(stale.reload, true); assert.match(stale.message, /tải lại/)
  assert.equal(reviewActionError(new ApiError(409, 'INVALID_WORK_ORDER_TRANSITION: x')).reload, true)
  const forbidden = reviewActionError(new ApiError(403, 'Forbidden'))
  assert.equal(forbidden.reload, false); assert.match(forbidden.message, /không có quyền duyệt/)
})

test('review screen: missing evidence in Vietnamese and machine activity in time order', () => {
  assert.deepEqual(reviewMissingLines({ AT_MACHINE_PHOTO_REQUIRED: 'x', SOMETHING_NEW: 'Server text' }), [EVIDENCE_CODE_TEXT.AT_MACHINE_PHOTO_REQUIRED, 'Server text'])
  assert.deepEqual(reviewMissingLines(undefined), [])
  const rows = activityRows({
    maintenanceCommands: [{ id: 'm1', operation: 'OPEN_REFILL', status: 'COMPLETED', slotCode: 'A1', createdAt: '2026-12-04T02:20:00Z' }],
    machineEvents: [{ eventType: 'DOOR_OPENED', createdAt: '2026-12-04T02:05:00Z' }],
  })
  assert.deepEqual(rows.map(row => row.key), ['event-0', 'm1'])
  assert.match(rows[1].what, /ngăn A1/)
  assert.equal(rows[0].at, '04/12/2026 09:05')
})

test('contract: phases, codes and checklist fields the screens send', NEEDS_CONTRACT, () => {
  for (const phase of ['AT_MACHINE', 'BEFORE', 'AFTER', 'CHECKLIST']) assert.ok(yaml.includes(`- "${phase}"`), phase)
  for (const code of EVIDENCE_CODES) assert.ok(yaml.includes(code), code)
  const input = yaml.slice(yaml.indexOf('    "ChecklistItemInput":'), yaml.indexOf('    "WorkOrderChecklistItemResponse":'))
  for (const field of ['label', 'required', 'photoRequired']) assert.ok(input.includes(`"${field}":`), field)
  assert.ok(input.includes('"maxLength": 200'))
  const reject = yaml.slice(yaml.indexOf('    "RejectWorkOrderRequest":'), yaml.indexOf('    "CheckChecklistItemRequest":'))
  assert.ok(reject.includes('"reason":') && reject.includes('"version":') && reject.includes('"maxLength": 1000'))
  for (const path of ['/attachments"', '/checklist"', '/checklist/{itemId}/check"', '/review"', '/approve"', '/reject"']) assert.ok(yaml.includes(`"/api/v1/work-orders/{id}${path}`), path)
})
