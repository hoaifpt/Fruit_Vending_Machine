const MAX_IMAGE_BYTES = 10 * 1024 * 1024;
const MAX_DIMENSION = 1600;

export async function prepareImageForUpload(file: File): Promise<File> {
  if (!['image/jpeg', 'image/png', 'image/webp'].includes(file.type)) {
    throw new Error('Chỉ hỗ trợ ảnh định dạng JPEG hoặc PNG.');
  }
  if (file.size <= 1.5 * 1024 * 1024 && (file.type === 'image/jpeg' || file.type === 'image/png')) {
    return file;
  }

  const bitmap = await createImageBitmap(file);
  const scale = Math.min(1, MAX_DIMENSION / Math.max(bitmap.width, bitmap.height));
  const targetWidth = Math.max(1, Math.round(bitmap.width * scale));
  const targetHeight = Math.max(1, Math.round(bitmap.height * scale));

  const canvas = document.createElement('canvas');
  canvas.width = targetWidth;
  canvas.height = targetHeight;
  const ctx = canvas.getContext('2d');
  if (!ctx) {
    bitmap.close();
    if (file.size > MAX_IMAGE_BYTES) {
      throw new Error('Ảnh vượt quá 10 MB.');
    }
    return file;
  }

  ctx.drawImage(bitmap, 0, 0, targetWidth, targetHeight);
  bitmap.close();

  const outputType = file.type === 'image/png' ? 'image/png' : 'image/jpeg';
  const blob = await new Promise<Blob | null>((resolve) => {
    canvas.toBlob(resolve, outputType, 0.85);
  });

  if (!blob) {
    throw new Error('Không thể nén ảnh.');
  }
  if (blob.size > MAX_IMAGE_BYTES) {
    throw new Error('Ảnh sau khi nén vẫn vượt quá 10 MB.');
  }

  const ext = outputType === 'image/png' ? 'png' : 'jpg';
  const baseName = file.name.replace(/\.[^.]+$/, '');
  return new File([blob], `${baseName}.${ext}`, { type: outputType });
}
