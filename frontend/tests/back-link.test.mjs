// 16/12/2026: "← Danh sách …" always opened the fixed list, not the screen the user came from (an order opened from a
// customer report went back to the order list). Within the app it now returns one step; opened directly, to the list.
import test from 'node:test'
import assert from 'node:assert/strict'
import { backLink, contextBackLink } from '../src/lib/back-link.ts'

const ORDERS = { to: '/admin/orders', label: 'Danh sách đơn hàng' }

test('opened directly (new tab, shared link): the fixed list', () => {
  assert.deepEqual(backLink(ORDERS, undefined), { ...ORDERS, history: false })
})

test('opened from another detail page: back to that page, named after it', () => {
  assert.deepEqual(backLink(ORDERS, '/admin/customer-reports/c07f95f3'), { to: '/admin/customer-reports/c07f95f3', label: 'Phản ánh', history: true })
  assert.deepEqual(backLink(ORDERS, '/admin/payments/abc?x=1'), { to: '/admin/payments/abc?x=1', label: 'Thanh toán', history: true })
})

test('opened from a list: back to that list with its filters', () => {
  assert.deepEqual(backLink(ORDERS, '/admin/orders?status=DISPENSE_FAILED&page=2'), { to: '/admin/orders?status=DISPENSE_FAILED&page=2', label: 'Danh sách đơn hàng', history: true })
  assert.deepEqual(backLink(ORDERS, '/admin/refunds?orderId=1'), { to: '/admin/refunds?orderId=1', label: 'Hoàn tiền', history: true })
  assert.deepEqual(backLink(ORDERS, '/admin/overview'), { to: '/admin/overview', label: 'Tổng quan', history: true })
})

test('an unknown screen is still a step back', () => {
  assert.equal(backLink(ORDERS, '/admin/something/1').label, 'Trang trước')
})

test('a list opened from a detail page for one thing gets a back link to that page', () => {
  assert.deepEqual(contextBackLink('/admin/refunds?orderId=1', '/admin/orders/1'), { to: '/admin/orders/1', label: 'Đơn hàng', history: true })
  assert.deepEqual(contextBackLink('/admin/refunds?orderId=1&workOrderId=2', '/admin/customer-reports/9'), { to: '/admin/customer-reports/9', label: 'Phản ánh', history: true })
  assert.deepEqual(contextBackLink('/admin/inventory?machineId=1', '/admin/orders/5'), { to: '/admin/orders/5', label: 'Đơn hàng', history: true })
})

test('a list opened from the menu, from another list or directly has no back link', () => {
  assert.equal(contextBackLink('/admin/refunds', '/admin/orders/1'), undefined)
  assert.equal(contextBackLink('/admin/refunds?view=pending', '/admin/overview'), undefined)
  assert.equal(contextBackLink('/admin/refunds?orderId=1', undefined), undefined)
})
