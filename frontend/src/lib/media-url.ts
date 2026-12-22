// Which image URLs a screen may put in <img src> (backend #80/#82, docs/media-storage.md). The backend answers absolute
// https URLs: public catalog images (products, machines) and short-lived signed URLs of the private container (work order
// evidence, customer report thumbnails). Development servers may be plain http on localhost. The mock API (VITE_API_MOCK)
// has no blob storage and answers the uploaded bytes as a base64 data:image URL of a raster type or an SVG placeholder;
// an <img> never runs script from them. Anything else (javascript:, relative paths, other hosts over http) is dropped.

const DATA_IMAGE = /^data:image\/(png|jpeg|svg\+xml);base64,[A-Za-z0-9+/=]+$/

/** The URL when it is safe to render as an image, else null (show the "no image" placeholder instead). */
export function safeMediaUrl(value: string | null | undefined): string | null {
  if (!value) return null
  if (value.startsWith('data:')) return DATA_IMAGE.test(value) ? value : null
  try {
    const url = new URL(value)
    if (url.protocol === 'https:') return url.toString()
    if (url.protocol === 'http:' && (url.hostname === 'localhost' || url.hostname === '127.0.0.1')) return url.toString()
  } catch { /* not an absolute URL */ }
  return null
}

/** Accept attribute of a photo input (JPEG/PNG; phones convert HEIC to JPEG on upload). */
export const IMAGE_ACCEPT = 'image/jpeg,image/png'
/** Upload limit of the media pipeline (10 MB); bigger files are refused before sending. */
export const MAX_IMAGE_BYTES = 10 * 1024 * 1024
