// ko 19/12/2026: every MAINTENANCE / INCIDENT work order follows the four restock steps (src/admin/ticket-work.ts).
import { test } from 'node:test'
import assert from 'node:assert/strict'
import { TASK_TYPES, taskTypesFor } from '../src/admin/work-order-tasks.ts'
import { checkedInText, checkedOutText, checkoutBlockers, shownWorkStep, taskOutcomeText, usesWorkScreen, workPath, workProgress, workStep, workStepState } from '../src/admin/ticket-work.ts'

const open = { status: 'OPEN' }, done = { status: 'DONE' }

test('the step follows the server: check-in, gates while open or a task is OPEN, results without tasks, else check-out', () => {
  for (const status of ['OPEN', 'ASSIGNED', 'ACCEPTED']) assert.equal(workStep({ status, gatesOpen: 0, running: false, tasks: [] }), 'start', status)
  assert.equal(workStep({ status: 'DONE', gatesOpen: 0, running: false }), 'done')
  assert.equal(workStep({ status: 'CANCELLED', gatesOpen: 0, running: false }), 'done')
  const working = { status: 'IN_PROGRESS', gatesOpen: 0, running: false }
  assert.equal(workStep({ ...working, gatesOpen: 1, tasks: [done] }), 'operate', 'a gate open')
  assert.equal(workStep({ ...working, running: true, tasks: [done] }), 'operate', 'a command running')
  assert.equal(workStep({ ...working, tasks: [open, done] }), 'operate', 'a task still OPEN')
  assert.equal(workStep({ ...working, tasks: [done, { status: 'SKIPPED' }] }), 'checkout')
  assert.equal(workStep({ ...working, tasks: [] }), 'result', 'no column task: the checklist')
})

test('the person moves between steps 2–4, but an open gate keeps them on the gates', () => {
  assert.equal(shownWorkStep('operate', 'checkout'), 'checkout')
  assert.equal(shownWorkStep('operate', 'result', 1), 'operate')
  assert.equal(shownWorkStep('start', 'checkout'), 'start')
  assert.equal(shownWorkStep('done', 'operate'), 'done')
  assert.equal(shownWorkStep('checkout', null), 'checkout')
})

test('F7: the check-in toast says what the machine does now, not what was ticked', () => {
  assert.match(checkedInText('M1', 'MAINTENANCE', false), /đang Bảo trì, kiosk ngừng bán/, 'a jam had stopped it already')
  assert.match(checkedInText('M1', 'ACTIVE', false), /vẫn bán bình thường/)
  assert.match(checkedInText('M1', undefined, true), /đang Bảo trì/, 'no status in the answer: what was asked')
  assert.match(checkedInText('M1', 'INACTIVE', false), /ngừng hoạt động/)
})

test('the check-out toast says the machine sells again only when it does', () => {
  assert.match(checkedOutText('M1', 'ACTIVE'), /đã bán lại/)
  assert.match(checkedOutText('M1', 'MAINTENANCE'), /vẫn đang Bảo trì.*phiếu khác/, 'another work order is being done')
  assert.equal(checkedOutText('M1', undefined), '', 'no status: no claim')
})

test('progress, step marks, path and which work orders use the screen', () => {
  assert.deepEqual(workProgress('result'), { index: 3, total: 4, label: 'Nhập kết quả' })
  assert.deepEqual(workProgress('done'), { index: 4, total: 4, label: 'Đã xong' })
  assert.deepEqual(['start', 'operate', 'result', 'checkout'].map(key => workStepState(key, 'result')), ['done', 'done', 'current', 'todo'])
  assert.equal(workPath('a b'), '/admin/tickets/a%20b/work')
  assert.deepEqual(['MAINTENANCE', 'INCIDENT', 'RESTOCK'].map(type => usesWorkScreen({ type })), [true, true, false])
})

test('check-out waits for every gate closed and every task done or skipped', () => {
  assert.deepEqual(checkoutBlockers([], [done]), [])
  assert.match(checkoutBlockers([], [done], ['B'])[0], /^Ngăn B chưa có hộp ở vị trí bán: quay lại “Thao tác ngăn”, bấm “Đóng tất cả”/)
  const blockers = checkoutBlockers(['A1'], [{ status: 'OPEN', slotCode: 'A2', type: 'REMOVE_JAMMED' }])
  assert.equal(blockers.length, 2)
  assert.match(blockers[0], /Ngăn A1 còn cổng mở/)
  assert.match(blockers[1], /Còn 1 việc chưa xong \(ngăn A2 · rút hộp kẹt/)
})

test('what came of each task, compared with the system', () => {
  assert.equal(taskOutcomeText({ status: 'SKIPPED', skipReason: 'tạo nhầm' }), 'Bỏ qua: tạo nhầm')
  assert.equal(taskOutcomeText({ status: 'OPEN' }), 'Đang mở')
  assert.equal(taskOutcomeText({ status: 'DONE', type: 'GATE_SERVICE' }), 'Đã xong')
  assert.equal(taskOutcomeText({ status: 'DONE', type: 'REMOVE_EXPIRED', reportedCount: 3, expectedCount: 3 }), 'Đã xong · 3 hộp lấy ra')
  assert.equal(taskOutcomeText({ status: 'DONE', type: 'REMOVE_DAMAGED', reportedCount: 2, expectedCount: 5 }), 'Đã xong · 2 hộp hỏng bỏ đi (hệ thống ghi nhận 5, lệch -3)')
})

test('ko 19/12: each kind of work order takes only its own column tasks', () => {
  assert.deepEqual(taskTypesFor('RESTOCK'), ['REMOVE_EXPIRED'])
  assert.deepEqual(taskTypesFor('MAINTENANCE'), ['GATE_SERVICE', 'EMPTY_COLUMN'])
  assert.deepEqual(taskTypesFor('INCIDENT'), ['REMOVE_JAMMED', 'REMOVE_DAMAGED'])
  assert.deepEqual(taskTypesFor(''), TASK_TYPES, 'type not chosen yet')
})

test('ko 19/12: the suggestions fill the restock form; the Admin keeps or changes the lines', async () => {
  const { suggestedPlan } = await import('../src/admin/restock.ts')
  const product = { id: 'p1', name: 'Táo' }
  const plan = suggestedPlan([
    { slotId: 's1', suggestedAction: 'LOAD', suggestedLoadQuantity: 4, expiredCount: 2, currentProduct: product },
    { slotId: 's2', suggestedAction: 'EMPTY_THEN_LOAD', suggestedLoadQuantity: 8, expiredCount: 3, currentProduct: product },
    { slotId: 's3', suggestedAction: 'NONE', currentProduct: product },
    { slotId: 's4', suggestedAction: 'LOAD', suggestedLoadQuantity: 5 },
  ])
  assert.deepEqual(plan.lines.map(line => [line.slotId, line.productId, line.plannedQuantity, line.emptyColumn, line.batchId]), [['s1', 'p1', '4', '', ''], ['s2', 'p1', '8', 'true', '']])
  assert.deepEqual(plan.tasks, [{ slotId: 's1', type: 'REMOVE_EXPIRED' }], 'an emptied column needs no expired-bowl task')
})

test('ko 19/12: a checklist written in the create sheet goes in the PUT body (label, required, photoRequired only)', async () => {
  const { checklistBody, validateChecklist } = await import('../src/admin/maintenance-schedules.ts')
  const items = [{ key: 'a', label: '  Vệ sinh khay nhả hàng ', required: true, photoRequired: false }, { key: 'b', label: 'Chụp ảnh nhiệt độ tủ', required: true, photoRequired: true }]
  assert.deepEqual({ version: 0, ...checklistBody(items) }, { version: 0, items: [
    { label: 'Vệ sinh khay nhả hàng', required: true, photoRequired: false }, { label: 'Chụp ảnh nhiệt độ tủ', required: true, photoRequired: true },
  ] })
  assert.deepEqual(validateChecklist(items), {})
  assert.ok(validateChecklist([{ label: ' ' }])['checklist.0'], 'a blank row must be filled or taken out')
})

test('ko 19/12: step 3 moves on only when the tasks have results and the checklist is done', async () => {
  const { resultBlockers } = await import('../src/admin/ticket-work.ts')
  const none = () => 0, one = () => 1
  const item = { id: 'i1', label: 'Vệ sinh mặt kính máy', required: true, checked: false, photoRequired: true }
  assert.equal(resultBlockers([{ status: 'OPEN', slotCode: 'A1', type: 'REMOVE_DAMAGED' }], [], none).length, 1)
  assert.equal(resultBlockers([], [item], none).length, 2, 'not ticked and no photo')
  assert.equal(resultBlockers([], [{ ...item, checked: true }], none).length, 1, 'ticked but no photo')
  assert.deepEqual(resultBlockers([{ status: 'DONE', slotCode: 'A1', type: 'REMOVE_DAMAGED' }], [{ ...item, checked: true }], one), [])
  assert.deepEqual(resultBlockers([], [{ ...item, required: false, photoRequired: true }], none), [], 'an optional item left alone blocks nothing')
})
