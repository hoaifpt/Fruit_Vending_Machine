// A phone photo made smaller in the browser before it is sent. The backend keeps customer photos at 1600 px on the long
// side anyway, so nothing visible is lost, and a photo of several MB does not have to cross a slow phone network.

/** Long side in pixels, tried in order until the file fits. All are at or near the size the backend stores. */
const LONG_SIDES = [2400, 1600, 1200] as const
const QUALITY = 0.85

/** The photo as a JPEG of at most `maxBytes`, upright as the camera meant it; null when the browser cannot read it. */
export async function shrinkPhoto(photo: Blob & { name?: string }, maxBytes: number): Promise<File | null> {
  let image: ImageBitmap | undefined
  try {
    image = await createImageBitmap(photo, { imageOrientation: 'from-image' })
    for (const longSide of LONG_SIDES) {
      const scale = Math.min(1, longSide / Math.max(image.width, image.height))
      const canvas = document.createElement('canvas')
      canvas.width = Math.max(1, Math.round(image.width * scale))
      canvas.height = Math.max(1, Math.round(image.height * scale))
      const context = canvas.getContext('2d')
      if (!context) return null
      context.fillStyle = '#fff' // JPEG has no transparency: a see-through PNG would turn black
      context.fillRect(0, 0, canvas.width, canvas.height)
      context.imageSmoothingQuality = 'high'
      context.drawImage(image, 0, 0, canvas.width, canvas.height)
      const blob = await new Promise<Blob | null>(resolve => canvas.toBlob(resolve, 'image/jpeg', QUALITY))
      if (blob && blob.size <= maxBytes) return new File([blob], `${(photo.name ?? 'photo').replace(/\.[^.]*$/, '')}.jpg`, { type: 'image/jpeg' })
    }
    return null
  } catch {
    return null
  } finally {
    image?.close()
  }
}
