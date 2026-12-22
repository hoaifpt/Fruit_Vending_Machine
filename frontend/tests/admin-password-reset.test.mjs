import test from 'node:test'
import assert from 'node:assert/strict'
import { ApiError, configureClient } from '../src/api/client.ts'
import { authApi, usersApi } from '../src/api/resources.ts'
import { createMockFetcher, parseSelection } from '../src/api/mock/fetcher.ts'
import { MOCK_ACCOUNTS, MOCK_PASSWORDS } from '../src/api/mock/seed.ts'
import { RESET_METHODS, canResetPassword, describeResetError } from '../src/admin/users.ts'

const ME = { id: '11000000-0000-0000-0000-000000000001', email: 'admin@freshvend.test' }
const user = (patch = {}) => ({ id: '10000000-0000-0000-0000-000000000009', email: 'x@freshvend.test', status: 'ACTIVE', ...patch })
const refused = (status, code) => new ApiError(status, `${code}: refused`, {}, undefined, { code })

test('BE #160: the reset is offered for someone else who is not INACTIVE', () => {
  assert.equal(canResetPassword(user(), ME), true)
  assert.equal(canResetPassword(user({ status: 'LOCKED' }), ME), true)
  assert.equal(canResetPassword(user({ status: 'INACTIVE' }), ME), false)
  assert.equal(canResetPassword(user({ id: ME.id }), ME), false)
  assert.deepEqual(RESET_METHODS.map(item => item.method), ['TEMPORARY', 'EMAIL'])
})

test('BE #160: refused resets are explained in Vietnamese with what to do', () => {
  assert.match(describeResetError(refused(400, 'SELF_PASSWORD_RESET')).message, /Đổi mật khẩu/)
  assert.match(describeResetError(refused(409, 'USER_INACTIVE')).message, /Mở lại tài khoản/)
  assert.match(describeResetError(refused(409, 'MAIL_NOT_CONFIGURED')).message, /Tạo mật khẩu tạm/)
  assert.match(describeResetError(new ApiError(404, 'not found')).message, /Không tìm thấy/)
  const other = new ApiError(500, 'x')
  assert.equal(describeResetError(other), other)
})

test('BE #160: the mock gives a temporary password once, or the end of the emailed link', async () => {
  const state = { token: null }
  const fetcher = createMockFetcher(parseSelection('all'), { getSearch: () => '', now: () => Date.now(), realFetch: async () => { throw new Error('no network') } })
  configureClient({ baseUrl: '', fetcher, getToken: () => state.token, onUnauthorized: () => {} })
  state.token = (await authApi.login({ email: MOCK_ACCOUNTS.admin, password: MOCK_PASSWORDS.admin })).accessToken
  const all = (await usersApi.list({ size: 100 })).content
  const staff = all.find(row => row.email === MOCK_ACCOUNTS.staff)
  const temporary = await usersApi.resetPassword(staff.id, 'TEMPORARY')
  assert.equal(temporary.method, 'TEMPORARY')
  assert.ok(temporary.temporaryPassword && temporary.temporaryPassword.length >= 12)
  const email = await usersApi.resetPassword(staff.id, 'EMAIL')
  assert.ok(Date.parse(email.expiresAt) > Date.now())
  const me = all.find(row => row.email === MOCK_ACCOUNTS.admin)
  await assert.rejects(usersApi.resetPassword(me.id, 'EMAIL'), error => error instanceof ApiError && error.status === 400)
})
