// BE #166 (B8): product, batch, machine, slot and customer report edits send the optional `version` last read; a stale
// one is 409 STALE_VERSION, shown in one Vietnamese line while the screen reloads.
import test from 'node:test'
import assert from 'node:assert/strict'
import { ApiError, configureClient } from '../src/api/client.ts'
import { authApi, machinesApi, productsApi, slotsApi, withVersion } from '../src/api/resources.ts'
import { createMockFetcher, parseSelection } from '../src/api/mock/fetcher.ts'
import { MOCK_ACCOUNTS, MOCK_PASSWORDS } from '../src/api/mock/seed.ts'
import { STALE_TEXT_VI, isStale, staleError } from '../src/admin/form-error.ts'

test('withVersion adds the version only when the screen has one', () => {
  assert.deepEqual(withVersion({ status: 'ACTIVE' }, 3), { status: 'ACTIVE', version: 3 })
  assert.deepEqual(withVersion({ status: 'ACTIVE' }, undefined), { status: 'ACTIVE' })
  assert.deepEqual(withVersion({ status: 'ACTIVE' }, null), { status: 'ACTIVE' })
})

test('staleError turns 409 STALE_VERSION into the Vietnamese line and leaves other errors alone', () => {
  const stale = new ApiError(409, 'STALE_VERSION: product was changed', {}, undefined, { code: 'STALE_VERSION' })
  assert.equal(isStale(stale), true)
  assert.equal(staleError(stale).message, STALE_TEXT_VI)
  assert.equal(isStale(new ApiError(409, 'STALE_VERSION: prefix only')), true)
  const other = new ApiError(409, 'COLUMN_OPEN: x')
  assert.equal(staleError(other), other)
})

test('mock: an old version is refused, the current one passes and moves it on, none is not checked', async () => {
  const state = { token: null }
  const fetcher = createMockFetcher(parseSelection('all'), { getSearch: () => '', now: () => Date.now(), realFetch: async () => { throw new Error('no network') } })
  configureClient({ baseUrl: '', fetcher, getToken: () => state.token, onUnauthorized: () => {} })
  state.token = (await authApi.login({ email: MOCK_ACCOUNTS.admin, password: MOCK_PASSWORDS.admin })).accessToken
  const stale = error => error instanceof ApiError && error.status === 409 && isStale(error)

  const product = (await productsApi.list({ size: 1 })).content[0]
  const body = { name: product.name, description: product.description ?? null, price: product.price, imageUrl: product.imageUrl ?? null }
  const saved = await productsApi.update(product.id, withVersion(body, product.version))
  assert.equal(saved.version, (product.version ?? 0) + 1)
  await assert.rejects(productsApi.update(product.id, withVersion(body, product.version)), stale)
  await assert.rejects(productsApi.setStatus(product.id, 'INACTIVE', product.version), stale)
  assert.ok(await productsApi.update(product.id, body), 'no version: no check')

  const machine = await machinesApi.get('20000000-0000-0000-0000-000000000001')
  const slot = (await slotsApi.list(machine.id, { size: 1 })).content[0]
  const moved = await slotsApi.setStatus(machine.id, slot.id, slot.status === 'ACTIVE' ? 'INACTIVE' : 'ACTIVE', slot.version)
  assert.equal(moved.version, (slot.version ?? 0) + 1)
  await assert.rejects(slotsApi.setStatus(machine.id, slot.id, slot.status, slot.version), stale)
})
