// Kiosk pairing of backend #78 (docs/kiosk-setup.md): display rules of src/admin/kiosk-pairing.ts and the mock of
// src/api/mock/kiosk-pairing.ts (create → pair → the old key is 401, the new one works; single use, expiry, 409s, 429).
// The kiosk device side (setup screen, stored key, unpair) is tested in kiosk-device.test.mjs.
import test from 'node:test'
import assert from 'node:assert/strict'
import { ApiError, configureClient } from '../src/api/client.ts'
import { authApi, kioskCredentialsApi, kioskPairingApi, machinesApi } from '../src/api/resources.ts'
import { createMockFetcher, groupOf, parseSelection } from '../src/api/mock/fetcher.ts'
import { normalizePairingCode, pairingStatus } from '../src/api/mock/kiosk-pairing.ts'
import { MOCK_ACCOUNTS, MOCK_PASSWORDS } from '../src/api/mock/seed.ts'
import { STATUS_CATALOG } from '../src/lib/status.ts'
import {
  PAIRING_ALPHABET, PAIRING_CLOSED, PAIRING_MACHINE_INACTIVE, PAIRING_NOT_FOUND, PAIRING_STATUSES, countdown, describePairingError, formatPairingCode,
  issuedViaLabel, openPairingCode, personLabel, remainingMs, remainingText, spellPairingCode,
} from '../src/admin/kiosk-pairing.ts'
import { MACHINE_NOT_FOUND } from '../src/admin/machines.ts'

const SEED_ACTIVE_KEY = 'fvk_mockactive_notasecret'

test('a pairing code is shown XXXX-XXXX in upper case and spelled out for screen readers', () => {
  assert.equal(formatPairingCode('K7QF-2M9A'), 'K7QF-2M9A')
  assert.equal(formatPairingCode('k7qf2m9a'), 'K7QF-2M9A')
  assert.equal(formatPairingCode(' k7qf 2m9a '), 'K7QF-2M9A')
  assert.equal(formatPairingCode('ABC'), 'ABC', 'anything else is shown as received')
  assert.equal(formatPairingCode(undefined), '')
  assert.equal(spellPairingCode('K7QF-2M9A'), 'K 7 Q F, 2 M 9 A')
  assert.equal(PAIRING_ALPHABET.length, 32)
  for (const letter of 'ILOU') assert.equal(PAIRING_ALPHABET.includes(letter), false, `${letter} is not Crockford base32`)
})

test('count-down and time left: never 00:00 while the code works; spoken once a minute', () => {
  const now = Date.parse('2026-11-09T06:00:00Z')
  assert.equal(remainingMs('2026-11-09T06:10:00Z', now), 600_000)
  assert.equal(remainingMs('2026-11-09T05:59:00Z', now), 0)
  assert.equal(remainingMs('not a date', now), 0)
  assert.equal(countdown(600_000), '10:00')
  assert.equal(countdown(581_200), '09:42')
  assert.equal(countdown(400), '00:01')
  assert.equal(countdown(0), '00:00')
  assert.equal(remainingText(0), 'Mã đã hết hạn.')
  assert.equal(remainingText(30_000), 'Còn dưới 1 phút.')
  assert.equal(remainingText(9 * 60_000 + 1), 'Còn khoảng 10 phút.')
})

test('statuses in Vietnamese; how a key was issued; who created a code', () => {
  assert.deepEqual(Object.keys(STATUS_CATALOG.kioskPairingCode).sort(), [...PAIRING_STATUSES].sort())
  assert.equal(STATUS_CATALOG.kioskPairingCode.OPEN.label, 'Đang chờ ghép')
  assert.equal(STATUS_CATALOG.kioskPairingCode.USED.label, 'Đã ghép')
  assert.equal(STATUS_CATALOG.kioskPairingCode.CANCELLED.label, 'Đã hủy')
  assert.equal(STATUS_CATALOG.kioskPairingCode.EXPIRED.label, 'Hết hạn')
  assert.equal(issuedViaLabel('ADMIN'), 'Quản trị viên cấp')
  assert.equal(issuedViaLabel('PAIRING'), 'Ghép bằng mã')
  assert.equal(issuedViaLabel(undefined), '—')
  const id = '10000000-aaaa-4bbb-8ccc-000000000001'
  assert.equal(personLabel(id, { [id]: 'Quản trị FreshVend' }), 'Quản trị FreshVend')
  assert.equal(personLabel(id, {}, id), 'Bạn')
  assert.equal(personLabel(id, {}), 'Tài khoản 10000000')
  assert.equal(personLabel(null, {}), '—')
})

test('the open code is the OPEN one that has not expired on the server clock', () => {
  const now = Date.parse('2026-11-09T06:00:00Z')
  const rows = [
    { id: 'a', status: 'USED', expiresAt: '2026-11-09T06:05:00Z' },
    { id: 'b', status: 'OPEN', expiresAt: '2026-11-09T06:05:00Z' },
  ]
  assert.equal(openPairingCode(rows, now)?.id, 'b')
  assert.equal(openPairingCode(rows, Date.parse('2026-11-09T06:06:00Z')), undefined)
  assert.equal(openPairingCode(undefined, now), undefined)
  assert.equal(openPairingCode(rows)?.id, 'b', 'without a clock the server status decides')
})

test('backend errors in Vietnamese: 409 MACHINE_INACTIVE on create, 409 PAIRING_CODE_CLOSED on cancel, 404', () => {
  const create = describePairingError(new ApiError(409, 'MACHINE_INACTIVE: the machine is INACTIVE'), 'create')
  assert.equal(create.message, PAIRING_MACHINE_INACTIVE)
  assert.match(create.message, /Ngừng hoạt động/)
  const cancel = describePairingError(new ApiError(409, 'PAIRING_CODE_CLOSED: the pairing code was already used or cancelled'), 'cancel')
  assert.equal(cancel.message, PAIRING_CLOSED)
  assert.equal(describePairingError(new ApiError(404, 'x'), 'cancel').message, PAIRING_NOT_FOUND)
  assert.equal(describePairingError(new ApiError(404, 'x'), 'create').message, MACHINE_NOT_FOUND)
  const forbidden = new ApiError(403, 'Bạn không có quyền')
  assert.equal(describePairingError(forbidden, 'create'), forbidden, '401/403/5xx keep the client wording')
})

test('mock normalizes codes like KioskPairingService and computes the status from the dates', () => {
  assert.equal(normalizePairingCode('k7qf-2m9a'), 'K7QF2M9A')
  assert.equal(normalizePairingCode(' K7QF 2M9A '), 'K7QF2M9A')
  assert.equal(normalizePairingCode('OIL0-0000'), '01100000')
  assert.equal(normalizePairingCode('K7QF-2M9'), null)
  assert.equal(normalizePairingCode('K7QF-2M9U'), null, 'U is not in the alphabet')
  assert.equal(normalizePairingCode(42), null)
  const now = 1_000_000
  assert.equal(pairingStatus({ usedAt: 'x', cancelledAt: null, expiresAt: new Date(now + 1).toISOString() }, now), 'USED')
  assert.equal(pairingStatus({ usedAt: null, cancelledAt: 'x', expiresAt: new Date(now + 1).toISOString() }, now), 'CANCELLED')
  assert.equal(pairingStatus({ usedAt: null, cancelledAt: null, expiresAt: new Date(now + 1).toISOString() }, now), 'OPEN')
  assert.equal(pairingStatus({ usedAt: null, cancelledAt: null, expiresAt: new Date(now).toISOString() }, now), 'EXPIRED')
  assert.equal(groupOf('/machines/abc/kiosk-pairing-codes'), 'kiosk-credentials')
  assert.equal(groupOf('/machines/abc/kiosk-pairing-codes/def/cancel'), 'kiosk-credentials')
  assert.equal(groupOf('/public/kiosk-pairings'), 'kiosk')
})

/** A fresh mock (no storage, so no kiosk session carried over) on a clock the test moves. */
function setup() {
  let token = null
  let clock = Date.parse('2026-11-09T06:00:00Z')
  const calls = []
  const mock = createMockFetcher(parseSelection('all'), { getSearch: () => '', storage: null, now: () => clock, realFetch: async () => { throw new Error('no network') } })
  const fetcher = async (input, init) => { calls.push({ url: String(input), headers: { ...(init?.headers ?? {}) } }); return mock(input, init) }
  configureClient({ baseUrl: '', fetcher, getToken: () => token, onUnauthorized: () => {} })
  const kioskMe = async key => (await mock('/api/v1/kiosk/me', { headers: { 'X-Kiosk-Key': key } })).status
  return {
    calls, kioskMe,
    signIn: async who => { token = (await authApi.login({ email: MOCK_ACCOUNTS[who], password: MOCK_PASSWORDS[who] })).accessToken },
    advance: ms => { clock += ms },
    now: () => clock,
  }
}

test('mock: create → list (no code) → pair (normalized) → old key 401, new key works; the code is single use', async () => {
  const env = setup()
  await env.signIn('admin')
  const machine = (await machinesApi.list({ page: 0, size: 1, sort: 'code,asc' })).content[0]
  assert.equal(await env.kioskMe(SEED_ACTIVE_KEY), 200, 'the seed key works before pairing')

  const history = await kioskPairingApi.list(machine.id)
  assert.ok(history.length >= 2, 'seed history')
  assert.ok(history.every(row => !('code' in row)), 'the history never carries a code')
  assert.deepEqual([...new Set(history.map(row => row.status))].sort(), ['CANCELLED', 'EXPIRED'])

  const first = await kioskPairingApi.create(machine.id)
  assert.match(first.code, /^[0-9A-HJKMNP-TV-Z]{4}-[0-9A-HJKMNP-TV-Z]{4}$/)
  assert.equal(Date.parse(first.expiresAt) - env.now(), 10 * 60_000)
  assert.equal(first.machineCode, machine.code)
  // The seed's expired open code is closed by the system (cancelledBy null) when a code is made, like the backend.
  const seedExpired = history.find(row => row.status === 'EXPIRED')
  const closed = (await kioskPairingApi.list(machine.id)).find(row => row.id === seedExpired.id)
  assert.deepEqual([closed.status, closed.cancelledAt, closed.cancelledBy], ['CANCELLED', seedExpired.expiresAt, null])
  // A new code cancels the open one (by the person who created the new one).
  const second = await kioskPairingApi.create(machine.id)
  const afterSecond = await kioskPairingApi.list(machine.id)
  assert.equal(afterSecond.find(row => row.id === first.id).status, 'CANCELLED')
  assert.ok(afterSecond.find(row => row.id === first.id).cancelledBy)
  assert.equal(afterSecond.find(row => row.id === second.id).status, 'OPEN')
  assert.equal(afterSecond.filter(row => row.status === 'OPEN').length, 1)
  await assert.rejects(kioskPairingApi.pair({ code: first.code }), error => error.status === 400 && /^INVALID_PAIRING_CODE/.test(error.message))

  // Typed on the tablet: lower case, a space instead of the dash.
  const typed = second.code.toLowerCase().replace('-', ' ')
  env.calls.length = 0
  const paired = await kioskPairingApi.pair({ code: typed, deviceLabel: 'Tablet Thư viện' })
  assert.equal(env.calls[0].headers.Authorization, undefined, 'the public exchange never sends the admin token')
  assert.match(paired.kioskKey, /^fvk_/)
  assert.deepEqual(Object.keys(paired.machine).sort(), ['code', 'id', 'name', 'status'])
  assert.equal(paired.machine.id, machine.id)

  assert.equal(await env.kioskMe(SEED_ACTIVE_KEY), 401, 'the key in use was revoked')
  assert.equal(await env.kioskMe(paired.kioskKey), 200, 'the new key is accepted by the kiosk endpoints')

  const keys = await kioskCredentialsApi.list(machine.id)
  const fresh = keys.find(key => key.credentialId === paired.credentialId)
  assert.deepEqual([fresh.status, fresh.issuedVia, fresh.deviceLabel], ['ACTIVE', 'PAIRING', 'Tablet Thư viện'])
  assert.equal(fresh.lastUsedAt, new Date(env.now()).toISOString(), 'lastUsedAt follows kiosk use')
  const old = keys.find(key => key.keyPrefix === 'mockactive')
  assert.deepEqual([old.status, old.issuedVia], ['REVOKED', 'ADMIN'])
  assert.equal(old.revokedBy, second.createdBy ?? afterSecond.find(row => row.id === second.id).createdBy, 'revoked by the creator of the code')
  assert.equal(keys.filter(key => key.status === 'ACTIVE').length, 1)
  assert.ok(keys.every(key => !('apiKey' in key)))

  const used = (await kioskPairingApi.list(machine.id)).find(row => row.id === second.id)
  assert.deepEqual([used.status, used.usedCredentialId], ['USED', paired.credentialId])
  await assert.rejects(kioskPairingApi.pair({ code: second.code }), error => error.status === 400 && /^INVALID_PAIRING_CODE/.test(error.message))
  await assert.rejects(kioskPairingApi.cancel(machine.id, second.id), error => error.status === 409 && describePairingError(error, 'cancel').message === PAIRING_CLOSED)
  await assert.rejects(kioskPairingApi.cancel(machine.id, first.id), error => error.status === 409, 'already cancelled')
  await assert.rejects(kioskPairingApi.cancel(machine.id, '00000000-0000-0000-0000-000000000000'), error => error.status === 404)
})

test('mock: cancel, expiry, INACTIVE machine, body rules, the 5 per minute limit and STAFF 403', async () => {
  const env = setup()
  await env.signIn('admin')
  const machines = (await machinesApi.list({ page: 0, size: 10, sort: 'code,asc' })).content
  const machine = machines.find(row => row.status !== 'INACTIVE')

  const cancelled = await kioskPairingApi.create(machine.id)
  const result = await kioskPairingApi.cancel(machine.id, cancelled.id)
  assert.equal(result.status, 'CANCELLED')
  assert.equal('code' in result, false)
  await assert.rejects(kioskPairingApi.pair({ code: cancelled.code }), error => error.status === 400)

  const expiring = await kioskPairingApi.create(machine.id)
  env.advance(10 * 60_000)
  assert.equal((await kioskPairingApi.list(machine.id)).find(row => row.id === expiring.id).status, 'EXPIRED')
  await assert.rejects(kioskPairingApi.pair({ code: expiring.code }), error => error.status === 400 && /^INVALID_PAIRING_CODE/.test(error.message))

  env.advance(60_000)
  const valid = await kioskPairingApi.create(machine.id)
  await assert.rejects(kioskPairingApi.pair({ code: valid.code, extra: 1 }), error => error.status === 400 && !/INVALID_PAIRING_CODE/.test(error.message), 'unknown field')
  await assert.rejects(kioskPairingApi.pair({ code: valid.code, deviceLabel: 'x'.repeat(65) }), error => error.status === 400 && /64/.test(error.message))
  // Machine switched to INACTIVE after the code was made: pairing fails like a wrong code; creating is 409.
  await machinesApi.setStatus(machine.id, 'INACTIVE')
  await assert.rejects(kioskPairingApi.pair({ code: valid.code }), error => error.status === 400 && /^INVALID_PAIRING_CODE/.test(error.message))
  await assert.rejects(kioskPairingApi.create(machine.id), error => error.status === 409 && describePairingError(error, 'create').message === PAIRING_MACHINE_INACTIVE)
  // Three attempts in this minute so far; the fifth is the last one allowed, the sixth is 429 with Retry-After.
  await assert.rejects(kioskPairingApi.pair({ code: 'AAAA-AAAA' }), error => error.status === 400)
  await assert.rejects(kioskPairingApi.pair({ code: 'AAAA-AAAA' }), error => error.status === 400)
  await assert.rejects(kioskPairingApi.pair({ code: 'AAAA-AAAA' }), error => error.status === 429 && error.retryAfterSeconds > 0)
  env.advance(60_000)
  await assert.rejects(kioskPairingApi.pair({ code: 'AAAA-AAAA' }), error => error.status === 400, 'a new minute, a new window')
  await machinesApi.setStatus(machine.id, 'ACTIVE')

  // STAFF has no KIOSK_PAIRING_MANAGE.
  await env.signIn('staff')
  await assert.rejects(kioskPairingApi.list(machine.id), error => error.status === 403)
  await assert.rejects(kioskPairingApi.create(machine.id), error => error.status === 403)
  await assert.rejects(kioskPairingApi.cancel(machine.id, valid.id), error => error.status === 403)
})
