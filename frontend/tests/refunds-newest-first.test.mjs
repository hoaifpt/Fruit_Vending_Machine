// "Cần hoàn tiền" newest first: the backend list is oldest first with no sort parameter, so the screen reads it from the end.
import test from 'node:test'
import assert from 'node:assert/strict'
import { newestFirstCandidates } from '../src/admin/refunds.ts'

function backend(total) {
  const rows = Array.from({ length: total }, (_, index) => ({ paymentId: `p${index}` })) // oldest first
  const calls = []
  const fetchPage = async query => {
    calls.push(query)
    const start = query.page * query.size
    return { content: rows.slice(start, start + query.size), page: query.page, size: query.size, totalElements: total, totalPages: Math.ceil(total / query.size) }
  }
  return { fetchPage, calls }
}

test('page 0 holds the newest rows, the last page the oldest', async () => {
  const { fetchPage } = backend(45)
  const first = await newestFirstCandidates(fetchPage, { page: 0, size: 20, type: 'LATE_PAYMENT' })
  assert.deepEqual(first.content.map(row => row.paymentId).slice(0, 3), ['p44', 'p43', 'p42'])
  assert.equal(first.content.length, 20)
  assert.equal(first.totalPages, 3)
  const last = await newestFirstCandidates(fetchPage, { page: 2, size: 20 })
  assert.deepEqual(last.content.map(row => row.paymentId), ['p4', 'p3', 'p2', 'p1', 'p0'])
})

test('a page across two backend pages of 100, filters kept, empty list and past the end', async () => {
  const { fetchPage, calls } = backend(130)
  const page = await newestFirstCandidates(fetchPage, { page: 1, size: 20, machineId: 'm' })
  assert.deepEqual(page.content.map(row => row.paymentId), Array.from({ length: 20 }, (_, i) => `p${109 - i}`))
  assert.ok(calls.every(call => call.machineId === 'm'))
  const across = await newestFirstCandidates(fetchPage, { page: 1, size: 25 })
  assert.deepEqual([across.content[0].paymentId, across.content[24].paymentId], ['p104', 'p80'])
  assert.deepEqual((await newestFirstCandidates(backend(0).fetchPage, { page: 0, size: 20 })).content, [])
  assert.deepEqual((await newestFirstCandidates(fetchPage, { page: 9, size: 20 })).content, [])
})
