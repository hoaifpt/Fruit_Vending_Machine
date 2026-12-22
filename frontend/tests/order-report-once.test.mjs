import test from 'node:test'
import assert from 'node:assert/strict'
import { ApiError } from '../src/api/client.ts'
import { orderReportForm } from '../src/api/resources.ts'
import { describeIncidentError } from '../src/features/incident/incident.ts'

test('BE #164: one report per order, the form says which report the order already has', () => {
  const flat = { machineCode: 'M1', orderCode: 'ORD-1', amount: 2000, types: ['PAID_NOT_RECEIVED'], existingReportCode: 'RPT-20261216-K7QF' }
  assert.equal(orderReportForm(flat).existingReportCode, 'RPT-20261216-K7QF')
  assert.equal(orderReportForm({ ...flat, existingReportCode: null }).existingReportCode, null)
})

test('BE #164: a second submission (409 REPORT_ALREADY_EXISTS) shows the report, other 409s stay form errors', () => {
  const exists = new ApiError(409, 'REPORT_ALREADY_EXISTS: the order already has report RPT-1', {}, undefined, { code: 'REPORT_ALREADY_EXISTS', params: { reportCode: 'RPT-1' } })
  assert.equal(describeIncidentError(exists).reported, 'RPT-1')
  const other = describeIncidentError(new ApiError(409, 'conflict', {}, undefined, { code: 'SOMETHING' }))
  assert.equal(other.reported, undefined)
  assert.ok(other.message)
})
