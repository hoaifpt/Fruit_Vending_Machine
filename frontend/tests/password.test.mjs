import test from 'node:test'
import assert from 'node:assert/strict'
import { ApiError, configureClient } from '../src/api/client.ts'
import { authApi } from '../src/api/resources.ts'
import { createMockFetcher, parseSelection } from '../src/api/mock/fetcher.ts'
import { mockResetToken } from '../src/api/mock/handlers.ts'
import { createStore, MOCK_ACCOUNTS, MOCK_PASSWORDS } from '../src/api/mock/seed.ts'
import { describePasswordFailure, FORGOT_SENT, forgotFailureText, RESET_LINK_INVALID, takeResetToken, validateNewPassword, validateResetEmail } from '../src/features/auth/password.ts'
import { jsonResponse } from './helpers.mjs'

test('BE #141/#143: the new password is checked before sending (length, 72 bytes, copy, differs from the current one)', () => {
  assert.deepEqual(validateNewPassword('', '', ''), { currentPassword: 'Nhập mật khẩu hiện tại.', newPassword: 'Nhập mật khẩu mới.', confirmNewPassword: 'Nhập lại mật khẩu mới.' })
  assert.match(validateNewPassword('short', 'short').newPassword, /ít nhất 12 ký tự/)
  assert.match(validateNewPassword('ằ'.repeat(30), 'ằ'.repeat(30)).newPassword, /72 byte/)
  assert.equal(validateNewPassword('a long password', 'a long passw0rd').confirmNewPassword, 'Hai mật khẩu mới chưa khớp nhau.')
  assert.equal(validateNewPassword('the same password', 'the same password', 'the same password').newPassword, 'Mật khẩu mới phải khác mật khẩu hiện tại.')
  assert.deepEqual(validateNewPassword(' spaces count ', ' spaces count ', 'old one'), {})
})

test('server answers by code: field errors beside the fields, 429 with the wait, an invalid link explained', () => {
  const fields = new ApiError(400, 'Validation Failed', { currentPassword: 'wrong', newPassword: 'x' }, undefined, { code: 'VALIDATION_FAILED', fieldCodes: { currentPassword: 'CURRENT_PASSWORD_WRONG', newPassword: 'PASSWORD_UNCHANGED' } })
  assert.deepEqual(describePasswordFailure(fields, 'change'), { message: '', fieldErrors: { currentPassword: 'Mật khẩu hiện tại không đúng.', newPassword: 'Mật khẩu mới phải khác mật khẩu hiện tại.' } })
  assert.match(describePasswordFailure(new ApiError(429, 'x', {}, 120, { code: 'TOO_MANY_ATTEMPTS' }), 'change').message, /quá nhiều lần\. Chờ 2 phút/)
  assert.equal(describePasswordFailure(new ApiError(400, 'x', {}, undefined, { code: 'INVALID_RESET_TOKEN' }), 'reset').message, RESET_LINK_INVALID)
  assert.match(forgotFailureText(new ApiError(429, 'x', {}, 30)), /Chờ 30 giây/)
  assert.equal(validateResetEmail('  '), 'Nhập email của tài khoản.')
  assert.match(validateResetEmail('no-at-sign'), /định dạng/)
  assert.equal(validateResetEmail('staff@example.vn'), undefined)
})

test('the reset token is read from ?token= only when it looks like one', () => {
  assert.equal(takeResetToken('?token=AbC_def-0123456789xyz'), 'AbC_def-0123456789xyz')
  assert.equal(takeResetToken('?token=short'), '')
  assert.equal(takeResetToken('?token=<script>alert(1)</script>xxxxxxx'), '')
  assert.equal(takeResetToken(''), '')
  assert.match(FORGOT_SENT, /Nếu email này có tài khoản/)
})

test('mock: change password, forgot (always 202), verify and reset, refresh rotation and reuse', async () => {
  const state = { token: null, clock: Date.now() }
  const store = { value: createStore(state.clock) }
  const fetcher = createMockFetcher(parseSelection('all'), { getSearch: () => '', now: () => state.clock, initialStore: store.value })
  configureClient({ baseUrl: '', fetcher, getToken: () => state.token, onUnauthorized: () => {} })
  const signed = await authApi.login({ email: MOCK_ACCOUNTS.staff, password: MOCK_PASSWORDS.staff })
  assert.equal(signed.expiresIn, 900)
  assert.ok(signed.refreshToken && Date.parse(signed.refreshExpiresAt) > Date.now())
  state.token = signed.accessToken

  // Refresh rotates; the old refresh token used again ends the whole session.
  const call = async (path, body) => fetcher(`/api/v1${path}`, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) })
  const rotated = await (await call('/auth/refresh', { refreshToken: signed.refreshToken })).json()
  assert.notEqual(rotated.data.refreshToken, signed.refreshToken)
  assert.equal((await call('/auth/refresh', { refreshToken: signed.refreshToken })).status, 401)
  assert.equal((await call('/auth/refresh', { refreshToken: rotated.data.refreshToken })).status, 401, 'reuse revoked the family')

  await assert.rejects(authApi.changePassword({ currentPassword: 'wrong', newPassword: 'a new long password', confirmNewPassword: 'a new long password' }),
    error => error.status === 400 && 'currentPassword' in error.fieldErrors)
  const changed = await authApi.changePassword({ currentPassword: MOCK_PASSWORDS.staff, newPassword: 'a new long password', confirmNewPassword: 'a new long password' })
  assert.ok(changed.accessToken && changed.refreshToken)
  await assert.rejects(authApi.login({ email: MOCK_ACCOUNTS.staff, password: MOCK_PASSWORDS.staff }), error => error.status === 401)

  // Forgot: the same 202 for an unknown email; the link of a known one resets the password once.
  assert.equal(await authApi.forgotPassword({ email: 'nobody@example.test' }) ?? null, null)
  await authApi.forgotPassword({ email: MOCK_ACCOUNTS.staff })
  const token = store.value && mockResetToken(store.value, MOCK_ACCOUNTS.staff)
  assert.ok(token)
  assert.ok(Date.parse((await authApi.verifyResetToken(token)).expiresAt) > Date.now())
  await authApi.resetPassword({ token, newPassword: 'reset to this one', confirmNewPassword: 'reset to this one' })
  await assert.rejects(authApi.verifyResetToken(token), error => error.status === 400)
  assert.ok((await authApi.login({ email: MOCK_ACCOUNTS.staff, password: 'reset to this one' })).accessToken)
})

test('the client keeps the code of each field error (B5 list)', async () => {
  configureClient({ baseUrl: '', fetcher: async () => jsonResponse(400, { status: 400, code: 'VALIDATION_FAILED', message: 'Validation Failed', fieldErrors: [{ field: 'newPassword', code: 'PASSWORD_POLICY', params: { minLength: 12 }, message: 'too short' }] }) })
  await assert.rejects(authApi.changePassword({ currentPassword: 'a', newPassword: 'b', confirmNewPassword: 'b' }), error => error.fieldCodes.newPassword === 'PASSWORD_POLICY' && error.fieldErrors.newPassword === 'too short')
})
