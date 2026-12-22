// Second manual test of Admin/Staff (15/12/2026): the pure rules behind the FE fixes N4, N9, N12b, N12d, N19, N21, N23
// and rule X6a. The screen-only fixes (N1, N2, N5, N6, N12e, N20, N22, N25, N26) are checked on the running app.
import test from 'node:test'
import assert from 'node:assert/strict'
import { blockedText } from '../src/admin/work-order-tasks.ts'
import { restockSummaryText } from '../src/admin/restock.ts'
import { alertDetailText, alertHeadline, alertText } from '../src/admin/alerts.ts'
import { activeFirst } from '../src/admin/maintenance-schedules.ts'
import { PHONE_INVALID, isPhone, validateCreateUser, validateUpdateUser } from '../src/admin/users.ts'
import { TICKET_NOT_FOUND, ticketNotFoundText } from '../src/admin/tickets.ts'
import { reasonText } from '../src/admin/inventory-history.ts'

test('N21: a column task blocked by another open lower gate or old firmware is said in words', () => {
  assert.match(blockedText('GATES_OPEN'), /^Một ngăn khác của máy đang mở cổng dưới/)
  assert.match(blockedText('FIRMWARE_UNSUPPORTED'), /^Phần mềm trên máy chưa hỗ trợ lệnh này/)
  assert.doesNotMatch(blockedText('GATES_OPEN'), /Máy chủ báo/)
})

test('N4: nothing loaded yet is not a variance', () => {
  assert.equal(restockSummaryText({ lines: 2, plannedTotal: 12, loadedTotal: 0, varianceLines: 2 }, false), 'Phiếu nạp 2 dòng, kế hoạch 12 hộp, chưa nạp hộp nào.')
  assert.equal(restockSummaryText({ lines: 2, plannedTotal: 12, loadedTotal: 11, varianceLines: 1 }, false), 'Phiếu nạp 2 dòng, kế hoạch 12 hộp, đã nạp 11 hộp, 1 dòng lệch kế hoạch.')
  assert.equal(restockSummaryText({ lines: 1, plannedTotal: 6, loadedTotal: 0, varianceLines: 1 }, true), 'Phiếu nạp 1 dòng, kế hoạch 6 hộp, đã nạp 0 hộp, 1 dòng lệch kế hoạch.', 'closed: the gap is real')
  assert.match(restockSummaryText({ lines: 0 }, false), /chưa có dòng nạp/)
})

test('N23: an alert title does not repeat its type, and machine codes are in words', () => {
  assert.equal(alertHeadline({ type: 'HARDWARE_FAULT', title: 'Lỗi phần cứng: CONTROLLER_FAULT' }), 'Lỗi phần cứng: Bộ điều khiển nhả hàng báo lỗi')
  assert.equal(alertHeadline({ type: 'DISPENSE_FAILED', title: 'Nhả hàng thất bại' }), 'Nhả hàng thất bại')
  assert.equal(alertDetailText({ type: 'DISPENSE_FAILED', title: 'Nhả hàng thất bại' }), '')
  assert.equal(alertHeadline({ type: 'HIGH_TEMPERATURE', title: 'Nhiệt độ quá cao' }), 'Nhiệt độ cao: Nhiệt độ quá cao')
  assert.equal(alertText('Máy FV-DEV-002 nhả lỗi: NO_BOWL_DETECTED'), 'Máy FV-DEV-002 nhả lỗi: cảm biến không thấy hộp rơi xuống')
  assert.equal(alertText('Ngăn A máy FV-01 còn 2/10 tô Xoài, đề xuất nạp 8 tô'), 'Ngăn A máy FV-01 còn 2/10 hộp Xoài, đề xuất nạp 8 hộp', '"hộp", never "tô"')
  assert.equal(alertText('UNKNOWN_CODE_X lạ'), 'UNKNOWN_CODE_X lạ', 'an unknown code stays as it is')
  assert.equal(alertText('Tôm tô'), 'Tôm hộp', 'only the word "tô"')
})

test('N9: plans that are on come before switched-off ones, keeping the backend order', () => {
  const plans = [{ id: 'a', active: false }, { id: 'b', active: true }, { id: 'c', active: false }, { id: 'd', active: true }]
  assert.deepEqual(activeFirst(plans).map(plan => plan.id), ['b', 'd', 'a', 'c'])
})

test('N12b: a phone number must look like one', () => {
  for (const phone of ['0901234567', '+84 901 234 567', '090-123-4567', '0901.234.567']) assert.ok(isPhone(phone), phone)
  for (const phone of ['12', 'abc', '0901x', '+', '1234567890123456', '84901234567', '+1 202 555 0100', '09012345']) assert.ok(!isPhone(phone), phone)
  assert.equal(validateCreateUser({ email: 'a@b.vn', password: 'mat-khau-du-dai', fullName: 'A', phone: '12' }).phone, PHONE_INVALID)
  assert.equal(validateUpdateUser({ fullName: 'A', phone: '' }).phone, undefined, 'phone stays optional')
})

test('N12d: an admin is not told a missing work order may be someone else’s', () => {
  assert.doesNotMatch(ticketNotFoundText(true), /giao cho bạn/)
  assert.equal(ticketNotFoundText(false), TICKET_NOT_FOUND)
})

test('N19: the reason of a box taken out is in words', () => {
  assert.equal(reasonText('RESTOCK'), 'Xả ngăn để nạp hàng mới')
  assert.equal(reasonText('EXPIRED'), 'Hộp hết hạn')
  assert.equal(reasonText('Khách làm rơi'), 'Khách làm rơi', 'free text kept')
})
