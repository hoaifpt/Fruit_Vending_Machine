// 16/12/2026: "Tổng quan" showed 4.000 ₫ while four 2.000 ₫ payments succeeded: net sales count delivered orders only.
// The block now also says how much was taken today and how much of it is not a sale (failed dispense, refund).
import test from 'node:test'
import assert from 'node:assert/strict'
import { collectedOf, collectedText, vietnamDayRange, weekDetailText } from '../src/admin/overview.ts'
import { formatMoney } from '../src/lib/format.ts'

test('the Vietnam day as instants for GET /payments', () => {
  assert.deepEqual(vietnamDayRange('2026-12-16'), { createdFrom: '2026-12-15T17:00:00.000Z', createdTo: '2026-12-16T17:00:00.000Z' })
})

test('money taken today: SUCCESS and later REFUNDED payments, not pending or failed ones', () => {
  const payments = [
    { status: 'SUCCESS', amount: 2000 }, { status: 'SUCCESS', amount: 2000 }, { status: 'SUCCESS', amount: 2000 },
    { status: 'REFUNDED', amount: 2000 }, { status: 'PENDING', amount: 5000 }, { status: 'FAILED', amount: 5000 }, { status: 'EXPIRED' },
  ]
  assert.deepEqual(collectedOf(payments), { amount: 8000, count: 4 })
})

test('the line under net sales says what is not a sale', () => {
  assert.equal(collectedText({ amount: 8000, count: 4 }, 4000), `Đã thu ${formatMoney(8000)} · ${formatMoney(4000)} chờ hoặc đã hoàn`)
  assert.equal(collectedText({ amount: 4000, count: 2 }, 4000), `Đã thu ${formatMoney(4000)}`, 'nothing to explain')
})

test('the 7-day line hides zero discounts and refunds', () => {
  assert.equal(weekDetailText({ ordersSold: 2, discounts: 0, deliveredRefunds: 0 }), '2 đơn đã giao')
  assert.equal(weekDetailText({ ordersSold: 12, discounts: 5000, deliveredRefunds: 0 }), `12 đơn đã giao · giảm ${formatMoney(5000)}`)
  assert.equal(weekDetailText({ ordersSold: 12, discounts: 0, deliveredRefunds: 35000 }), `12 đơn đã giao · hoàn ${formatMoney(35000)}`)
})
