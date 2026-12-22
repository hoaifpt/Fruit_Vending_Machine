// 16/12/2026 manual run (Admin does the job himself, Admin hands it to Staff): toasts that repeated the dialog title,
// alert lines that said the type twice, one button name for two different steps.
import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { toastDetail } from '../src/admin/toast-detail.ts'
import { alertDetailText, alertHeadline } from '../src/admin/alerts.ts'

test('U52/U55: the toast under "Đã <label>" does not repeat the label or the question mark', () => {
  assert.deepEqual(toastDetail(undefined, 'Mở bán lại lô LO-261215-NER4', 'Mở bán lại'), { description: 'Lô LO-261215-NER4' })
  assert.deepEqual(toastDetail(undefined, 'Tạm ngừng bán lô LO-261215-NER4?', 'Tạm ngừng bán lô'), { description: 'LO-261215-NER4' })
  assert.equal(toastDetail(undefined, 'Bỏ phân công phiếu này?', 'Xác nhận'), undefined, 'a question that is not the label says nothing')
  assert.deepEqual(toastDetail(undefined, 'Tạo lô hàng', 'Lưu'), { description: 'Tạo lô hàng' })
  assert.equal(toastDetail(null, 'Tạo lô hàng', 'Tạo lô'), undefined, 'null: no description')
  assert.deepEqual(toastDetail('WO-1 · máy M1', 'x', 'y'), { description: 'WO-1 · máy M1' })
})

test('U64: an alert title that only rewords its type adds nothing', () => {
  assert.equal(alertDetailText({ type: 'PRODUCT_EXPIRED', title: 'Hàng đã hết hạn' }), '')
  assert.equal(alertHeadline({ type: 'PRODUCT_EXPIRED', title: 'Hàng đã hết hạn' }), 'Hộp hết hạn')
  assert.equal(alertHeadline({ type: 'LOW_STOCK', title: 'Sắp hết hàng' }), 'Ngăn sắp hết hàng')
  assert.equal(alertHeadline({ type: 'PRODUCT_EXPIRED', title: 'Ngăn A còn 1 hộp hết hạn' }), 'Hộp hết hạn: Ngăn A còn 1 hộp hết hạn')
  assert.equal(alertHeadline({ type: 'LOW_STOCK' }), 'Ngăn sắp hết hàng', 'no title')
})

test('U62/U58/U63: one name per step, no "Quản trị viên" wording addressed to the admin himself', () => {
  const tasks = readFileSync(new URL('../src/admin/work-order-tasks-parts.tsx', import.meta.url), 'utf8')
  assert.match(tasks, />Nhập số hộp đã lấy ra<\/Button>/)
  assert.doesNotMatch(tasks, />Sang bước tiếp theo<\/Button>/, 'the restock screen keeps that name for its own step')
  const parts = readFileSync(new URL('../src/admin/ticket-parts.tsx', import.meta.url), 'utf8')
  assert.doesNotMatch(parts, /Quản trị viên thấy bạn đã nhận/)
  assert.match(parts, /if \(self\) await workOrdersApi\.accept/, 'U57: assigning yourself accepts in the same step')
  assert.doesNotMatch(readFileSync(new URL('../src/admin/work-order-tasks.ts', import.meta.url), 'utf8'), /Nhờ Quản trị viên thêm việc/)
})
