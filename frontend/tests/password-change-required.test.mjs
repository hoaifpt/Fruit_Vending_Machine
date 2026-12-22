import test from 'node:test'
import assert from 'node:assert/strict'
import { configureClient, request } from '../src/api/client.ts'
import { endSession, getSession, isPasswordChangeRequired, loadMe, renewSession, startSession } from '../src/api/session.ts'
import { makeToken, jsonResponse } from './helpers.mjs'

const inAWeek = () => new Date(Date.now() + 7 * 24 * 3600_000).toISOString()
const pairOf = (mustChangePassword, n = 1) => ({ accessToken: makeToken({ roles: ['ROLE_STAFF'], n, jti: Math.random().toString(36).slice(2) }, 900), refreshToken: `r-${n}`, refreshExpiresAt: inAWeek(), mustChangePassword })
function configure(fetcher) {
  configureClient({ baseUrl: '', fetcher, onUnauthorized: () => {}, getToken: () => getSession()?.token ?? null })
}

test('BE #160: a login with a temporary password asks for a new one until it is changed', () => {
  const first = pairOf(true)
  startSession(first.accessToken, true, first)
  assert.equal(isPasswordChangeRequired(), true)
  // The change-password answer is a new pair without the flag: the session goes on as usual.
  const changed = pairOf(false, 2)
  renewSession(changed.accessToken, changed)
  assert.equal(isPasswordChangeRequired(), false)
  endSession()
  assert.equal(isPasswordChangeRequired(), false)
})

test('BE #160: a 403 PASSWORD_CHANGE_REQUIRED or /auth/me marks the session, other 403s do not', async () => {
  const plain = pairOf(false)
  startSession(plain.accessToken, true, plain)
  configure(async () => jsonResponse(403, { message: 'forbidden', code: 'ACCESS_DENIED' }))
  await assert.rejects(request('GET', '/machines'))
  assert.equal(isPasswordChangeRequired(), false)
  configure(async () => jsonResponse(403, { message: 'PASSWORD_CHANGE_REQUIRED: change the temporary password first', code: 'PASSWORD_CHANGE_REQUIRED' }))
  await assert.rejects(request('GET', '/machines'))
  assert.equal(isPasswordChangeRequired(), true)
  endSession()

  // A reload: the stored session carries no flag, /auth/me says so.
  const again = pairOf(false, 3)
  startSession(again.accessToken, true, again)
  configure(async () => jsonResponse(200, { data: { id: 'u', email: 's@x.test', fullName: 'S', roles: ['STAFF'], permissions: [], mustChangePassword: true } }))
  await loadMe()
  assert.equal(isPasswordChangeRequired(), true)
  endSession()
})
