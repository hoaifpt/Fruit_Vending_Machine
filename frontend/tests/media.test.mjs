// Product / machine images (backend #80, docs/media-storage.md): client checks of a chosen file (type, size, content),
// Vietnamese errors of PUT/DELETE /products|machines/{id}/image, and which picture a list / detail / kiosk shows.
import test from 'node:test'
import assert from 'node:assert/strict'
import { ApiError } from '../src/api/client.ts'
import {
  IMAGE_LIMITS, IMAGE_TEXT, checkImageFile, describeImageError, fileFieldMessage, formatBytes, hasUploadedImage, imageOf, initialOf, sniffImageKind,
  thumbnailOf, validateImageFile,
} from '../src/admin/media.ts'
import { productImage } from '../src/kiosk/flow.ts'

const JPEG = [0xff, 0xd8, 0xff, 0xe0, 0, 0x10]
const PNG = [0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a, 0, 0]
const GIF = [0x47, 0x49, 0x46, 0x38, 0x39, 0x61]
/** File-like object whose first bytes are `head` (what validateImageFile reads). */
const file = (name, type, size, head = JPEG) => ({ name, type, size, slice: () => ({ arrayBuffer: async () => new Uint8Array(head).buffer }) })

test('limits follow the contract: 10 MB, JPEG/PNG only', () => {
  assert.equal(IMAGE_LIMITS.maxBytes, 10 * 1024 * 1024)
  assert.equal(IMAGE_LIMITS.accept, 'image/jpeg,image/png')
  assert.equal(formatBytes(512), '512 B')
  assert.equal(formatBytes(850 * 1024), '850 KB')
  assert.equal(formatBytes(2.4 * 1024 * 1024), '2,4 MB')
  assert.equal(formatBytes(-1), '—')
})

test('checkImageFile accepts JPEG/PNG by type or, without a type, by extension', () => {
  assert.deepEqual(checkImageFile({ name: 'xoai.jpg', type: 'image/jpeg', size: 1000 }), { ok: true })
  assert.deepEqual(checkImageFile({ name: 'xoai.PNG', type: 'image/png', size: 1000 }), { ok: true })
  assert.deepEqual(checkImageFile({ name: 'xoai.jpeg', type: '', size: 1000 }), { ok: true })
  assert.deepEqual(checkImageFile({ name: 'scan', type: 'image/jpeg', size: IMAGE_LIMITS.maxBytes }), { ok: true })
})

test('checkImageFile refuses other types, HEIC, empty and too large files with Vietnamese reasons', () => {
  const gif = checkImageFile({ name: 'a.gif', type: 'image/gif', size: 10 })
  assert.equal(gif.ok, false); assert.equal(gif.problem, 'type'); assert.match(gif.message, /JPEG hoặc PNG/)
  assert.equal(checkImageFile({ name: 'a.webp', type: 'image/webp', size: 10 }).problem, 'type')
  assert.equal(checkImageFile({ name: 'doc.pdf', type: '', size: 10 }).problem, 'type')
  assert.equal(checkImageFile({ name: 'IMG_1.HEIC', type: '', size: 10 }).problem, 'heic')
  assert.equal(checkImageFile({ name: 'x', type: 'image/heif', size: 10 }).problem, 'heic')
  assert.equal(checkImageFile({ name: 'a.jpg', type: 'image/jpeg', size: 0 }).problem, 'empty')
  const big = checkImageFile({ name: 'a.jpg', type: 'image/jpeg', size: IMAGE_LIMITS.maxBytes + 1 })
  assert.equal(big.problem, 'tooLarge'); assert.match(big.message, /10 MB/); assert.match(big.message, /Ảnh đã chọn: 10 MB/)
})

test('sniffImageKind reads the magic bytes like the server', () => {
  assert.equal(sniffImageKind(JPEG), 'jpeg')
  assert.equal(sniffImageKind(PNG), 'png')
  assert.equal(sniffImageKind(GIF), undefined)
  assert.equal(sniffImageKind([0xff, 0xd8]), undefined)
  assert.equal(sniffImageKind([]), undefined)
})

test('validateImageFile also checks the content: a renamed GIF is refused before upload', async () => {
  assert.deepEqual(await validateImageFile(file('a.jpg', 'image/jpeg', 2000)), { ok: true })
  assert.deepEqual(await validateImageFile(file('a.png', 'image/png', 2000, PNG)), { ok: true })
  const renamed = await validateImageFile(file('a.jpg', 'image/jpeg', 2000, GIF))
  assert.equal(renamed.ok, false); assert.equal(renamed.problem, 'type'); assert.match(renamed.message, /đổi đuôi/)
  // The quick check runs first: a too large file is not read at all.
  let read = false
  const large = { name: 'a.jpg', type: 'image/jpeg', size: IMAGE_LIMITS.maxBytes + 1, slice: () => { read = true; return { arrayBuffer: async () => new ArrayBuffer(0) } } }
  assert.equal((await validateImageFile(large)).problem, 'tooLarge'); assert.equal(read, false)
  // Unreadable bytes: left to the server.
  const unreadable = { name: 'a.jpg', type: 'image/jpeg', size: 10, slice: () => ({ arrayBuffer: () => Promise.reject(new Error('io')) }) }
  assert.deepEqual(await validateImageFile(unreadable), { ok: true })
})

test('describeImageError explains 400/403/404/413/415/429/503 in Vietnamese and keeps the status', () => {
  const field = describeImageError(new ApiError(400, 'Bad', { file: 'Unsupported image type' }), 'product')
  assert.equal(field.status, 400); assert.match(field.message, /JPEG hoặc PNG/)
  assert.match(describeImageError(new ApiError(400, 'Bad'), 'product').message, /25 megapixel/)
  assert.match(describeImageError(new ApiError(400, 'Bad'), 'machine', 'remove').message, /gỡ ảnh/)
  const forbidden = describeImageError(new ApiError(403, 'x'), 'machine')
  assert.equal(forbidden.status, 403); assert.match(forbidden.message, /ảnh máy/); assert.match(forbidden.message, /Quản trị viên/)
  assert.match(describeImageError(new ApiError(404, 'x'), 'product').message, /tải lại danh sách sản phẩm/)
  assert.match(describeImageError(new ApiError(413, 'x'), 'product').message, /10 MB/)
  assert.match(describeImageError(new ApiError(415, 'x'), 'product').message, /không được hỗ trợ/)
  assert.match(describeImageError(new ApiError(429, 'x'), 'product').message, /một phút/)
  const storage = describeImageError(new ApiError(503, 'x'), 'product')
  assert.equal(storage.status, 503); assert.match(storage.message, /chưa có gì thay đổi/)
  // 401, network errors and non-API errors are left as they are.
  const expired = new ApiError(401, 'Phiên đăng nhập đã hết hạn.')
  assert.equal(describeImageError(expired, 'product'), expired)
  const plain = new Error('x')
  assert.equal(describeImageError(plain, 'product'), plain)
})

test('fileFieldMessage turns the backend file messages into Vietnamese', () => {
  assert.match(fileFieldMessage('Image exceeds 25 megapixels'), /25 megapixel/)
  assert.equal(fileFieldMessage('File size exceeds 10MB'), IMAGE_TEXT.tooLarge)
  assert.match(fileFieldMessage('file is required'), /Chưa có tệp ảnh/)
  assert.match(fileFieldMessage('Not a JPEG or PNG image'), /JPEG hoặc PNG/)
  assert.match(fileFieldMessage('???'), /tối đa 10 MB/)
})

test('which picture is shown: thumbnail in lists, full image in details, upload detected by its thumbnail', () => {
  const uploaded = { imageUrl: 'https://cdn.test/p/1.jpg', thumbnailUrl: 'https://cdn.test/p/1-thumb.jpg' }
  const legacy = { imageUrl: 'https://old.test/mango.jpg', thumbnailUrl: null }
  assert.equal(thumbnailOf(uploaded), uploaded.thumbnailUrl)
  assert.equal(imageOf(uploaded), uploaded.imageUrl)
  assert.equal(thumbnailOf(legacy), legacy.imageUrl)
  assert.equal(hasUploadedImage(uploaded), true)
  assert.equal(hasUploadedImage(legacy), false)
  assert.equal(thumbnailOf({ imageUrl: '  ', thumbnailUrl: null }), undefined)
  assert.equal(imageOf(undefined), undefined)
  assert.equal(hasUploadedImage(null), false)
  // Unsafe or relative addresses are treated as no image.
  assert.equal(thumbnailOf({ imageUrl: 'javascript:alert(1)' }), undefined)
  assert.equal(imageOf({ imageUrl: 'http://evil.test/a.jpg' }), undefined)
  assert.equal(imageOf({ imageUrl: 'data:image/png;base64,iVBORw0KGgo=' }), 'data:image/png;base64,iVBORw0KGgo=')
})

test('initialOf keeps Vietnamese letters for the no-image box', () => {
  assert.equal(initialOf('ổi hồng'), 'Ổ')
  assert.equal(initialOf('  (mới) xoài'), 'M')
  assert.equal(initialOf('7 Eleven'), '7')
  assert.equal(initialOf(''), '?')
  assert.equal(initialOf(undefined), '?')
})

test('kiosk card picks the full image, the payment side the thumbnail, both fall back to the placeholder', () => {
  const product = { imageUrl: 'https://cdn.test/1.jpg', thumbnailUrl: 'https://cdn.test/1-thumb.jpg' }
  assert.equal(productImage(product.imageUrl || product.thumbnailUrl, '/ph.svg'), product.imageUrl)
  assert.equal(productImage(product.thumbnailUrl || product.imageUrl, '/ph.svg'), product.thumbnailUrl)
  const none = { imageUrl: null, thumbnailUrl: null }
  assert.equal(productImage(none.imageUrl || none.thumbnailUrl, '/ph.svg'), '/ph.svg')
})
