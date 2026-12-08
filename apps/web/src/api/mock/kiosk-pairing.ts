// Mock of the kiosk pairing of backend #78 (docs/kiosk-setup.md, api.yaml): an administrator (KIOSK_PAIRING_MANAGE)
// creates a one-time code for a machine, the tablet exchanges it on the public endpoint for the machine's kiosk key.
// Same rules as KioskPairingService: 8 Crockford base32 characters shown as XXXX-XXXX, valid 10 minutes, single use,
// one open code per machine (a new one cancels the previous), 409 MACHINE_INACTIVE on create, 409 PAIRING_CODE_CLOSED on
// cancel, every failed exchange the same 400 INVALID_PAIRING_CODE, 5 attempts / minute and 30 failures / 10 minutes
// → 429 with Retry-After. A successful exchange revokes the machine's ACTIVE key and issues a new one (issuedVia PAIRING).
// Messages in English as the backend sends them. The backend stores only an HMAC of the code; the mock keeps the
// normalized code in memory to match it, and never returns it after creation.
import { created, Form, MockHttpError, notFound, ok } from './http.ts'
import type { Reply } from './http.ts'
import type { HandlerContext, Route } from './handlers.ts'
import type { MockCredential, MockStore } from './seed.ts'

export const PAIRING_ALPHABET = '0123456789ABCDEFGHJKMNPQRSTVWXYZ'
export const PAIRING_TTL_MS = 10 * 60_000
const CODE_LENGTH = 8
const LABEL_MAX = 64
const ATTEMPT_WINDOW_MS = 60_000
const ATTEMPT_MAX = 5
const FAILURE_WINDOW_MS = 10 * 60_000
const FAILURE_MAX = 30
const LAST_USED_EVERY_MS = 60_000

export type PairingStatus = 'OPEN' | 'USED' | 'CANCELLED' | 'EXPIRED'
export interface MockPairingCode {
  id: string; machineId: string
  /** Normalized code (mock only; the backend keeps its HMAC). */
  code: string
  createdAt: string; expiresAt: string; createdBy: string
  usedAt: string | null; usedCredentialId: string | null; cancelledAt: string | null; cancelledBy: string | null
}
interface PairingState { codes: MockPairingCode[]; attempts: number[]; failures: number[] }

const iso = (ms: number) => new Date(ms).toISOString()
const newId = () => crypto.randomUUID()
const decode = (value: string) => decodeURIComponent(value)
const randomOf = (alphabet: string, length: number) => Array.from({ length }, () => alphabet[Math.floor(Math.random() * alphabet.length)]).join('')

/** Pairing state of one mock store, created on first use (the seed module stays untouched). */
const states = new WeakMap<MockStore, PairingState>()
function stateOf(store: MockStore, now: number): PairingState {
  let state = states.get(store)
  if (!state) {
    state = { codes: seedCodes(store, now), attempts: [], failures: [] }
    states.set(store, state)
  }
  return state
}

/** History of the first machine: a code cancelled by the administrator and one left to expire (no plaintext usable). */
function seedCodes(store: MockStore, now: number): MockPairingCode[] {
  const machine = store.machines[0], admin = store.users[0]
  if (!machine?.id || !admin) return []
  const day = 24 * 3_600_000
  const at = (ago: number) => iso(now - ago)
  return [
    { id: '81000000-0000-0000-0000-000000000001', machineId: machine.id, code: randomOf(PAIRING_ALPHABET, CODE_LENGTH), createdAt: at(3 * day), expiresAt: iso(now - 3 * day + PAIRING_TTL_MS), createdBy: admin.id, usedAt: null, usedCredentialId: null, cancelledAt: at(3 * day - 60_000), cancelledBy: admin.id },
    { id: '81000000-0000-0000-0000-000000000002', machineId: machine.id, code: randomOf(PAIRING_ALPHABET, CODE_LENGTH), createdAt: at(2 * day), expiresAt: iso(now - 2 * day + PAIRING_TTL_MS), createdBy: admin.id, usedAt: null, usedCredentialId: null, cancelledAt: null, cancelledBy: null },
  ]
}

/** Upper case, spaces and dashes removed, O → 0, I / L → 1; null unless 8 Crockford characters remain (KioskPairingService.normalize). */
export function normalizePairingCode(code: unknown): string | null {
  if (typeof code !== 'string') return null
  const value = code.toUpperCase().replace(/[ -]/g, '').replace(/O/g, '0').replace(/[IL]/g, '1')
  if (value.length !== CODE_LENGTH || [...value].some(char => !PAIRING_ALPHABET.includes(char))) return null
  return value
}

export function pairingStatus(code: Pick<MockPairingCode, 'usedAt' | 'cancelledAt' | 'expiresAt'>, now: number): PairingStatus {
  return code.usedAt ? 'USED' : code.cancelledAt ? 'CANCELLED' : Date.parse(code.expiresAt) > now ? 'OPEN' : 'EXPIRED'
}

const view = (code: MockPairingCode, now: number) => ({
  id: code.id, status: pairingStatus(code, now), createdAt: code.createdAt, expiresAt: code.expiresAt, createdBy: code.createdBy,
  usedAt: code.usedAt, usedCredentialId: code.usedCredentialId, cancelledAt: code.cancelledAt, cancelledBy: code.cancelledBy,
})

function findMachine(ctx: HandlerContext) {
  const machine = ctx.store.machines.find(candidate => candidate.id === decode(ctx.params.machineId))
  if (!machine) throw notFound('Machine not found')
  return machine
}

function createCode(ctx: HandlerContext): Reply {
  const machine = findMachine(ctx)
  if (machine.status === 'INACTIVE') throw new MockHttpError(409, 'MACHINE_INACTIVE: the machine is INACTIVE')
  const state = stateOf(ctx.store, ctx.now)
  const actor = ctx.user!.id
  for (const open of state.codes) {
    if (open.machineId !== machine.id || open.usedAt || open.cancelledAt) continue
    // An expired open code is closed by the system at its expiry; a usable one is cancelled by the new code's creator.
    const expired = Date.parse(open.expiresAt) <= ctx.now
    Object.assign(open, { cancelledAt: expired ? open.expiresAt : iso(ctx.now), cancelledBy: expired ? null : actor })
  }
  let code = randomOf(PAIRING_ALPHABET, CODE_LENGTH)
  while (state.codes.some(row => row.code === code)) code = randomOf(PAIRING_ALPHABET, CODE_LENGTH)
  const row: MockPairingCode = { id: newId(), machineId: machine.id!, code, createdAt: iso(ctx.now), expiresAt: iso(ctx.now + PAIRING_TTL_MS), createdBy: actor, usedAt: null, usedCredentialId: null, cancelledAt: null, cancelledBy: null }
  state.codes.push(row)
  return created({ id: row.id, code: `${code.slice(0, 4)}-${code.slice(4)}`, expiresAt: row.expiresAt, machineId: machine.id, machineCode: machine.code })
}

function listCodes(ctx: HandlerContext): Reply {
  const machine = findMachine(ctx)
  const rows = stateOf(ctx.store, ctx.now).codes.filter(row => row.machineId === machine.id)
  return ok([...rows].sort((a, b) => b.createdAt.localeCompare(a.createdAt)).map(row => view(row, ctx.now)))
}

function cancelCode(ctx: HandlerContext): Reply {
  const machine = findMachine(ctx)
  const row = stateOf(ctx.store, ctx.now).codes.find(candidate => candidate.id === decode(ctx.params.id) && candidate.machineId === machine.id)
  if (!row) throw notFound('Pairing code not found')
  if (row.usedAt || row.cancelledAt) throw new MockHttpError(409, 'PAIRING_CODE_CLOSED: the pairing code was already used or cancelled')
  Object.assign(row, { cancelledAt: iso(ctx.now), cancelledBy: ctx.user!.id })
  return ok(view(row, ctx.now))
}

function retryAfter(log: number[], windowMs: number, now: number): Record<string, string> {
  return { 'Retry-After': String(Math.max(1, Math.ceil((log[0] + windowMs - now) / 1000))) }
}

function pair(ctx: HandlerContext): Reply {
  const state = stateOf(ctx.store, ctx.now)
  const now = ctx.now
  // Counted before the body is read, like KioskPairingRateLimitInterceptor (the mock has a single client address).
  while (state.attempts.length && state.attempts[0] <= now - ATTEMPT_WINDOW_MS) state.attempts.shift()
  while (state.failures.length && state.failures[0] <= now - FAILURE_WINDOW_MS) state.failures.shift()
  if (state.failures.length >= FAILURE_MAX) throw new MockHttpError(429, 'Too many requests, try again later', undefined, retryAfter(state.failures, FAILURE_WINDOW_MS, now))
  if (state.attempts.length >= ATTEMPT_MAX) throw new MockHttpError(429, 'Too many requests, try again later', undefined, retryAfter(state.attempts, ATTEMPT_WINDOW_MS, now))
  state.attempts.push(now)

  const form = new Form(ctx.body, ['code', 'deviceLabel'])
  if (Object.keys(form.errors).length) throw new MockHttpError(400, 'Unknown request field')
  const body = ctx.body as { code?: unknown; deviceLabel?: unknown }
  if (body.deviceLabel !== undefined && body.deviceLabel !== null && typeof body.deviceLabel !== 'string') throw new MockHttpError(400, 'Invalid request body')
  const label = typeof body.deviceLabel === 'string' ? body.deviceLabel.trim() || null : null
  if (label && label.length > LABEL_MAX) throw new MockHttpError(400, 'deviceLabel must be at most 64 characters')

  const invalid = () => { state.failures.push(now); return new MockHttpError(400, 'INVALID_PAIRING_CODE: the pairing code is invalid or expired') }
  const normalized = normalizePairingCode(body.code)
  const row = normalized ? state.codes.find(candidate => candidate.code === normalized) : undefined
  const machine = row ? ctx.store.machines.find(candidate => candidate.id === row.machineId) : undefined
  if (!row || !machine || pairingStatus(row, now) !== 'OPEN' || machine.status === 'INACTIVE') throw invalid()

  const at = iso(now)
  for (const credential of ctx.store.credentials) {
    if (credential.machineId === machine.id && credential.status === 'ACTIVE') Object.assign(credential, { status: 'REVOKED', revokedAt: at, revokedBy: row.createdBy })
  }
  const keyPrefix = randomOf('0123456789abcdef', 12)
  const credential: MockCredential = {
    credentialId: newId(), machineId: machine.id!, apiKey: `fvk_${keyPrefix}_mock-${randomOf('0123456789abcdefghjkmnpqrstvwxyz', 24)}`, keyPrefix,
    status: 'ACTIVE', createdAt: at, createdBy: row.createdBy, issuedVia: 'PAIRING', deviceLabel: label, lastUsedAt: null,
  }
  ctx.store.credentials.push(credential)
  Object.assign(row, { usedAt: at, usedCredentialId: credential.credentialId })
  return created({ kioskKey: credential.apiKey, credentialId: credential.credentialId, machine: { id: machine.id, code: machine.code, name: machine.name, status: machine.status } })
}

/** KioskLastUsedRecorder: lastUsedAt of a key used by a kiosk request, at most once per minute. */
export function touchKioskCredential(credential: MockCredential | undefined, now: number): void {
  if (!credential || credential.status !== 'ACTIVE') return
  const last = credential.lastUsedAt ? Date.parse(credential.lastUsedAt) : NaN
  if (!(now - last < LAST_USED_EVERY_MS)) credential.lastUsedAt = iso(now)
}

function route(method: string, template: string, policy: Route['policy'], handle: Route['handle']): Route {
  return { method, pattern: new RegExp(`^${template.replace(/:(\w+)/g, '(?<$1>[^/]+)')}/?$`), policy, handle }
}

export const kioskPairingRoutes: Route[] = [
  route('GET', '/machines/:machineId/kiosk-pairing-codes', { permission: 'KIOSK_PAIRING_MANAGE' }, listCodes),
  route('POST', '/machines/:machineId/kiosk-pairing-codes', { permission: 'KIOSK_PAIRING_MANAGE' }, createCode),
  route('POST', '/machines/:machineId/kiosk-pairing-codes/:id/cancel', { permission: 'KIOSK_PAIRING_MANAGE' }, cancelCode),
  route('POST', '/public/kiosk-pairings', 'public', pair),
]
