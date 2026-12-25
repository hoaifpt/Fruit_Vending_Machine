import test from 'node:test'
import assert from 'node:assert/strict'
import { ApiError, configureClient } from '../src/api/client.ts'
import { CHECK_FIELDS, ValidationError, describeFormFailure } from '../src/admin/form-error.ts'
import { authApi, machinesApi, slotsApi } from '../src/api/resources.ts'
import { createMockFetcher, parseSelection } from '../src/api/mock/fetcher.ts'
import { MOCK_ACCOUNTS, MOCK_PASSWORDS } from '../src/api/mock/seed.ts'
import {
  MACHINE_CONFLICT, MACHINE_NOT_FOUND, MACHINE_SORT, NEW_MACHINE, REGISTER_CONFLICT, THRESHOLD_ORDER, UNKNOWN_FIELD, createMachineBody, describeSaveError, registeredText, slotCountHint,
  lastContact, machineListQuery, machineValues, parseThreshold, readMachineFilters, saleState, translateFieldError, updateMachineBody, validateMachine,
} from '../src/admin/machines.ts'

const values = (patch = {}) => ({ ...NEW_MACHINE, name: '  Máy sảnh A ', location: ' Tòa A, tầng trệt ', slotCapacity: ' 6 ', ...patch })
const at = '2026-11-09T06:05:00Z'

test('URL filters: only contract values reach the API, sort falls back to createdAt,desc', () => {
  const filters = readMachineFilters(new URLSearchParams('status=MAINTENANCE&search=%20campus%20&sort=location,desc&page=3'))
  assert.deepEqual(filters, { status: 'MAINTENANCE', search: 'campus', sort: { field: 'location', direction: 'desc' }, page: 3 })
  assert.deepEqual(machineListQuery(filters, 20), { page: 3, size: 20, status: 'MAINTENANCE', search: 'campus', sort: 'location,desc' })

  const junk = readMachineFilters(new URLSearchParams('status=ONLINE&sort=lastSeenAt,desc&page=-2'))
  assert.deepEqual(junk, { status: '', search: '', sort: { field: 'createdAt', direction: 'desc' }, page: 0 })
  assert.deepEqual(machineListQuery(junk, 20), { page: 0, size: 20, status: undefined, search: undefined, sort: 'createdAt,desc' })
  assert.equal(readMachineFilters(new URLSearchParams(`search=${'a'.repeat(250)}`)).search.length, 200)
  assert.deepEqual(MACHINE_SORT.fields, ['id', 'code', 'name', 'location', 'status', 'createdAt', 'updatedAt'])
})

test('sale state: only ACTIVE sells; INACTIVE/MAINTENANCE say why and what to do next, per role', () => {
  const base = { lastSeenAt: null, createdAt: at, updatedAt: at }
  const active = saleState({ ...base, status: 'ACTIVE' }, true)
  assert.equal(active.selling, true)
  assert.equal(active.next, '')
  assert.equal(active.summary, 'Đang mở bán (kiosk nhận đơn khi có hàng).')

  const fresh = saleState({ ...base, status: 'INACTIVE' }, true)
  assert.deepEqual([fresh.selling, fresh.reason], [false, 'new'])
  assert.match(fresh.summary, /^Ngừng bán: mới đăng ký/)
  assert.match(fresh.next, /khóa kiosk/)
  assert.match(saleState({ ...base, status: 'INACTIVE' }, false).next, /Quản trị viên/)

  const turnedOff = saleState({ ...base, status: 'INACTIVE', updatedAt: '2026-11-10T01:00:00Z' }, true)
  assert.deepEqual([turnedOff.selling, turnedOff.reason], [false, 'inactive'])
  assert.match(turnedOff.summary, /^Ngừng bán: quản trị viên đang để máy tắt/)
  assert.equal(turnedOff.next, 'Bật Hoạt động trong chi tiết máy khi máy sẵn sàng.')
  assert.equal(saleState({ ...base, status: 'INACTIVE', lastSeenAt: at }, true).reason, 'inactive', 'a machine that has connected is not "new"')

  const maintenance = saleState({ ...base, status: 'MAINTENANCE' }, false)
  assert.deepEqual([maintenance.selling, maintenance.reason], [false, 'maintenance'])
  assert.match(maintenance.summary, /bảo trì/)
  assert.match(maintenance.next, /quản trị viên/)
})

test('sale state ignores connectivity: last contact is separate text in Asia/Ho_Chi_Minh, never an online/offline guess', () => {
  assert.equal(saleState({ status: 'ACTIVE', lastSeenAt: null, createdAt: at, updatedAt: at }, true).selling, true)
  assert.equal(lastContact({ lastSeenAt: null }), 'Chưa từng kết nối')
  assert.equal(lastContact({ lastSeenAt: at }), '09/11/2026 13:05')
})

test('threshold input: plain or comma decimals, ≤ 2 decimals, within bounds, never rounded', () => {
  assert.deepEqual(parseThreshold('2', -100, 100), { ok: true, value: 2 })
  assert.deepEqual(parseThreshold(' -2,5 ', -100, 100), { ok: true, value: -2.5 })
  assert.deepEqual(parseThreshold('8.25', -100, 100), { ok: true, value: 8.25 })
  assert.deepEqual(parseThreshold('−4', -100, 100), { ok: true, value: -4 })
  assert.deepEqual(parseThreshold('-0', -100, 100), { ok: true, value: 0 })
  assert.equal(parseThreshold('', 0, 100).ok, false)
  assert.match(parseThreshold('abc', 0, 100).message, /Chỉ nhập số/)
  assert.match(parseThreshold('1e2', 0, 100).message, /Chỉ nhập số/)
  assert.match(parseThreshold('2,555', 0, 100).message, /2 chữ số thập phân/)
  assert.match(parseThreshold('101', 0, 100).message, /từ 0 đến 100/)
  assert.match(parseThreshold('-1', 0, 100).message, /từ 0 đến 100/)
})

test('validation: required fields, limits, and each minimum strictly below its maximum', () => {
  assert.deepEqual(validateMachine(values()), {})
  const errors = validateMachine(values({ name: '', location: '  ', maxTemperature: 'x' }))
  assert.deepEqual(Object.keys(errors).sort(), ['location', 'maxTemperature', 'name'])
  for (const slotCount of ['', '0', '27', '1.5', 'hai']) assert.deepEqual(Object.keys(validateMachine(values({ slotCount }))), ['slotCount'], slotCount)
  for (const slotCount of ['1', ' 26 ']) assert.deepEqual(validateMachine(values({ slotCount })), {})
  for (const slotCapacity of ['', '0', '1.5', 'sáu']) assert.deepEqual(Object.keys(validateMachine(values({ slotCapacity }))), ['slotCapacity'], slotCapacity)
  assert.ok(validateMachine(values({ name: 'x'.repeat(201) })).name)
  assert.ok(validateMachine(values({ location: 'x'.repeat(501) })).location)
  assert.deepEqual(validateMachine(values({ location: 'x'.repeat(500) })), {})
  assert.deepEqual(validateMachine(values({ minTemperature: '8', maxTemperature: '8' })),
    { minTemperature: 'Phải nhỏ hơn nhiệt độ tối đa.' })
  assert.match(validateMachine(values({ minTemperature: '-101' })).minTemperature, /-100 đến 100/)
})

test('columns: which letters come with the machine, and which ones do not sell yet', () => {
  assert.equal(slotCountHint('2'), '')
  assert.equal(slotCountHint('x'), '')
  assert.match(slotCountHint('3'), /^Ngăn C chưa bán được/)
  assert.match(slotCountHint('26'), /^Ngăn C đến Z chưa bán được/)
  const text = slotCount => registeredText('FV-261223-K7QF', { slotCount, slotCapacity: ' 6 ' })
  assert.equal(text('1'), 'Mã máy FV-261223-K7QF, có ngăn A chứa 6 hộp.')
  assert.equal(text('2'), 'Mã máy FV-261223-K7QF, có ngăn A và B, mỗi ngăn 6 hộp.')
  assert.equal(text('4'), 'Mã máy FV-261223-K7QF, có ngăn A đến D, mỗi ngăn 6 hộp.')
})

test('create body: no code (the server generates it) and no status, the number of columns and their capacity', () => {
  const body = createMachineBody(values({ minTemperature: '1,5', maxTemperature: '8.25' }))
  assert.deepEqual(body, { name: 'Máy sảnh A', location: 'Tòa A, tầng trệt', minTemperature: 1.5, maxTemperature: 8.25, slotCount: 2, slotCapacity: 6 })
  assert.equal('status' in body || 'code' in body, false)
  assert.throws(() => createMachineBody(values({ minTemperature: '9' })), ValidationError)
})

test('save errors: a 409 of POST /machines (the generated code met another) asks to try again', () => {
  for (const message of ['Machine code is already in use', 'Request conflicts with existing data']) {
    const described = describeSaveError(new ApiError(409, message))
    assert.equal(describeFormFailure(described).message, REGISTER_CONFLICT)
  }
  const server = new ApiError(500, 'boom')
  assert.equal(describeSaveError(server), server)

  const invalid = describeSaveError(new ApiError(400, 'Validation Failed', { name: 'must not be blank', location: 'size must be between 1 and 500', minTemperature: 'must be greater than or equal to -100', maxTemperature: 'must be less than or equal to 100' }))
  assert.deepEqual(invalid.fieldErrors, { name: 'Không được để trống.', location: 'Tối đa 500 ký tự.', minTemperature: 'Phải lớn hơn hoặc bằng -100.', maxTemperature: 'Phải nhỏ hơn hoặc bằng 100.' })
  assert.equal(translateFieldError('numeric value out of bounds (<3 digits>.<2 digits> expected)'), 'Tối đa 2 chữ số thập phân.')

  const order = describeSaveError(new ApiError(400, 'Minimum environmental thresholds must be strictly below maximum thresholds'))
  assert.ok(order instanceof ApiError)
  assert.equal(order.message, THRESHOLD_ORDER)

  const extra = describeSaveError(new ApiError(400, 'Unknown request field'))
  assert.ok(extra instanceof ApiError)
  assert.equal(extra.message, UNKNOWN_FIELD)
  assert.deepEqual(describeFormFailure(extra), { message: UNKNOWN_FIELD })
  const other = new ApiError(400, 'Something else')
  assert.equal(describeSaveError(other), other)

  const unknown = describeSaveError(new ApiError(400, 'Validation Failed', { status: 'Unknown field' }))
  assert.ok(unknown instanceof ApiError)
  assert.match(describeFormFailure(unknown).message, /status: Unknown field/)
  assert.equal(describeFormFailure(unknown).fieldErrors, undefined)
})

test('edit: form starts from the machine (Vietnamese decimals), code not checked, PUT body has only the four contract fields', () => {
  const machine = { name: 'Máy A', location: null, minTemperature: 2.5, maxTemperature: 8.25 }
  const start = machineValues(machine)
  assert.deepEqual(start, { name: 'Máy A', location: '', slotCount: '', slotCapacity: '', minTemperature: '2,5', maxTemperature: '8,25' })
  assert.deepEqual(validateMachine({ ...start, location: 'Tòa A' }, 'edit'), {}, 'the columns are not part of editing')
  assert.ok(validateMachine(start).slotCount, 'registering requires them')
  const body = updateMachineBody({ ...start, location: ' Tòa A ', name: ' Máy A2 ' })
  assert.deepEqual(body, { name: 'Máy A2', location: 'Tòa A', minTemperature: 2.5, maxTemperature: 8.25 })
  assert.equal('code' in body || 'status' in body || 'lastSeenAt' in body, false)
  assert.throws(() => updateMachineBody({ ...start, location: 'Tòa A', minTemperature: '9' }), ValidationError)
})

test('edit errors: 400 min ≥ max without field errors is a Vietnamese form message; 409/404 are Vietnamese, never under the code', () => {
  const order = describeSaveError(new ApiError(400, 'Minimum environmental thresholds must be strictly below maximum thresholds'), 'edit')
  assert.ok(order instanceof ApiError)
  assert.deepEqual(describeFormFailure(order), { message: THRESHOLD_ORDER })
  const conflict = describeSaveError(new ApiError(409, 'Request conflicts with existing data'), 'edit')
  assert.ok(conflict instanceof ApiError && !(conflict instanceof ValidationError))
  assert.equal(describeFormFailure(conflict).message, MACHINE_CONFLICT)
  assert.equal(describeFormFailure(conflict).fieldErrors, undefined)
  assert.equal(describeSaveError(new ApiError(404, 'Không tìm thấy dữ liệu yêu cầu.'), 'edit').message, MACHINE_NOT_FOUND)
  const fields = describeSaveError(new ApiError(400, 'Validation Failed', { maxTemperature: 'must be less than or equal to 100' }), 'edit')
  assert.deepEqual(fields.fieldErrors, { maxTemperature: 'Phải nhỏ hơn hoặc bằng 100.' })
})

test('mock /machines follows the contract: filters, sort, registration INACTIVE, 409 duplicate code, staff read-only', async () => {
  let token = null
  const fetcher = createMockFetcher(parseSelection('all'), { getSearch: () => '', now: () => Date.now(), realFetch: async () => { throw new Error('no network') } })
  configureClient({ baseUrl: '', fetcher, getToken: () => token, onUnauthorized: () => {} })
  token = (await authApi.login({ email: MOCK_ACCOUNTS.admin, password: MOCK_PASSWORDS.admin })).accessToken
  const all = await machinesApi.list({ size: 100 })
  assert.deepEqual(new Set(all.content.map(row => row.status)), new Set(['ACTIVE', 'INACTIVE', 'MAINTENANCE']), 'the seed shows every status')
  assert.deepEqual((await machinesApi.list({ status: 'MAINTENANCE' })).content.map(row => row.code), ['DEV-MACHINE-02'])
  assert.deepEqual((await machinesApi.list({ search: 'warehouse' })).content.map(row => row.code), ['DEV-MACHINE-03'])
  const codes = (await machinesApi.list({ sort: 'code,desc', size: 100 })).content.map(row => row.code)
  assert.deepEqual(codes, [...codes].sort().reverse())

  await assert.rejects(machinesApi.create({ ...createMachineBody(values()), location: 'x'.repeat(501) }), error => error.status === 400 && !!error.fieldErrors.location)
  await assert.rejects(machinesApi.create({ ...createMachineBody(values()), status: 'ACTIVE' }), error => error.status === 400)
  // min ≥ max passes bean validation and is refused by the service: a plain 400 without field errors, as the backend does.
  await assert.rejects(machinesApi.create({ ...createMachineBody(values()), minTemperature: 8, maxTemperature: 8 }), error => {
    const described = describeSaveError(error)
    return error.status === 400 && Object.keys(error.fieldErrors).length === 0 && described instanceof ApiError && described.message === THRESHOLD_ORDER
  })
  const created = await machinesApi.create(createMachineBody(values({ slotCount: '4', location: 'x'.repeat(500) })))
  assert.match(created.code, /^FV-\d{6}-[0-9A-Z]{4}$/)
  assert.deepEqual((await slotsApi.list(created.id, { sort: 'slotCode,asc' })).content.map(slot => [slot.slotCode, slot.capacity, slot.status]), [['A', 6, 'ACTIVE'], ['B', 6, 'ACTIVE'], ['C', 6, 'INACTIVE'], ['D', 6, 'INACTIVE']])
  assert.equal(created.status, 'INACTIVE')
  assert.equal(created.lastSeenAt, null)
  assert.equal(saleState(created, true).reason, 'new')

  token = (await authApi.login({ email: MOCK_ACCOUNTS.staff, password: MOCK_PASSWORDS.staff })).accessToken
  await assert.doesNotReject(machinesApi.list({}))
  await assert.rejects(machinesApi.create(createMachineBody(values())), error => error.status === 403)
})
