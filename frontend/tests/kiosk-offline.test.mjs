import test from 'node:test'
import assert from 'node:assert/strict'
import { ApiError } from '../src/api/client.ts'
import { machineStateOf, stateOfReason } from '../src/kiosk/flow.ts'
import { refusedMachineState } from '../src/kiosk/pairing.ts'

test('BE #151: the catalog reason says why the kiosk cannot sell', () => {
  assert.equal(machineStateOf('ACTIVE', false, 0, 'OFFLINE'), 'offline')
  assert.equal(machineStateOf('ACTIVE', false, 0, 'MAINTENANCE'), 'maintenance')
  assert.equal(machineStateOf('ACTIVE', false, 0, 'INACTIVE'), 'inactive')
  // No reason (older backend) or an unknown one: the machine status explains the refusal, as before.
  assert.equal(machineStateOf('MAINTENANCE', false, 0, null), 'maintenance')
  assert.equal(machineStateOf('ACTIVE', false, 0, 'SOMETHING_NEW'), 'paused')
  // A catalog that sells is never hidden by a stale reason.
  assert.equal(machineStateOf('ACTIVE', true, 2, 'OFFLINE'), null)
  assert.equal(stateOfReason(undefined), null)
})

test('BE #151: an order refused because the machine cannot sell shows the matching screen', () => {
  const refused = (code, params) => new ApiError(409, 'refused', {}, undefined, { code, params })
  assert.equal(refusedMachineState(refused('MACHINE_OFFLINE', { machineCode: 'M1' })), 'offline')
  assert.equal(refusedMachineState(refused('MACHINE_NOT_ACCEPTING_ORDERS', { reason: 'MAINTENANCE' })), 'maintenance')
  assert.equal(refusedMachineState(refused('MACHINE_NOT_ACCEPTING_ORDERS', { reason: 'OFFLINE' })), 'offline')
  assert.equal(refusedMachineState(refused('MACHINE_NOT_ACCEPTING_ORDERS')), 'paused')
  // Other refusals keep their own handling (sold out, order in progress).
  assert.equal(refusedMachineState(refused('KIOSK_ORDER_IN_PROGRESS')), null)
  assert.equal(refusedMachineState(new ApiError(404, 'gone')), null)
  assert.equal(refusedMachineState(new Error('x')), null)
})
