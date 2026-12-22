// Mock of the media pipeline of backend #80 (docs/media-storage.md): product and machine images (PUT/DELETE
// /products/{id}/image, /machines/{id}/image, ADMIN only) and the upload checks shared with the work order evidence of #82.
// The mock does not resize: the stored "image" and "thumbnail" are the uploaded bytes as a data:image URL, so a screen
// shows the real photo without a server (src/lib/media-url.ts lets data:image through for that reason).
import { MockHttpError, ok } from './http.ts'
import type { HandlerContext, Route } from './handlers.ts'
import { machineView } from './handlers.ts'
import { photoKind, photoSize } from './customer-reports.ts'
import type { MockStore } from './seed.ts'

/** Uploaded catalog image of a product or machine; `legacyImageUrl` is the product's typed imageUrl, shown again after DELETE. */
export interface MockCatalogImage { mediaId: string; imageUrl: string; thumbnailUrl: string; legacyImageUrl: string | null }
/** A checked upload: JPEG or PNG by content, ≤ 10 MB, ≤ 25 megapixels. */
export interface MockImage { contentType: 'image/jpeg' | 'image/png'; bytes: Uint8Array; width: number; height: number; hash: string; dataUrl: string }

export const MEDIA_LIMITS = { maxBytes: 10 * 1024 * 1024, maxPixels: 25_000_000 } as const

const newId = () => crypto.randomUUID()
const decode = (value: string) => decodeURIComponent(value)
const iso = (ms: number) => new Date(ms).toISOString()

/** data:image URL of the bytes (chunked so a 10 MB photo does not overflow the argument list). */
export function dataUrlOf(bytes: Uint8Array, contentType: string): string {
  let binary = ''
  for (let index = 0; index < bytes.length; index += 0x8000) binary += String.fromCharCode(...bytes.subarray(index, index + 0x8000))
  return `data:${contentType};base64,${btoa(binary)}`
}
/** FNV-1a of the bytes: same photo → same hash (DUPLICATE_PHOTO uses it like the backend's sha256). */
export function hashOf(bytes: Uint8Array): string {
  let hash = 0x811c9dc5
  for (const byte of bytes) hash = Math.imul(hash ^ byte, 0x01000193) >>> 0
  return `${hash.toString(16).padStart(8, '0')}-${bytes.length}`
}

/**
 * The multipart part `file` checked like MediaService: no other part, a file, JPEG/PNG by magic bytes (name and declared
 * type ignored), ≤ 10 MB, readable size ≤ 25 MP. Failures are 400 with fieldErrors.file; a missing part too.
 */
export function readImage(body: unknown, allowedParts: readonly string[] = ['file']): MockImage {
  const parts = body && typeof body === 'object' && !Array.isArray(body) ? body as Record<string, unknown> : {}
  const errors: Record<string, string> = {}
  for (const name of Object.keys(parts)) if (!allowedParts.includes(name)) errors[name] = 'Unknown part'
  const file = parts.file as { size?: unknown; bytes?: unknown } | undefined
  if (!file || typeof file !== 'object' || typeof file.size !== 'number' || !(file.bytes instanceof Uint8Array)) errors.file = 'A file is required'
  if (Object.keys(errors).length) throw new MockHttpError(400, 'Validation Failed', errors)
  const bytes = file!.bytes as Uint8Array
  const reject = (message: string) => { throw new MockHttpError(400, 'Validation Failed', { file: message }) }
  if (bytes.length > MEDIA_LIMITS.maxBytes) reject('The image is larger than 10 MB')
  const contentType = photoKind(bytes)
  if (!contentType) reject('The file must be a JPEG or PNG image')
  const size = photoSize(bytes)
  if (!size || !size.width || !size.height) reject('The image cannot be read')
  if (size!.width * size!.height > MEDIA_LIMITS.maxPixels) reject('The image is larger than 25 megapixels')
  return { contentType: contentType!, bytes, width: size!.width, height: size!.height, hash: hashOf(bytes), dataUrl: dataUrlOf(bytes, contentType!) }
}

const imageKey = (kind: 'product' | 'machine', id: string) => `${kind}:${id}`
export const catalogImageOf = (store: MockStore, kind: 'product' | 'machine', id: string | undefined): MockCatalogImage | undefined =>
  id ? store.catalogImages[imageKey(kind, id)] : undefined

/**
 * After PUT /products/{id} (handlers.ts): the typed imageUrl is the legacy text; while an image is uploaded the response
 * keeps showing the uploaded one and the text waits for a DELETE of the image.
 */
export function syncProductImage(store: MockStore, product: MockStore['products'][number]) {
  const image = catalogImageOf(store, 'product', product.id)
  if (!image) { product.thumbnailUrl = null; return }
  image.legacyImageUrl = product.imageUrl ?? null
  product.imageUrl = image.imageUrl
  product.thumbnailUrl = image.thumbnailUrl
}

function route(method: string, template: string, policy: Route['policy'], handle: Route['handle']): Route {
  const source = template.replace(/:(\w+)/g, '(?<$1>[^/]+)')
  return { method, pattern: new RegExp(`^${source}/?$`), policy, handle }
}
function findIn<T extends { id?: string }>(rows: T[], raw: string, what: string): T {
  const id = decode(raw)
  const row = rows.find(candidate => candidate.id === id)
  if (!row) throw new MockHttpError(404, `${what} not found`)
  return row
}
function upload(ctx: HandlerContext, kind: 'product' | 'machine', row: { id?: string; imageUrl?: string | null; thumbnailUrl?: string | null; updatedAt?: string }) {
  const image = readImage(ctx.body)
  const previous = catalogImageOf(ctx.store, kind, row.id)
  const entry: MockCatalogImage = {
    mediaId: newId(), imageUrl: image.dataUrl, thumbnailUrl: image.dataUrl,
    legacyImageUrl: previous ? previous.legacyImageUrl : kind === 'product' ? row.imageUrl ?? null : null,
  }
  ctx.store.catalogImages[imageKey(kind, row.id!)] = entry
  Object.assign(row, { imageUrl: entry.imageUrl, thumbnailUrl: entry.thumbnailUrl, updatedAt: iso(ctx.now) })
}
function remove(ctx: HandlerContext, kind: 'product' | 'machine', row: { id?: string; imageUrl?: string | null; thumbnailUrl?: string | null; updatedAt?: string }) {
  const previous = catalogImageOf(ctx.store, kind, row.id)
  if (!previous) return // idempotent: nothing uploaded, nothing changes
  delete ctx.store.catalogImages[imageKey(kind, row.id!)]
  Object.assign(row, { imageUrl: kind === 'product' ? previous.legacyImageUrl : null, thumbnailUrl: null, updatedAt: iso(ctx.now) })
}
export const mediaRoutes: Route[] = [
  route('PUT', '/products/:id/image', 'admin', ctx => {
    const product = findIn(ctx.store.products, ctx.params.id, 'Product')
    upload(ctx, 'product', product)
    return ok(product)
  }),
  route('DELETE', '/products/:id/image', 'admin', ctx => {
    const product = findIn(ctx.store.products, ctx.params.id, 'Product')
    remove(ctx, 'product', product)
    return ok(product)
  }),
  route('PUT', '/machines/:id/image', 'admin', ctx => {
    const machine = findIn(ctx.store.machines, ctx.params.id, 'Machine')
    upload(ctx, 'machine', machine)
    return ok(machineView(ctx.store, machine, ctx.now))
  }),
  route('DELETE', '/machines/:id/image', 'admin', ctx => {
    const machine = findIn(ctx.store.machines, ctx.params.id, 'Machine')
    remove(ctx, 'machine', machine)
    return ok(machineView(ctx.store, machine, ctx.now))
  }),
]
