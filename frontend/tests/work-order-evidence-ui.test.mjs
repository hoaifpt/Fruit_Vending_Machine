// Work order photos and checklist UI (backend #82, docs/work-order-evidence.md; review step removed by V33 / ĐX-3): pure
// rules of src/admin/work-order-evidence.ts (who may add or remove a photo, checklist bodies with only contract fields,
// photo checks and error texts). Check-in / check-out live in tickets.test.mjs.
import test from 'node:test'
import assert from 'node:assert/strict'
import { needsMonorepo, readMonorepoFile } from './monorepo.mjs'
import { ApiError } from '../src/api/client.ts'
import {
  captionError, checklistBody, checklistFieldErrors, checklistRows, flagTexts, mayAddEvidence, mayEditChecklist, mayRemovePhoto, moveRow,
  newChecklistRow, photoFileError, photoSrc, removeError, rowField, uploadError,
} from '../src/admin/work-order-evidence.ts'

const yaml = readMonorepoFile('api-contract/api.yaml')?.replace(/\r\n/g, '\n')
const NEEDS_CONTRACT = needsMonorepo('api-contract/api.yaml')

const STAFF = '11000000-0000-0000-0000-000000000002'
const ADMIN = '11000000-0000-0000-0000-000000000001'
const OTHER = '11000000-0000-0000-0000-000000000007'
const staff = { userId: STAFF, canReadAll: false, canWrite: false, canExecute: true }
const admin = { userId: ADMIN, canReadAll: true, canWrite: true, canExecute: true }
const ticket = (patch = {}) => ({ id: 'wo-1', type: 'MAINTENANCE', status: 'IN_PROGRESS', assignee: { id: STAFF, fullName: 'Nhân viên A' }, checklist: [], version: 3, ...patch })
let seq = 0
const photo = (phase, patch = {}) => ({ id: `att-${++seq}`, phase, uploadedBy: { id: STAFF }, uploadedAt: '2026-12-04T02:10:00Z', ...patch })

test('who may add, remove photos and edit the checklist', () => {
  assert.equal(mayAddEvidence(ticket(), staff), true)
  assert.equal(mayAddEvidence(ticket({ assignee: { id: OTHER } }), staff), false)
  assert.equal(mayAddEvidence(ticket({ assignee: { id: OTHER } }), admin), false, 'only the assignee adds photos and ticks')
  assert.equal(mayRemovePhoto(photo('AFTER'), ticket(), staff), true)
  assert.equal(mayRemovePhoto(photo('AFTER', { uploadedBy: { id: OTHER } }), ticket(), staff), false)
  assert.equal(mayEditChecklist(ticket({ status: 'ASSIGNED' }), admin), true)
  assert.equal(mayEditChecklist(ticket({ status: 'OPEN' }), admin), true)
  assert.equal(mayEditChecklist(ticket({ status: 'ACCEPTED' }), admin), true, 'until the check-in')
  assert.equal(mayEditChecklist(ticket(), admin), false)
  assert.equal(mayEditChecklist(ticket({ status: 'ASSIGNED' }), staff), false)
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
  assert.match(removeError(new ApiError(403, 'NOT_ASSIGNEE: x')).message, /không còn giao cho bạn/)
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

test('contract: phases and checklist fields the screens send', NEEDS_CONTRACT, () => {
  for (const phase of ['AT_MACHINE', 'BEFORE', 'AFTER', 'CHECKLIST']) assert.ok(yaml.includes(`- "${phase}"`), phase)
  const input = yaml.slice(yaml.indexOf('    "ChecklistItemInput":'), yaml.indexOf('    "WorkOrderChecklistItemResponse":'))
  for (const field of ['label', 'required', 'photoRequired']) assert.ok(input.includes(`"${field}":`), field)
  assert.ok(input.includes('"maxLength": 200'))
  for (const path of ['/attachments"', '/checklist"', '/checklist/{itemId}/check"']) assert.ok(yaml.includes(`"/api/v1/work-orders/{id}${path}`), path)
})
