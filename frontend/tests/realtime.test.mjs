import test from 'node:test'
import assert from 'node:assert/strict'
import { backoffMs, createRealtime, readMessage, realtimeAddress, TOO_MANY_RETRY_MS } from '../src/api/realtime.ts'
import { createLiveTrigger, BLOCKED_RETRY_MS, FAILED_RETRY_MS, SETTLE_MS } from '../src/lib/live-trigger.ts'
import { HEAVY_GAP_MS, LIVE_GAP_MS, concerns, gapFor, interestsOf } from '../src/admin/live.ts'
import { ApiError, configureClient, api, readsOf } from '../src/api/client.ts'
import { isGone } from '../src/admin/useApi.ts'
import { sessionEndsAt } from '../src/api/session.ts'

const flush = async () => { for (let i = 0; i < 5; i += 1) await new Promise(resolve => setImmediate(resolve)) }

/** Manual clock: `advance(ms)` runs the timers that fall due, in order. */
function clock() {
  let now = 0, nextId = 1
  const timers = new Map()
  return {
    timers, now: () => now,
    setTimer: (callback, ms) => { const id = nextId++; timers.set(id, { at: now + ms, ms, callback }); return id },
    clearTimer: id => { timers.delete(id) },
    waits: () => [...timers.values()].map(timer => timer.at - now),
    async advance(ms) {
      const until = now + ms
      for (;;) {
        const due = [...timers].filter(([, timer]) => timer.at <= until).sort((a, b) => a[1].at - b[1].at)[0]
        if (!due) break
        timers.delete(due[0]); now = due[1].at; due[1].callback(); await flush()
      }
      now = until
    },
  }
}

function channel({ credential = { accessToken: 'token-1' }, again = true } = {}) {
  const time = clock()
  const h = { time, sockets: [], ready: 0, changes: [], refused: [], statuses: [], credential, again }
  h.connection = createRealtime({
    url: 'wss://api.test/ws/v1/realtime', random: () => 1, setTimer: time.setTimer, clearTimer: time.clearTimer,
    createSocket: url => { const socket = { url, sent: [], closed: false, send(data) { this.sent.push(JSON.parse(data)) }, close() { this.closed = true } }; h.sockets.push(socket); return socket },
    credential: async () => h.credential,
    onReady: () => { h.ready += 1 }, onChange: change => h.changes.push(change),
    onRefused: async code => { h.refused.push(code); return h.again }, onStatus: status => h.statuses.push(status),
  })
  h.last = () => h.sockets.at(-1)
  h.open = async () => { h.connection.authenticate(); await flush(); h.last().onopen(); h.last().onmessage({ data: '{"type":"READY","heartbeatSeconds":25}' }) }
  return h
}

test('the address is the backend host with the channel path, over ws or wss', () => {
  assert.equal(realtimeAddress('https://api.test/'), 'wss://api.test/ws/v1/realtime')
  assert.equal(realtimeAddress('http://localhost:5173'), 'ws://localhost:5173/ws/v1/realtime')
  assert.equal(realtimeAddress('wss://api.test'), 'wss://api.test/ws/v1/realtime')
  assert.equal(realtimeAddress(''), '')
  assert.equal(realtimeAddress('api.test'), '')
})
test('unknown or broken messages are ignored', () => {
  assert.equal(readMessage('{'), undefined)
  assert.equal(readMessage('null'), undefined)
  assert.equal(readMessage('{"type":"LATER"}'), undefined)
  assert.equal(readMessage('{"type":"CHANGED"}'), undefined)
  assert.deepEqual(readMessage('{"type":"CHANGED","topic":"ORDER","id":"o1","machineId":null}'), { type: 'CHANGED', change: { topic: 'ORDER', id: 'o1', machineId: undefined } })
})
test('back-off doubles from 1 s to 60 s with jitter', () => {
  assert.deepEqual([1, 2, 3, 7, 50].map(failures => backoffMs(failures, 1)), [1000, 2000, 4000, 60_000, 60_000])
  assert.equal(backoffMs(3, 0), 2000)
})
test('the credential is sent in the first message, never in the URL', async () => {
  const h = channel()
  await h.open()
  assert.equal(h.last().url, 'wss://api.test/ws/v1/realtime')
  assert.deepEqual(h.last().sent, [{ type: 'AUTH', accessToken: 'token-1' }])
  assert.equal(h.ready, 1)
  assert.deepEqual(h.statuses, ['connecting', 'ready'])
})
test('a refreshed token is sent on the same connection and does not reload the screen', async () => {
  const h = channel()
  await h.open()
  h.credential = { accessToken: 'token-2' }
  h.connection.authenticate(); await flush()
  h.last().onmessage({ data: '{"type":"READY"}' })
  assert.equal(h.sockets.length, 1)
  assert.deepEqual(h.last().sent.at(-1), { type: 'AUTH', accessToken: 'token-2' })
  assert.equal(h.ready, 1)
})
test('a lost connection comes back with a back-off and reloads the screen again', async () => {
  const h = channel()
  await h.open()
  h.last().onclose({ code: 1006 })
  assert.deepEqual(h.time.waits(), [1000])
  await h.time.advance(1000)
  assert.equal(h.sockets.length, 2)
  h.last().onclose({ code: 1006 })
  assert.deepEqual(h.time.waits(), [2000])
  await h.time.advance(2000)
  h.last().onopen(); h.last().onmessage({ data: '{"type":"READY"}' })
  assert.equal(h.ready, 2)
  h.last().onclose({ code: 1012 })
  assert.deepEqual(h.time.waits(), [1000], 'READY starts the back-off again')
})
test('a refused credential reconnects only when the session is still good; too many connections waits minutes', async () => {
  const h = channel()
  await h.open()
  h.last().onclose({ code: 4401 }); await flush()
  assert.deepEqual(h.refused, [4401])
  assert.deepEqual(h.time.waits(), [1000])
  h.again = false
  await h.time.advance(1000)
  h.last().onclose({ code: 4403 }); await flush()
  assert.deepEqual(h.time.waits(), [])
  assert.equal(h.statuses.at(-1), 'off')
  await h.open()
  h.last().onclose({ code: 4429 })
  assert.deepEqual(h.time.waits(), [TOO_MANY_RETRY_MS])
})
test('nobody signed in: no connection; dispose closes and never returns', async () => {
  const h = channel({ credential: null })
  h.connection.authenticate(); await flush()
  assert.equal(h.sockets.length, 0)
  h.credential = { accessToken: 'token-1' }
  await h.open()
  const socket = h.last()
  h.connection.dispose()
  assert.equal(socket.closed, true)
  assert.equal(socket.onclose, null)
  h.connection.authenticate(); await flush()
  assert.equal(h.sockets.length, 1)
})

function trigger(patch = {}) {
  const time = clock()
  const h = { time, runs: 0, ok: true, blocked: false, pending: null, hold: false }
  h.trigger = createLiveTrigger({
    run: () => { h.runs += 1; return h.hold ? new Promise(resolve => { h.pending = resolve }) : Promise.resolve(h.ok) },
    gapMs: () => 1000, blocked: () => h.blocked, now: time.now, setTimer: time.setTimer, clearTimer: time.clearTimer, ...patch,
  })
  return h
}
test('changes that arrive together make one load, the next ones wait for the gap, the last is never lost', async () => {
  const h = trigger()
  h.trigger.poke(); h.trigger.poke(); h.trigger.poke()
  await h.time.advance(SETTLE_MS)
  assert.equal(h.runs, 1)
  h.trigger.poke()
  await h.time.advance(999)
  assert.equal(h.runs, 1)
  await h.time.advance(1)
  assert.equal(h.runs, 2)
})
test('a change during a load is read by one more load', async () => {
  const h = trigger()
  h.hold = true
  h.trigger.poke(); await h.time.advance(SETTLE_MS)
  h.trigger.poke(); h.trigger.poke()
  await h.time.advance(5000)
  assert.equal(h.runs, 1, 'one at a time')
  h.hold = false; h.pending(true); await flush()
  await h.time.advance(1000)
  assert.equal(h.runs, 2)
  await h.time.advance(60_000)
  assert.equal(h.runs, 2)
})
test('nothing is loaded while a dialog is open or the tab is hidden; it is right after', async () => {
  const h = trigger()
  h.blocked = true
  h.trigger.poke(); await h.time.advance(30_000)
  assert.equal(h.runs, 0)
  h.blocked = false; await h.time.advance(BLOCKED_RETRY_MS)
  assert.equal(h.runs, 1)
})
test('a failed load is tried again three times, then waits for the next change', async () => {
  const h = trigger()
  h.ok = false
  h.trigger.poke(); await h.time.advance(SETTLE_MS + 10 * FAILED_RETRY_MS)
  assert.equal(h.runs, 4)
  h.ok = true
  h.trigger.poke(); await h.time.advance(1000)
  assert.equal(h.runs, 5)
  h.trigger.poke(); h.trigger.dispose(); await h.time.advance(10_000)
  assert.equal(h.runs, 5)
})

test('the client remembers what a signal read, with the machine asked about', async () => {
  configureClient({ fetcher: async () => new Response('{"data":{}}', { status: 200 }), getToken: () => null, beforeRequest: async () => {} })
  const { signal } = new AbortController()
  await api.get('/orders', { machineId: 'm1', page: 0 }, signal)
  await api.get('/users', {}, signal)
  await api.post('/orders', {})
  assert.deepEqual(readsOf(signal), [{ path: '/orders', machineId: 'm1' }, { path: '/users' }])
  assert.deepEqual(readsOf(undefined), [])
})
const touches = (path, change, machineId) => concerns(change, [{ path, ...(machineId ? { machineId } : {}) }])
test('a change reaches the screens that show it and no others', () => {
  assert.equal(touches('/orders', { topic: 'ORDER', id: 'o1' }), true)
  assert.equal(touches('/orders', { topic: 'ALERT', id: 'a1' }), false)
  assert.equal(touches('/orders/o1', { topic: 'ORDER', id: 'o1' }), true)
  assert.equal(touches('/orders/o1', { topic: 'ORDER', id: 'o2' }), false)
  assert.equal(touches('/orders/o1', { topic: 'ORDER' }), true, 'without an id: everything of the topic')
  assert.equal(touches('/orders', { topic: 'ORDER', id: 'o1', machineId: 'm2' }, 'm1'), false, 'list filtered by another machine')
  assert.equal(touches('/work-orders/me', { topic: 'WORK_ORDER', id: 'w1' }), true)
  assert.equal(touches('/work-orders/w1/tasks', { topic: 'WORK_ORDER', id: 'w1' }), true)
  assert.equal(touches('/work-orders/w1/tasks', { topic: 'WORK_ORDER', id: 'w2' }), false)
  assert.equal(touches('/work-orders/w1/restock', { topic: 'INVENTORY' }), true)
  assert.equal(touches('/refunds/candidates', { topic: 'REFUND', id: 'o1' }), true)
  assert.equal(touches('/notifications/me', { topic: 'NOTIFICATION' }), true)
  assert.equal(touches('/orders', { topic: 'SOMETHING_NEW' }), false)
})
test('stock of a machine: its own changes, and the message without a place that Staff gets', () => {
  assert.equal(touches('/machines/m1/stock-map', { topic: 'INVENTORY', id: 's1', machineId: 'm1' }), true)
  assert.equal(touches('/machines/m1/stock-map', { topic: 'INVENTORY', id: 's9', machineId: 'm2' }), false)
  assert.equal(touches('/machines/m1/stock-map', { topic: 'INVENTORY' }), true)
  assert.equal(touches('/machines/m1/stock-map', { topic: 'MACHINE', id: 'm1' }), true)
  assert.equal(touches('/machines/m1/slots/s1/inventory/summary', { topic: 'INVENTORY', id: 's2', machineId: 'm1' }), false)
})
test('users, products, batches, plans and the logs follow their own topic', () => {
  for (const [path, topic, id] of [['/users', 'USER', 'u1'], ['/products', 'PRODUCT', 'p1'], ['/product-batches', 'BATCH', 'b1'], ['/product-batches', 'PRODUCT', 'p1'],
    ['/product-batches', 'INVENTORY'], ['/maintenance-plans', 'MAINTENANCE_PLAN', 'l1'], ['/maintenance-plans/upcoming', 'MAINTENANCE_PLAN', 'l1'],
    ['/maintenance-plans', 'WORK_ORDER', 'w1'], ['/audit-logs', 'AUDIT_LOG'], ['/payment-webhook-logs', 'WEBHOOK_LOG']]) assert.equal(touches(path, { topic, id }), true, `${path} ${topic}`)
  assert.equal(touches('/maintenance-plans/l1/work-orders', { topic: 'MAINTENANCE_PLAN', id: 'l1' }), true)
  assert.equal(touches('/maintenance-plans/l1', { topic: 'MAINTENANCE_PLAN', id: 'l2' }), false)
  assert.equal(touches('/users', { topic: 'AUDIT_LOG' }), false)
})
test('the choices of a form are never reloaded; dashboards are, at most every 10 s', () => {
  for (const path of ['/machines/options', '/products/options', '/machines/m1/restock-suggestions', '/users/options', '/inventory-settings']) assert.deepEqual(interestsOf({ path }), [], path)
  assert.equal(touches('/dashboard/overview', { topic: 'ORDER', id: 'o1' }), true)
  assert.equal(touches('/reports/sales/summary', { topic: 'REFUND', id: 'o1' }), true)
  assert.equal(gapFor([{ path: '/orders' }, { path: '/reports/sales/summary' }]), HEAVY_GAP_MS)
  assert.equal(gapFor([{ path: '/orders' }]), LIVE_GAP_MS)
})
test('a record given to someone else leaves the screen; a network failure does not', () => {
  assert.equal(isGone(new ApiError(404, '')), true)
  assert.equal(isGone(new ApiError(403, '')), true)
  assert.equal(isGone(Object.assign(new Error(''), { kind: 'not-found' })), true)
  assert.equal(isGone(new ApiError(0, '')), false)
  assert.equal(isGone(new ApiError(503, '')), false)
})
test('the session ends with the refresh token when it has one, not with each access token', () => {
  assert.equal(sessionEndsAt({ expiresAt: 1, refreshToken: 'r', refreshExpiresAt: 9 }), 9)
  assert.equal(sessionEndsAt({ expiresAt: 1 }), 1)
})
