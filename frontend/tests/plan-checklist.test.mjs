// Checklist template of a maintenance plan (backend #82, PUT /maintenance-plans/{id}/checklist): editor rows from the
// server order, limits (0..30 items, label 1..200), body with contract fields only, change detection, list summary and
// errors placed on rows.
import test from 'node:test'
import assert from 'node:assert/strict'
import { ApiError } from '../src/api/client.ts'
import { ValidationError } from '../src/admin/form-error.ts'
import {
  CHECKLIST_LIMITS, checklistBody, checklistChanged, checklistDraft, checklistField, checklistFieldErrors, checklistSummary, describeChecklistError,
  copyChecklistToWorkOrder, generatedBeforeCheckIn, moveChecklistItem, newChecklistItem, planSaveError, validateChecklist,
} from '../src/admin/maintenance-schedules.ts'

const saved = [
  { id: 'b', position: 2, label: 'Lau khay', required: true, photoRequired: true },
  { id: 'a', position: 1, label: 'Kiểm tra gioăng', required: false, photoRequired: false },
]

test('limits follow the contract', () => {
  assert.deepEqual(CHECKLIST_LIMITS, { items: 30, label: 200 })
})

test('checklistDraft orders by position and fills defaults', () => {
  const rows = checklistDraft(saved)
  assert.deepEqual(rows.map(row => row.label), ['Kiểm tra gioăng', 'Lau khay'])
  assert.deepEqual(rows.map(row => row.key), ['saved-a', 'saved-b'])
  assert.deepEqual(checklistDraft([{ label: 'x' }])[0].required, true)
  assert.deepEqual(checklistDraft([{ label: 'x' }])[0].photoRequired, false)
  assert.deepEqual(checklistDraft(undefined), [])
  const fresh = newChecklistItem()
  assert.equal(fresh.label, ''); assert.equal(fresh.required, true); assert.equal(fresh.photoRequired, false)
  assert.notEqual(newChecklistItem().key, fresh.key)
})

test('moveChecklistItem swaps neighbours and stays put at the ends', () => {
  assert.deepEqual(moveChecklistItem(['a', 'b', 'c'], 1, -1), ['b', 'a', 'c'])
  assert.deepEqual(moveChecklistItem(['a', 'b', 'c'], 1, 1), ['a', 'c', 'b'])
  assert.deepEqual(moveChecklistItem(['a', 'b', 'c'], 0, -1), ['a', 'b', 'c'])
  assert.deepEqual(moveChecklistItem(['a', 'b', 'c'], 2, 1), ['a', 'b', 'c'])
  const list = ['a']
  assert.notEqual(moveChecklistItem(list, 0, 1), list)
})

test('validateChecklist: blank and too long labels per row, more than 30 items', () => {
  assert.deepEqual(validateChecklist([]), {})
  const errors = validateChecklist([{ label: ' ok ' }, { label: '   ' }, { label: 'x'.repeat(201) }])
  assert.deepEqual(Object.keys(errors), [checklistField(1), checklistField(2)])
  assert.match(errors['checklist.1'], /mục 2/)
  assert.match(errors['checklist.2'], /200/)
  assert.deepEqual(validateChecklist([{ label: 'x'.repeat(200) }]), {})
  const many = Array.from({ length: 31 }, (_, index) => ({ label: `Mục ${index}` }))
  assert.match(validateChecklist(many).checklist, /30 mục; hãy bỏ bớt 1/)
  assert.deepEqual(validateChecklist(many.slice(0, 30)), {})
})

test('checklistBody sends label (trimmed), required and photoRequired only, in order', () => {
  const rows = checklistDraft(saved).map(row => ({ ...row, label: ` ${row.label} ` }))
  assert.deepEqual(checklistBody(rows), { items: [
    { label: 'Kiểm tra gioăng', required: false, photoRequired: false },
    { label: 'Lau khay', required: true, photoRequired: true },
  ] })
  assert.deepEqual(checklistBody([]), { items: [] })
})

test('checklistChanged sees order, text and flag changes but not keys or spaces', () => {
  const rows = checklistDraft(saved)
  assert.equal(checklistChanged(saved, rows), false)
  assert.equal(checklistChanged(saved, rows.map(row => ({ ...row, key: 'other', label: `${row.label}  ` }))), false)
  assert.equal(checklistChanged(saved, moveChecklistItem(rows, 0, 1)), true)
  assert.equal(checklistChanged(saved, rows.map((row, index) => (index ? { ...row, photoRequired: false } : row))), true)
  assert.equal(checklistChanged(saved, rows.slice(1)), true)
  assert.equal(checklistChanged(undefined, []), false)
  assert.equal(checklistChanged([], [newChecklistItem()]), true)
})

test('checklistSummary for the list', () => {
  assert.equal(checklistSummary(undefined), 'Chưa có checklist')
  assert.equal(checklistSummary([]), 'Chưa có checklist')
  assert.equal(checklistSummary(saved), '2 mục · 1 cần ảnh')
  assert.equal(checklistSummary([{ photoRequired: false }]), '1 mục')
})

test('server field errors go to their rows; other errors get the next step', () => {
  assert.deepEqual(checklistFieldErrors({ 'items[2].label': 'size must be between 0 and 200', 'items[0].label': 'must not be blank', items: 'size must be between 0 and 30' }),
    { 'checklist.2': 'Tối đa 200 ký tự.', 'checklist.0': 'Nhập nội dung mục này.', checklist: 'Tối đa 30 mục.' })
  const rows = describeChecklistError(new ApiError(400, 'Bad', { 'items[1].label': 'must not be blank' }))
  assert.ok(rows instanceof ValidationError)
  assert.deepEqual(rows.fieldErrors, { 'checklist.1': 'Nhập nội dung mục này.' })
  assert.match(describeChecklistError(new ApiError(400, 'Bad')).message, /tối đa 30 mục/)
  assert.match(describeChecklistError(new ApiError(403, 'x')).message, /Quản trị viên/)
  assert.match(describeChecklistError(new ApiError(404, 'x')).message, /Tải lại danh sách/)
  const network = new ApiError(0, 'Không thể kết nối')
  assert.equal(describeChecklistError(network), network)
})

test('generatedBeforeCheckIn: only a work order made by this save that is not checked in yet', () => {
  assert.equal(generatedBeforeCheckIn({ generatedWorkOrder: { id: 'w1', code: 'WO-1', status: 'ASSIGNED' } }), 'w1')
  assert.equal(generatedBeforeCheckIn({ generatedWorkOrder: { id: 'w1', status: 'OPEN' } }), 'w1')
  assert.equal(generatedBeforeCheckIn({ generatedWorkOrder: { id: 'w1', status: 'IN_PROGRESS' } }), undefined)
  assert.equal(generatedBeforeCheckIn({ generatedWorkOrder: null }), undefined)
  assert.equal(generatedBeforeCheckIn(null), undefined)
})

test('copyChecklistToWorkOrder gives the generated work order the template once, with its version', async () => {
  const items = [{ label: 'Vệ sinh tủ ngoài', required: true, photoRequired: true }, { label: 'Vệ sinh trong tủ', required: true, photoRequired: false }]
  const sent = []
  let order = { id: 'w1', status: 'ASSIGNED', version: 3, checklist: [] }
  const api = {
    get: async () => order,
    replaceChecklist: async (id, body) => { sent.push([id, body]); order = { ...order, version: 4, checklist: body.items.map((item, index) => ({ ...item, id: `i${index}`, position: index + 1 })) }; return order },
  }
  assert.equal(await copyChecklistToWorkOrder(api, 'w1', items), 'copied')
  assert.deepEqual(sent, [['w1', { version: 3, items }]])
  assert.equal(await copyChecklistToWorkOrder(api, 'w1', items), 'same')
  order = { ...order, status: 'IN_PROGRESS', checklist: [] }
  assert.equal(await copyChecklistToWorkOrder(api, 'w1', items), 'started')
  assert.equal(sent.length, 1)
})

test('BE #164 (PLAN-1): errors of the one-request save land on the checklist row or say what is wrong with a column task', () => {
  const row = planSaveError(new ApiError(400, 'Validation Failed', { 'checklist[1].label': 'must not be blank' }), 'create')
  assert.ok(row instanceof ValidationError)
  assert.deepEqual(Object.keys(row.fieldErrors), [checklistField(1)])
  const task = planSaveError(new ApiError(409, 'TASK_DUPLICATE: two templates', {}, undefined, { code: 'TASK_DUPLICATE' }), 'update', code => (code === 'TASK_DUPLICATE' ? 'Ngăn này đã có việc cùng loại.' : undefined))
  assert.equal(task.message, 'Ngăn này đã có việc cùng loại.')
  const plain = new ApiError(400, 'Validation Failed', { title: 'must not be blank' })
  assert.equal(planSaveError(plain, 'create'), plain)
})
