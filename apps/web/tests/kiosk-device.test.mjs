// Backend #78 on the kiosk (/buy): pairing with a one-time code, the key kept on the device, resuming an open order,
// 409 KIOSK_ORDER_IN_PROGRESS, 429 + Retry-After, and unpair. Pure rules plus the mock that plays the backend.
import test from 'node:test'
import { mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import assert from 'node:assert/strict'
import { ApiError, configureClient } from '../src/api/client.ts'
import { kioskPairingApi } from '../src/api/resources.ts'
import { createMockFetcher, parseSelection } from '../src/api/mock/fetcher.ts'
import { KIOSK_SESSION_STORAGE_KEY } from '../src/api/mock/kiosk-session.ts'
import { configuredKioskKey, createKioskApi } from '../src/kiosk/api.ts'
import { isResumable, nextPollDelay, productFromOrder } from '../src/kiosk/flow.ts'
import {
  DEV_KEY_OFF_STORAGE, KIOSK_KEY_STORAGE, PAIRING_INVALID_TEXT, createTapCounter, forgetKioskKey, formatPairingInput, isCompletePairingCode, isRateLimited,
  issuedViaText, orderInProgress, pairingBody, pairingCodeForRequest, pairingProblem, resolveKioskKey, retryAfterMs, storeKioskKey, waitSecondsLeft,
} from '../src/kiosk/pairing.ts'
import { jsonResponse } from './helpers.mjs'
import { DEV_SECRET_VARIABLES, findDevSecrets } from '../scripts/check-dist.mjs'

function memoryStorage(initial = {}) {
  const data = new Map(Object.entries(initial))
  return { data, getItem: key => (data.has(key) ? data.get(key) : null), setItem: (key, value) => { data.set(key, String(value)) }, removeItem: key => { data.delete(key) } }
}
const blocked = { getItem() { throw new Error('blocked') }, setItem() { throw new Error('blocked') }, removeItem() { throw new Error('blocked') } }

function setup(handler) {
  const calls = []
  configureClient({ baseUrl: '', getToken: () => 'user-jwt', onUnauthorized: () => {}, fetcher: async (url, init) => { calls.push({ url, init }); return handler(url, init) } })
  return calls
}

/** Mock backend for one "tab": every kiosk group mocked, the clock under test control. */
function mockBackend({ search = '', storage = null, start = Date.parse('2026-12-02T03:00:00Z') } = {}) {
  const clock = { now: start }
  const fetcher = createMockFetcher(parseSelection('all'), { now: () => clock.now, getSearch: () => search, storage, autoPayMs: 10 * 60_000 })
  configureClient({ baseUrl: '', fetcher, getToken: () => null, onUnauthorized: () => {} })
  return { fetcher, clock }
}

test('#78: the pairing code is typed upper case with or without the dash and shown XXXX-XXXX', () => {
  assert.equal(formatPairingInput('k7qf2m9a'), 'K7QF-2M9A')
  assert.equal(formatPairingInput('K7QF-2M9A'), 'K7QF-2M9A')
  assert.equal(formatPairingInput(' k7 qf - 2m '), 'K7QF-2M')
  assert.equal(formatPairingInput('k7q'), 'K7Q')
  assert.equal(formatPairingInput('k7qf'), 'K7QF')
  assert.equal(formatPairingInput('K7QF-2M9A-EXTRA'), 'K7QF-2M9A', 'at most 8 characters')
  assert.equal(formatPairingInput('ä?k7'), 'K7')
  assert.equal(isCompletePairingCode('k7qf2m9a'), true)
  assert.equal(isCompletePairingCode('K7QF-2M9'), false)
  // Crockford reading as the backend: O → 0, I / L → 1.
  assert.equal(pairingCodeForRequest('kOqf-2mia'), 'K0QF-2M1A')
  assert.equal(pairingCodeForRequest('l7qf2m9a'), '17QF-2M9A')
})

test('#78: the pairing body is exactly { code, deviceLabel? }, label trimmed to 64 characters', () => {
  assert.deepEqual(pairingBody('k7qf2m9a', ''), { code: 'K7QF-2M9A' })
  assert.deepEqual(pairingBody('k7qf2m9a', '   '), { code: 'K7QF-2M9A' })
  assert.deepEqual(pairingBody('k7qf2m9a', ' Tablet Thư viện '), { code: 'K7QF-2M9A', deviceLabel: 'Tablet Thư viện' })
  assert.equal(pairingBody('k7qf2m9a', 'x'.repeat(80)).deviceLabel.length, 64)
})

test('#78: the key lives in localStorage; stored key first, dev key only until the device is unpaired', () => {
  const storage = memoryStorage()
  assert.deepEqual(resolveKioskKey(storage, ''), { key: '', source: 'none' }, 'no key: setup screen')
  assert.deepEqual(resolveKioskKey(storage, ' dev-key '), { key: 'dev-key', source: 'dev' })
  assert.equal(storeKioskKey(storage, 'fvk_paired_secret'), true)
  assert.equal(storage.getItem(KIOSK_KEY_STORAGE), 'fvk_paired_secret')
  assert.deepEqual(resolveKioskKey(storage, 'dev-key'), { key: 'fvk_paired_secret', source: 'stored' }, 'the paired key wins')
  forgetKioskKey(storage)
  assert.equal(storage.getItem(KIOSK_KEY_STORAGE), null)
  assert.equal(storage.getItem(DEV_KEY_OFF_STORAGE), '1')
  assert.deepEqual(resolveKioskKey(storage, 'dev-key'), { key: '', source: 'none' }, 'an unpaired tablet does not fall back to the build key')
  storeKioskKey(storage, 'fvk_again')
  assert.equal(storage.getItem(DEV_KEY_OFF_STORAGE), null)
  // Storage blocked (private mode): never throws; the key then lasts for the page only.
  assert.deepEqual(resolveKioskKey(blocked, 'dev-key'), { key: 'dev-key', source: 'dev' })
  assert.equal(storeKioskKey(blocked, 'k'), false)
  assert.equal(storeKioskKey(null, 'k'), false)
  assert.doesNotThrow(() => forgetKioskKey(blocked))
})

test('#78: VITE_KIOSK_API_KEY is only a dev fallback, never read in a production build, never logged', () => {
  assert.equal(configuredKioskKey(), '', 'outside Vite there is no key')
  const api = readFileSync(new URL('../src/kiosk/api.ts', import.meta.url), 'utf8')
  assert.match(api, /import\.meta\.env\.DEV \? \(import\.meta\.env\.VITE_KIOSK_API_KEY/)
  for (const file of ['../src/kiosk/api.ts', '../src/kiosk/pairing.ts', '../src/pages/PurchasePage.tsx']) {
    const source = readFileSync(new URL(file, import.meta.url), 'utf8')
    assert.doesNotMatch(source, /console\.(log|info|warn|error|debug)\([^)]*key/i, `${file} logs no key`)
  }
  const page = readFileSync(new URL('../src/pages/PurchasePage.tsx', import.meta.url), 'utf8')
  assert.doesNotMatch(page, /\{\s*(key|pairedKey\.current|result\.kioskKey|newKey)\s*\}/, 'the key is never rendered')
  assert.match(readFileSync(new URL('../.env.example', import.meta.url), 'utf8'), /^VITE_KIOSK_API_KEY=$/m)
  assert.match(readFileSync(new URL('../.env.example', import.meta.url), 'utf8'), /không dùng cho production/i)
})

test('#78: check-dist refuses a build that carries a VITE_KIOSK_API_KEY value', () => {
  assert.ok(DEV_SECRET_VARIABLES.includes('VITE_KIOSK_API_KEY'))
  const dir = mkdtempSync(join(tmpdir(), 'fv-dist-'))
  try {
    mkdirSync(join(dir, 'assets'))
    writeFileSync(join(dir, 'assets', 'PurchasePage-x.js'), 'const k="fvk_abc123_leaked";export{k}')
    assert.deepEqual(findDevSecrets(dir, { VITE_KIOSK_API_KEY: 'fvk_abc123_leaked' }), [['assets/PurchasePage-x.js', 'VITE_KIOSK_API_KEY']])
    assert.deepEqual(findDevSecrets(dir, { VITE_KIOSK_API_KEY: '' }), [])
  } finally { rmSync(dir, { recursive: true, force: true }) }
})

test('#78: pairing errors read the same for every bad code; 429 waits for Retry-After', () => {
  assert.equal(pairingProblem(new ApiError(400, 'INVALID_PAIRING_CODE: the pairing code is invalid or expired')), PAIRING_INVALID_TEXT)
  assert.equal(PAIRING_INVALID_TEXT, 'Mã không đúng hoặc đã hết hạn. Tạo mã mới trên trang quản trị.')
  assert.match(pairingProblem(new ApiError(0, 'x')), /Kiểm tra mạng/)
  assert.match(pairingProblem(new ApiError(500, 'x')), /thử lại/)
  const limited = new ApiError(429, 'x', {}, 42)
  assert.equal(isRateLimited(limited), true)
  assert.equal(retryAfterMs(limited), 42_000)
  assert.equal(retryAfterMs(new ApiError(429, 'x')), 10_000, 'no Retry-After: 10 s')
  assert.equal(retryAfterMs(new ApiError(429, 'x', {}, 0)), 1_000, 'at least 1 s')
  assert.equal(waitSecondsLeft(10_500, 10_000), 1)
  assert.equal(waitSecondsLeft(9_000, 10_000), 0)
  assert.equal(issuedViaText('PAIRING'), 'Ghép bằng mã một lần')
  assert.equal(issuedViaText('ADMIN'), 'Quản trị viên cấp khóa')
})

test('#78: polling after a 429 waits Retry-After when it is longer than the back-off, without piling requests', () => {
  assert.equal(nextPollDelay(0), 2_500)
  assert.equal(nextPollDelay(1, 30_000), 30_000)
  assert.equal(nextPollDelay(3, 1_000), 10_000, 'the back-off still applies when longer')
  assert.equal(nextPollDelay(1, undefined), 5_000)
})

test('#78: 409 KIOSK_ORDER_IN_PROGRESS carries the open order; other 409s are not it', () => {
  assert.deepEqual(orderInProgress(new ApiError(409, 'KIOSK_ORDER_IN_PROGRESS: resume or cancel it', { orderId: 'o-1', status: 'PENDING_PAYMENT' })), { orderId: 'o-1' })
  assert.deepEqual(orderInProgress(new ApiError(409, 'KIOSK_ORDER_IN_PROGRESS: resume or cancel it')), {})
  assert.equal(orderInProgress(new ApiError(409, 'Requested product is not available on this machine')), null)
  assert.equal(orderInProgress(new ApiError(400, 'KIOSK_ORDER_IN_PROGRESS: x')), null)
})

test('#78: a resumed order shows its catalog card, or one built from the order line', () => {
  const order = { status: 'PENDING_PAYMENT', totalAmount: 30000, items: [{ productId: 'p1', sku: 'S1', productName: 'Táo', unitPrice: 30000 }] }
  const card = { productId: 'p1', name: 'Táo', imageUrl: 'https://cdn.test/tao.webp' }
  assert.equal(productFromOrder(order, [card]), card)
  assert.deepEqual(productFromOrder(order, []), { productId: 'p1', sku: 'S1', name: 'Táo', price: 30000, availableQuantity: 0 })
  assert.equal(productFromOrder({ items: [], totalAmount: 1 }).name, 'Sản phẩm')
  for (const status of ['PENDING_PAYMENT', 'PAID', 'DISPENSING']) assert.equal(isResumable({ status }), true, status)
  for (const status of ['COMPLETED', 'CANCELLED', 'DISPENSE_FAILED']) assert.equal(isResumable({ status }), false, status)
  assert.equal(isResumable(undefined), false, '204: nothing to resume')
})

test('#78: the hidden gesture needs 5 taps within 3 s', () => {
  const tap = createTapCounter()
  assert.deepEqual([0, 500, 1000, 1500].map(tap), [false, false, false, false])
  assert.equal(tap(2000), true)
  assert.equal(tap(2100), false, 'starts over')
  const slow = createTapCounter()
  assert.deepEqual([0, 1000, 2000, 3000, 4000].map(slow), [false, false, false, false, false], 'taps older than 3 s do not count')
})

test('#78: API calls — orders/current (204 → undefined), unpair with X-Kiosk-Key, pairing without any credential', async () => {
  let reply = () => new Response(null, { status: 204 })
  const calls = setup(() => reply())
  const api = createKioskApi('fvk_x_secret')
  const none = await api.currentOrder()
  assert.equal(calls[0].url, '/api/v1/kiosk/orders/current')
  assert.equal(none.status, 204)
  assert.equal(none.data, undefined)
  reply = () => jsonResponse(200, { data: { credentialId: 'c1', status: 'REVOKED' } })
  await api.unpair()
  assert.equal(calls[1].url, '/api/v1/kiosk/unpair')
  assert.equal(calls[1].init.method, 'POST')
  assert.equal(calls[1].init.headers['X-Kiosk-Key'], 'fvk_x_secret')
  assert.equal(calls[1].init.headers.Authorization, undefined)
  reply = () => jsonResponse(201, { data: { kioskKey: 'fvk_new_secret', credentialId: 'c2', machine: { code: 'FV-01' } } })
  const paired = await kioskPairingApi.pair(pairingBody('k7qf2m9a', 'Tablet A'))
  assert.equal(calls[2].url, '/api/v1/public/kiosk-pairings')
  assert.equal(calls[2].init.body, '{"code":"K7QF-2M9A","deviceLabel":"Tablet A"}')
  assert.equal(calls[2].init.headers.Authorization, undefined, 'public: no user token')
  assert.equal(calls[2].init.headers['X-Kiosk-Key'], undefined)
  assert.equal(paired.kioskKey, 'fvk_new_secret')
  reply = () => new Response(JSON.stringify({ status: 429, message: 'Too many requests' }), { status: 429, headers: { 'Content-Type': 'application/json', 'Retry-After': '37' } })
  await assert.rejects(kioskPairingApi.pair({ code: 'K7QF-2M9A' }), error => error.status === 429 && retryAfterMs(error) === 37_000)
})

test('#78 mock: pair with a code from the admin, /kiosk/me tells how the key was issued, unpair → 401', async () => {
  const { fetcher } = mockBackend()
  const code = fetcher.control.createPairingCode()
  assert.match(code, /^[0-9A-Z]{4}-[0-9A-Z]{4}$/)
  await assert.rejects(kioskPairingApi.pair({ code: code.split('').reverse().join('') }), error => error.status === 400 && pairingProblem(error) === PAIRING_INVALID_TEXT)
  const paired = await kioskPairingApi.pair(pairingBody(code.replace('-', '').toLowerCase(), 'Tablet sảnh A'))
  assert.match(paired.kioskKey, /^fvk_/)
  const api = createKioskApi(paired.kioskKey)
  const me = (await api.me()).data
  assert.equal(me.machineCode, 'DEV-MACHINE-01')
  assert.equal(me.issuedVia, 'PAIRING')
  assert.equal(me.deviceLabel, 'Tablet sảnh A')
  assert.equal(me.credentialId, paired.credentialId)
  await assert.rejects(kioskPairingApi.pair(pairingBody(code, '')), error => error.status === 400, 'a code is used once')
  // The previous ACTIVE key of the machine was revoked by the pairing.
  await assert.rejects(createKioskApi('fvk_mockactive_notasecret').me(), error => error.status === 401)
  const revoked = (await api.unpair()).data
  assert.equal(revoked.status, 'REVOKED')
  assert.equal(revoked.revokedBy, null, 'the kiosk revoked itself')
  assert.equal('apiKey' in revoked, false, 'metadata only')
  await assert.rejects(api.me(), error => error.status === 401)
  await assert.rejects(api.currentOrder(), error => error.status === 401)

  // The dev fallback key of `--mode mock` is an ADMIN key the mock does not know; unpairing it revokes it too.
  const dev = createKioskApi('mock-kiosk-key')
  assert.equal((await dev.me()).data.issuedVia, 'ADMIN')
  await dev.unpair()
  await assert.rejects(dev.me(), error => error.status === 401)
})

test('#78 mock: one open order per machine → 409 KIOSK_ORDER_IN_PROGRESS with orderId; orders/current resumes it, 204 when none', async () => {
  const { clock } = mockBackend()
  const api = createKioskApi('fvk_mockactive_notasecret')
  const none = await api.currentOrder()
  assert.equal(none.status, 204)
  const [first, second] = (await api.catalog()).data.products
  const order = (await api.createOrder(first.productId)).data
  await api.createPayment(order.id)
  const error = await api.createOrder(second.productId).then(() => null, caught => caught)
  assert.equal(error?.status, 409)
  assert.deepEqual(orderInProgress(error), { orderId: order.id })
  assert.equal(error.fieldErrors.status, 'PENDING_PAYMENT')
  const current = (await api.currentOrder()).data
  assert.equal(current.id, order.id)
  assert.equal(current.currentPayment.status, 'PENDING')
  assert.ok(current.currentPayment.qrCode, 'the QR to show again')
  // Cancelled: nothing to resume, a new order is accepted.
  await api.cancelOrder(order.id)
  assert.equal((await api.currentOrder()).status, 204)
  const next = (await api.createOrder(second.productId)).data
  // Past its hold the open order no longer blocks (the reservation sweep releases it).
  clock.now += 6 * 60_000
  assert.equal((await api.currentOrder()).status, 204)
  assert.notEqual((await api.createOrder(second.productId)).data.id, next.id)
})

test('#78 mock: a paid order is resumed as PAID/DISPENSING after a reload (session kept in sessionStorage)', async () => {
  const storage = memoryStorage()
  const tab = mockBackend({ storage })
  const api = createKioskApi('fvk_mockactive_notasecret')
  const product = (await api.catalog()).data.products[0]
  const order = (await api.createOrder(product.productId)).data
  await api.createPayment(order.id)
  assert.ok(storage.getItem(KIOSK_SESSION_STORAGE_KEY), 'kiosk calls keep the session')
  // Reload: a new mock store, same tab storage.
  mockBackend({ storage, start: tab.clock.now + 1_000 })
  const resumed = (await api.currentOrder()).data
  assert.equal(resumed.id, order.id)
  assert.equal(resumed.status, 'PENDING_PAYMENT')
  const reloaded = createMockFetcher(parseSelection('all'), { now: () => tab.clock.now + 2_000, storage, autoPayMs: 10 * 60_000 })
  configureClient({ baseUrl: '', fetcher: reloaded, getToken: () => null })
  assert.equal(reloaded.control.payKioskOrder(), order.orderCode)
  assert.equal((await api.currentOrder()).data.status, 'PAID')
  // A pairing made before the reload still works after it.
  const code = reloaded.control.createPairingCode('DEV-MACHINE-01')
  const key = (await kioskPairingApi.pair({ code })).kioskKey
  configureClient({ baseUrl: '', fetcher: createMockFetcher(parseSelection('all'), { storage }), getToken: () => null })
  assert.equal((await createKioskApi(key).me()).data.issuedVia, 'PAIRING')
  // An admin tab that never made a kiosk call keeps the usual in-memory data.
  const adminStorage = memoryStorage()
  createMockFetcher(parseSelection('all'), { storage: adminStorage })
  assert.equal(adminStorage.getItem(KIOSK_SESSION_STORAGE_KEY), null)
})

test('#78 mock: per-key limits answer 429 with Retry-After (scenario rate-limit for manual tests)', async () => {
  const { clock } = mockBackend({ search: '?scenario=rate-limit' })
  const api = createKioskApi('fvk_mockactive_notasecret')
  const product = (await api.catalog()).data.products[0]
  const order = (await api.createOrder(product.productId)).data
  await api.cancelOrder(order.id)
  const error = await api.createOrder(product.productId).then(() => null, caught => caught)
  assert.equal(error?.status, 429)
  assert.ok(error.retryAfterSeconds >= 1 && error.retryAfterSeconds <= 20, `Retry-After ${error.retryAfterSeconds}`)
  // Another key has its own budget; the same key works again after Retry-After.
  const other = createKioskApi('mock-kiosk-key')
  const otherOrder = await other.createOrder(product.productId)
  assert.equal(otherOrder.status, 201)
  await other.cancelOrder(otherOrder.data.id)
  clock.now += error.retryAfterSeconds * 1000
  assert.equal((await api.createOrder(product.productId)).status, 201)

  // Backend limits without the scenario: 120 reads per minute per key.
  const normal = mockBackend()
  const reader = createKioskApi('fvk_mockactive_notasecret')
  for (let n = 0; n < 120; n += 1) await reader.me()
  const limited = await reader.me().then(() => null, caught => caught)
  assert.equal(limited?.status, 429)
  assert.equal(limited.retryAfterSeconds, 60)
  normal.clock.now += 60_000
  assert.equal((await reader.me()).status, 200)
})
