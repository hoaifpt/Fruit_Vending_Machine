import test from 'node:test'
import assert from 'node:assert/strict'
import { configureClient, request } from '../src/api/client.ts'
import { endSession, getSession, logout, refreshSession, setLoginRedirect, startSession } from '../src/api/session.ts'
import { login } from '../src/features/auth/auth.ts'
import { makeToken, jsonResponse } from './helpers.mjs'

const inAWeek = () => new Date(Date.now() + 7 * 24 * 3600_000).toISOString()
const pair = (offset = 900, n = 1) => ({ accessToken: makeToken({ roles: ['ROLE_STAFF'], n, jti: Math.random().toString(36).slice(2) }, offset), tokenType: 'Bearer', expiresIn: offset, refreshToken: `refresh-${n}`, refreshExpiresAt: inAWeek() })

/** A fetcher answering /auth/refresh with the next pair and every other call with `answer(token)`. */
function backend(answer = () => jsonResponse(200, { data: 'ok' })) {
  const seen = { refreshes: [], calls: [], logouts: [] }
  let n = 1
  const fetcher = async (url, init) => {
    const path = String(url)
    if (path.endsWith('/auth/refresh')) {
      seen.refreshes.push({ body: JSON.parse(init.body), auth: init.headers.Authorization })
      n += 1
      return jsonResponse(200, { data: pair(900, n) })
    }
    if (path.endsWith('/auth/logout')) { seen.logouts.push(JSON.parse(init.body)); return new Response(null, { status: 204 }) }
    const token = init.headers.Authorization?.replace('Bearer ', '') ?? null
    seen.calls.push(token)
    return answer(token)
  }
  return { fetcher, seen }
}

function configure(fetcher, onUnauthorized = () => {}) {
  // Keep the session's getToken / beforeRequest / retryAfterUnauthorized; only the network and the 401 handler change.
  configureClient({ baseUrl: '', fetcher, onUnauthorized, getToken: () => getSession()?.token ?? null })
}

test('BE #141: the session keeps its refresh token and lives past the access token while the refresh token is valid', () => {
  const started = startSession(makeToken({ roles: ['ROLE_STAFF'] }, 900), true, { refreshToken: 'refresh-a', refreshExpiresAt: inAWeek() })
  assert.equal(started.refreshToken, 'refresh-a')
  assert.ok(started.refreshExpiresAt > Date.now())
  // An hour later the access token has expired, the session has not.
  assert.equal(getSession(Date.now() + 3600_000)?.refreshToken, 'refresh-a')
  // After the refresh token's end it is gone.
  assert.equal(getSession(Date.now() + 8 * 24 * 3600_000), null)
  endSession()
  // A session without a refresh token (stored before #141) ends with its access token.
  startSession(makeToken({}, 900))
  assert.equal(getSession(Date.now() + 1000_000), null)
  endSession()
})

test('a call whose access token is about to expire refreshes first, without an Authorization header, and goes with the new token', async () => {
  const { fetcher, seen } = backend()
  configure(fetcher)
  const first = pair(10)
  startSession(first.accessToken, true, first)
  assert.equal(await request('GET', '/orders'), 'ok')
  assert.equal(seen.refreshes.length, 1)
  assert.deepEqual(seen.refreshes[0], { body: { refreshToken: 'refresh-1' }, auth: undefined })
  assert.notEqual(seen.calls[0], first.accessToken)
  assert.equal(seen.calls[0], getSession().token)
  assert.equal(getSession().refreshToken, 'refresh-2')
  endSession()
})

test('a 401 refreshes once and sends the call again; a second 401 ends the session', async () => {
  let refused = null
  const { fetcher, seen } = backend(token => (token === refused ? jsonResponse(401, { status: 401, code: 'UNAUTHORIZED' }) : jsonResponse(200, { data: 'ok' })))
  let ended = 0
  configure(fetcher, () => { ended += 1 })
  const first = pair()
  startSession(first.accessToken, true, first)
  refused = first.accessToken
  assert.equal(await request('GET', '/orders'), 'ok')
  assert.equal(seen.refreshes.length, 1)
  assert.deepEqual(seen.calls, [first.accessToken, getSession().token])
  assert.equal(ended, 0)
  // Every token refused: one refresh, one retry, then the session is ended.
  const always = backend(() => jsonResponse(401, { status: 401 }))
  configure(always.fetcher, () => { ended += 1 })
  await assert.rejects(request('GET', '/orders'), error => error.status === 401)
  assert.equal(always.seen.refreshes.length, 1)
  assert.equal(always.seen.calls.length, 2)
  assert.equal(ended, 1)
  endSession()
})

test('a refused refresh token (reused or expired) ends the session; calls running at once share one refresh', async () => {
  let refreshes = 0
  let ended = 0
  configure(async url => {
    if (String(url).endsWith('/auth/refresh')) { refreshes += 1; await new Promise(resolve => setTimeout(resolve, 5)); return jsonResponse(401, { status: 401, code: 'INVALID_REFRESH_TOKEN' }) }
    return jsonResponse(200, { data: 'ok' })
  }, () => { ended += 1 })
  const first = pair(5)
  startSession(first.accessToken, true, first)
  const results = await Promise.allSettled([request('GET', '/a'), request('GET', '/b'), request('GET', '/c')])
  assert.equal(refreshes, 1, 'one refresh for the three calls')
  // The access token is still valid for a few seconds: the calls go; the session ends at the next 401.
  assert.ok(results.every(result => result.status === 'fulfilled'))
  assert.equal(await refreshSession(), null)
  assert.equal(ended, 0)
  endSession()
})

test('login keeps the refresh pair; signing out sends the refresh token to /auth/logout and drops the session at once', async () => {
  const { fetcher, seen } = backend()
  configureClient({ baseUrl: '', fetcher: async (url, init) => (String(url).endsWith('/auth/login') ? jsonResponse(200, { data: pair(900, 7) }) : fetcher(url, init)) })
  const session = await login('staff@example.test', 'a password')
  assert.equal(session.refreshToken, 'refresh-7')
  const redirects = []
  setLoginRedirect(to => redirects.push(to))
  logout()
  assert.equal(getSession(), null)
  await new Promise(resolve => setTimeout(resolve, 0))
  assert.deepEqual(seen.logouts, [{ refreshToken: 'refresh-7' }])
  setLoginRedirect(null)
})
