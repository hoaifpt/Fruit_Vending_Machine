import test from 'node:test'
import assert from 'node:assert/strict'
import { configureClient, request } from '../src/api/client.ts'
import { endSession, expireSession, getSession, logout, refreshSession, setLoginRedirect, startSession, wasReplaced } from '../src/api/session.ts'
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
  const started = startSession(makeToken({ roles: ['ROLE_STAFF'] }, 900), { refreshToken: 'refresh-a', refreshExpiresAt: inAWeek() })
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
  startSession(first.accessToken, first)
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
  startSession(first.accessToken, first)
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
  startSession(first.accessToken, first)
  const results = await Promise.allSettled([request('GET', '/a'), request('GET', '/b'), request('GET', '/c')])
  assert.equal(refreshes, 1, 'one refresh for the three calls')
  // The access token is still valid for a few seconds: the calls go; the session ends at the next 401.
  assert.ok(results.every(result => result.status === 'fulfilled'))
  assert.equal(await refreshSession(), null)
  assert.equal(ended, 0)
  endSession()
})

test('a backend that is restarting or busy (5xx, 429, no network) does not sign the user out; the next call refreshes', async () => {
  const { fetcher, seen } = backend()
  let down = 502, tries = 0
  configure(async (url, init) => {
    if (!down || !String(url).endsWith('/auth/refresh')) return fetcher(url, init)
    tries += 1
    if (down === 'offline') throw new TypeError('Failed to fetch')
    return jsonResponse(down, { status: down })
  })
  const first = pair(10)
  startSession(first.accessToken, first)
  for (down of [502, 503, 429, 'offline']) assert.equal(await refreshSession(), first.accessToken, String(down))
  assert.equal(tries, 4)
  assert.equal(getSession().refreshToken, 'refresh-1')
  down = 0
  assert.equal(await request('GET', '/orders'), 'ok')
  assert.equal(seen.refreshes.length, 1)
  assert.equal(getSession().refreshToken, 'refresh-2')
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

test('BE #200: SESSION_REPLACED is not refreshed; the login page is told the account signed in elsewhere', async t => {
  const before = globalThis.window
  globalThis.window = { location: { pathname: '/admin/orders', search: '' } }
  t.after(() => { globalThis.window = before; setLoginRedirect(null); endSession() })
  const targets = []
  setLoginRedirect(to => targets.push(to))
  const replaced = () => jsonResponse(401, { status: 401, code: 'SESSION_REPLACED', message: 'SESSION_REPLACED: signed in elsewhere' })
  const expire = token => expireSession(globalThis.window.location, token)

  const { fetcher, seen } = backend(replaced)
  configure(fetcher, expire)
  startSession(pair().accessToken, pair())
  const results = await Promise.allSettled([request('GET', '/orders'), request('GET', '/machines')])
  assert.ok(results.every(result => result.status === 'rejected'))
  assert.equal(seen.refreshes.length, 0)
  assert.equal(getSession(), null)
  assert.deepEqual(targets, ['/login?next=%2Fadmin%2Forders&reason=replaced'])
  assert.ok(wasReplaced('?next=%2Fadmin%2Forders&reason=replaced') && !wasReplaced('?next=%2Fadmin'))

  // Refused at the refresh itself, before the call.
  configure(async (url, init) => (String(url).endsWith('/auth/refresh') ? replaced() : jsonResponse(401, { status: 401, code: 'UNAUTHORIZED' })), expire)
  startSession(pair(10).accessToken, pair(10))
  await assert.rejects(request('GET', '/orders'))
  assert.equal(targets.at(-1), '/login?next=%2Fadmin%2Forders&reason=replaced')

  // The next session that ends for another reason does not repeat it.
  configure(async () => jsonResponse(401, { status: 401, code: 'UNAUTHORIZED' }), expire)
  startSession(makeToken({ roles: ['ROLE_ADMIN'] }, 900))
  await assert.rejects(request('GET', '/orders'))
  assert.equal(targets.at(-1), '/login?next=%2Fadmin%2Forders')
})
