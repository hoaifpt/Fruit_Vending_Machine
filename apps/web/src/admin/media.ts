// Product and machine images (backend #80, docs/media-storage.md): rules that do not need React, unit-tested in
// tests/media.test.mjs. PUT /products/{id}/image and PUT /machines/{id}/image take one multipart part `file`, JPEG or PNG
// by content, at most 10 MB and 25 megapixels; DELETE removes the uploaded image (idempotent). Responses carry `imageUrl`
// (uploaded image, else for products the legacy URL text, else null) and `thumbnailUrl` (400 px, only with an upload).
// The browser checks type and size before sending, so a wrong file never travels; the server checks again by content.
import { ApiError } from '../api/client.ts'
import { safeMediaUrl } from '../lib/media-url.ts'

export const IMAGE_LIMITS = {
  /** Multipart limit of the backend (413 above it). */
  maxBytes: 10 * 1024 * 1024,
  maxMegapixels: 25,
  /** `accept` of the file input: what the server takes (iOS Safari turns HEIC into JPEG on upload). */
  accept: 'image/jpeg,image/png',
} as const

export type ImageKind = 'jpeg' | 'png'
export interface FileLike { name?: string; size: number; type?: string }
export type ImageProblem = 'empty' | 'type' | 'heic' | 'tooLarge'
export type ImageCheck = { ok: true } | { ok: false; problem: ImageProblem; message: string }

const sizeNumber = new Intl.NumberFormat('vi-VN', { maximumFractionDigits: 1 })
/** `850 KB`, `2,4 MB` (Vietnamese decimal comma). */
export function formatBytes(bytes: number): string {
  if (!Number.isFinite(bytes) || bytes < 0) return '—'
  if (bytes < 1024) return `${bytes} B`
  if (bytes < 1024 * 1024) return `${sizeNumber.format(Math.round(bytes / 1024))} KB`
  return `${sizeNumber.format(bytes / (1024 * 1024))} MB`
}

export const IMAGE_TEXT: Record<ImageProblem, string> = {
  empty: 'Tệp ảnh rỗng. Hãy chọn lại ảnh.',
  type: 'Chỉ nhận ảnh JPEG hoặc PNG. Hãy chọn ảnh .jpg, .jpeg hoặc .png.',
  heic: 'Ảnh HEIC/HEIF chưa được hỗ trợ. Hãy xuất ảnh sang JPEG (trên iPhone: Cài đặt › Camera › Định dạng › Tương thích nhất) rồi chọn lại.',
  tooLarge: `Ảnh lớn hơn ${formatBytes(IMAGE_LIMITS.maxBytes)}. Hãy chọn ảnh nhỏ hơn hoặc giảm kích thước ảnh rồi thử lại.`,
}

const fail = (problem: ImageProblem, detail = ''): ImageCheck => ({ ok: false, problem, message: detail ? `${IMAGE_TEXT[problem]} ${detail}` : IMAGE_TEXT[problem] })
const extensionOf = (name = '') => /\.(\w+)$/.exec(name.trim())?.[1]?.toLowerCase() ?? ''

/**
 * Quick check of a chosen file from its declared type, name and size (no bytes read). The type is taken from the MIME type,
 * else from the extension (some systems give no type). HEIC is named apart because it is the usual phone surprise.
 */
export function checkImageFile(file: FileLike): ImageCheck {
  const type = (file.type ?? '').toLowerCase(), extension = extensionOf(file.name)
  if (/hei[cf]/.test(type) || extension === 'heic' || extension === 'heif') return fail('heic')
  const declared = type === 'image/jpeg' || type === 'image/jpg' || type === 'image/pjpeg' || type === 'image/png'
  const byName = !type && ['jpg', 'jpeg', 'jpe', 'png'].includes(extension)
  if (!declared && !byName) return fail('type')
  if (!(file.size > 0)) return fail('empty')
  if (file.size > IMAGE_LIMITS.maxBytes) return fail('tooLarge', `Ảnh đã chọn: ${formatBytes(file.size)}.`)
  return { ok: true }
}

/** JPEG (`FF D8 FF`) or PNG (`89 50 4E 47 0D 0A 1A 0A`) from the first bytes, as the server decides; undefined otherwise. */
export function sniffImageKind(bytes: ArrayLike<number>): ImageKind | undefined {
  if (bytes.length >= 3 && bytes[0] === 0xff && bytes[1] === 0xd8 && bytes[2] === 0xff) return 'jpeg'
  const png = [0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]
  if (bytes.length >= png.length && png.every((byte, index) => bytes[index] === byte)) return 'png'
  return undefined
}

/**
 * Full client check before an upload: `checkImageFile`, then the first bytes (a renamed .gif or a broken file is refused
 * here instead of by a 400). A file whose bytes cannot be read is left to the server.
 */
export async function validateImageFile(file: FileLike & { slice?: (start: number, end: number) => { arrayBuffer(): Promise<ArrayBuffer> } }): Promise<ImageCheck> {
  const quick = checkImageFile(file)
  if (!quick.ok || typeof file.slice !== 'function') return quick
  let head: Uint8Array
  try { head = new Uint8Array(await file.slice(0, 16).arrayBuffer()) } catch { return quick }
  return sniffImageKind(head) ? quick : fail('type', 'Nội dung tệp không phải ảnh JPEG/PNG (có thể chỉ đổi đuôi tên tệp).')
}

export type ImageOwner = 'product' | 'machine'
const OWNER: Record<ImageOwner, { noun: string; list: string }> = {
  product: { noun: 'sản phẩm', list: 'danh sách sản phẩm' },
  machine: { noun: 'máy', list: 'trang máy' },
}

/** English bean-validation / media messages of `fieldErrors.file` in Vietnamese; unknown ones get the generic rule. */
export function fileFieldMessage(message: string): string {
  if (/megapixel|dimension|resolution|too many pixels/i.test(message)) return `Ảnh có quá nhiều điểm ảnh (tối đa ${IMAGE_LIMITS.maxMegapixels} megapixel). Hãy giảm kích thước ảnh rồi thử lại.`
  if (/size|large|exceed|10 ?MB/i.test(message)) return IMAGE_TEXT.tooLarge
  if (/required|missing|empty|must not be/i.test(message)) return 'Chưa có tệp ảnh. Hãy chọn ảnh rồi thử lại.'
  if (/jpe?g|png|type|format|unsupported|decode|image/i.test(message)) return `${IMAGE_TEXT.type} Tệp có thể bị hỏng hoặc chỉ đổi đuôi tên.`
  return `Ảnh không hợp lệ: chỉ nhận JPEG hoặc PNG, tối đa ${formatBytes(IMAGE_LIMITS.maxBytes)} và ${IMAGE_LIMITS.maxMegapixels} megapixel.`
}

/**
 * Vietnamese explanation, with the next step, of a failed upload / removal. Returns an ApiError with the same status so
 * callers can still branch on it (404 → reload). 401 and network errors keep the client's message.
 */
export function describeImageError(error: unknown, owner: ImageOwner, action: 'upload' | 'remove' = 'upload'): unknown {
  if (!(error instanceof ApiError)) return error
  const { noun, list } = OWNER[owner]
  switch (error.status) {
    case 400: {
      const file = error.fieldErrors.file
      if (file) return new ApiError(400, fileFieldMessage(file), error.fieldErrors)
      return new ApiError(400, action === 'upload'
        ? `Máy chủ không nhận ảnh này: chỉ nhận JPEG hoặc PNG, tối đa ${formatBytes(IMAGE_LIMITS.maxBytes)} và ${IMAGE_LIMITS.maxMegapixels} megapixel. Hãy chọn ảnh khác.`
        : `Yêu cầu gỡ ảnh không hợp lệ. Hãy tải lại ${list} rồi thử lại.`, error.fieldErrors)
    }
    case 403: return new ApiError(403, `Tài khoản của bạn không có quyền đổi ảnh ${noun}. Chỉ Quản trị viên được tải lên hoặc gỡ ảnh.`)
    case 404: return new ApiError(404, `Không tìm thấy ${noun} này nữa (có thể đường dẫn đã cũ). Hãy tải lại ${list}.`)
    case 413: return new ApiError(413, `Ảnh quá lớn so với giới hạn tải lên (${formatBytes(IMAGE_LIMITS.maxBytes)}). Hãy chọn ảnh nhỏ hơn.`)
    case 415: return new ApiError(415, `Định dạng tệp không được hỗ trợ. ${IMAGE_TEXT.type}`)
    case 429: return new ApiError(429, 'Bạn đang tải ảnh quá nhanh. Hãy chờ khoảng một phút rồi thử lại.', {}, error.retryAfterSeconds)
    case 503: return new ApiError(503, `Kho lưu ảnh đang tạm thời gián đoạn nên chưa có gì thay đổi. Hãy thử lại sau ít phút; ảnh hiện tại của ${noun} vẫn giữ nguyên.`)
    default: return error
  }
}

/** Image fields shared by ProductResponse, MachineResponse and the kiosk catalog. */
export interface ImageFields { imageUrl?: string | null; thumbnailUrl?: string | null }

/** Only URLs safe in <img src> (https, localhost, the mock's data:image); anything else counts as no image. */
const clean = (url: string | null | undefined) => safeMediaUrl(url?.trim()) ?? undefined
/** Whether an image was uploaded (only uploads have a thumbnail); a legacy URL text alone is not an upload. */
export const hasUploadedImage = (entity: ImageFields | null | undefined) => !!clean(entity?.thumbnailUrl)
/** Small picture of a list row: the thumbnail, else the full image (legacy URL), else none. */
export const thumbnailOf = (entity: ImageFields | null | undefined) => clean(entity?.thumbnailUrl) ?? clean(entity?.imageUrl)
/** Large picture of a detail: the full image, else the thumbnail, else none. */
export const imageOf = (entity: ImageFields | null | undefined) => clean(entity?.imageUrl) ?? clean(entity?.thumbnailUrl)

/** First letter of a name (Vietnamese letters kept, accents and all), for the box shown without an image. */
export function initialOf(name: string | null | undefined): string {
  const letter = /\p{L}|\p{N}/u.exec(name ?? '')?.[0]
  return letter ? letter.toLocaleUpperCase('vi-VN') : '?'
}
