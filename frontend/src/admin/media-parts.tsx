// Product / machine images (backend #80): the small picture of a list row and the image panel of a form or detail page
// (choose a JPEG/PNG ≤ 10 MB, preview, upload or replace, remove after a confirmation). Rules live in ./media.ts.
// Only ADMIN (PRODUCT_WRITE / MACHINE_WRITE) gets the buttons; others see the image read only.
import { useEffect, useId, useRef, useState } from 'react'
import type { ReactNode } from 'react'
import { ImageOff, ImagePlus, ImageUp, Trash2 } from 'lucide-react'
import { toast } from 'sonner'
import { Button } from '../components/ui/button.tsx'
import { cn } from '../lib/cn.ts'
import { ConfirmDialog } from './kit.tsx'
import { IMAGE_LIMITS, describeImageError, formatBytes, hasUploadedImage, imageOf, initialOf, thumbnailOf, validateImageFile } from './media.ts'
import type { ImageFields, ImageOwner } from './media.ts'
import { errorMessage } from './useApi.ts'

/**
 * Thumbnail of a list row, lazy loaded, `alt` = the name. Without an image, or when it fails to load, a box with the
 * name's first letter (or `icon`) takes its place, hidden from screen readers (the name is read in the row anyway).
 */
export function Thumb({ entity, name, icon, className }: { entity: ImageFields | null | undefined; name: string; icon?: ReactNode; className?: string }) {
  const src = thumbnailOf(entity)
  // The src that failed: a new src (image replaced) is tried again without an effect.
  const [failed, setFailed] = useState<string>()
  const box = cn('size-10 shrink-0 rounded-md border bg-muted', className)
  if (!src || failed === src) {
    return <span aria-hidden="true" className={cn(box, 'grid place-items-center text-sm font-semibold text-muted-foreground')}>{icon ?? initialOf(name)}</span>
  }
  return <img src={src} alt={name} loading="lazy" decoding="async" width={40} height={40} draggable={false}
    className={cn(box, 'object-cover')} onError={() => setFailed(src)} />
}

/** Large picture with its own load-failure fallback. */
function Picture({ src, alt }: { src: string; alt: string }) {
  const [failed, setFailed] = useState<string>()
  if (failed === src) return <span className="grid h-full place-items-center gap-1 p-3 text-center text-xs text-muted-foreground">
    <ImageOff aria-hidden="true" className="size-6" />Không tải được ảnh. Kiểm tra kết nối rồi tải lại trang.
  </span>
  return <img src={src} alt={alt} decoding="async" className="size-full object-contain" onError={() => setFailed(src)} />
}

interface Chosen { file: File; url: string }

/**
 * Image panel. `upload` / `remove` call the API and resolve to the entity with its new image fields; `onChanged` gets it
 * (the parent reloads or keeps it). A chosen file is checked (type by content, size) and previewed before it is sent.
 */
export function ImagePanel({ owner, name, image, canWrite, upload, remove, onChanged, focusKey, readOnlyNote, heading: Heading = 'h3', className }: {
  owner: ImageOwner; name: string; image: ImageFields; canWrite: boolean
  upload: (file: File) => Promise<ImageFields>
  remove: () => Promise<ImageFields>
  onChanged: (updated: ImageFields) => void
  /** Prefix of the `data-focus-key` of the buttons (focus comes back to them after the confirmation). */
  focusKey: string
  /** Line shown to people who may only look. */
  readOnlyNote?: string
  /** Level of the panel title in the page outline (h3 inside a sheet, h2 as a page section). */
  heading?: 'h2' | 'h3'
  className?: string
}) {
  const titleId = useId(), statusId = useId()
  const input = useRef<HTMLInputElement>(null)
  const [chosen, setChosen] = useState<Chosen | null>(null)
  const [problem, setProblem] = useState('')
  const [checking, setChecking] = useState(false)
  const [uploading, setUploading] = useState(false)
  const [confirming, setConfirming] = useState(false)
  const noun = owner === 'product' ? 'sản phẩm' : 'máy'
  const current = imageOf(image)
  const uploaded = hasUploadedImage(image)

  // The preview's object URL is released when it is replaced, cleared or the panel goes away.
  useEffect(() => () => { if (chosen) URL.revokeObjectURL(chosen.url) }, [chosen])

  async function pick(file: File | undefined) {
    if (input.current) input.current.value = ''
    if (!file) return
    setProblem(''); setChecking(true)
    const check = await validateImageFile(file)
    setChecking(false)
    if (!check.ok) { setProblem(check.message); return }
    setChosen({ file, url: URL.createObjectURL(file) })
  }
  async function send() {
    if (!chosen || uploading) return
    setUploading(true); setProblem('')
    try {
      const updated = await upload(chosen.file)
      setChosen(null)
      toast.success(uploaded || current ? 'Đã thay ảnh' : 'Đã tải ảnh lên', { description: name })
      onChanged(updated)
    } catch (error) {
      setProblem(errorMessage(describeImageError(error, owner, 'upload')))
    } finally { setUploading(false) }
  }

  const busy = checking || uploading
  const caption = chosen
    ? `Xem trước, chưa lưu: ${chosen.file.name || 'ảnh đã chọn'} (${formatBytes(chosen.file.size)}).`
    : uploaded
      ? (owner === 'product' ? 'Ảnh đã tải lên. Kiosk và danh sách hiển thị ảnh này.' : 'Ảnh đã tải lên, giúp nhân viên nhận đúng máy tại chỗ.')
      : current
        ? 'Ảnh lấy từ đường dẫn nhập tay (cách cũ). Tải ảnh lên để thay; ảnh tải lên luôn được ưu tiên.'
        : `Chưa có ảnh ${noun}.`

  return <section aria-labelledby={titleId} aria-busy={busy} className={cn('mb-4 rounded-lg border px-3.5 py-3', className)}>
    <Heading id={titleId} className={Heading === 'h2' ? 'mb-3 text-base font-semibold' : 'mb-2.5 text-[13px] font-medium'}>Ảnh {noun}</Heading>
    <div className="flex flex-wrap items-start gap-3.5">
      <div className="grid size-32 shrink-0 place-items-center overflow-hidden rounded-lg border bg-muted max-[420px]:size-28">
        {chosen
          ? <img src={chosen.url} alt={`Ảnh mới của ${name} (xem trước)`} className="size-full object-contain" />
          : current
            ? <Picture key={current} src={current} alt={name} />
            : <span aria-hidden="true" className="text-3xl font-extrabold text-muted-foreground">{initialOf(name)}</span>}
      </div>
      <div className="grid min-w-0 flex-1 basis-56 gap-2">
        <p className="text-[13px] break-words text-muted-foreground">{caption}</p>
        {canWrite
          ? <>
            <input ref={input} type="file" accept={IMAGE_LIMITS.accept} hidden onChange={event => void pick(event.target.files?.[0])} />
            <div className="flex flex-wrap gap-2">
              {chosen
                ? <>
                  <Button type="button" size="sm" className="max-sm:h-11" disabled={uploading} onClick={() => void send()} aria-describedby={statusId}>
                    <ImageUp aria-hidden="true" />{uploading ? 'Đang tải lên…' : current ? 'Lưu ảnh mới' : 'Tải ảnh lên'}</Button>
                  <Button type="button" size="sm" variant="outline" className="max-sm:h-11" disabled={uploading} onClick={() => input.current?.click()}>Chọn ảnh khác</Button>
                  <Button type="button" size="sm" variant="ghost" className="max-sm:h-11" disabled={uploading} onClick={() => { setChosen(null); setProblem('') }}>Bỏ chọn</Button>
                </>
                : <>
                  <Button type="button" size="sm" variant="outline" className="max-sm:h-11" data-focus-key={`${focusKey}-choose`} disabled={busy} onClick={() => input.current?.click()}>
                    <ImagePlus aria-hidden="true" />{current ? 'Thay ảnh' : 'Chọn ảnh'}</Button>
                  {uploaded && <Button type="button" size="sm" variant="destructive-ghost" className="max-sm:h-11" data-focus-key={`${focusKey}-remove`} disabled={busy}
                    aria-label={`Gỡ ảnh ${noun} ${name}`} onClick={() => setConfirming(true)}><Trash2 aria-hidden="true" />Gỡ ảnh</Button>}
                </>}
            </div>
            <p id={statusId} className="text-xs text-muted-foreground">JPEG hoặc PNG, tối đa {formatBytes(IMAGE_LIMITS.maxBytes)}. Ảnh được xoay đúng chiều, xóa thông tin vị trí và thu nhỏ khi lưu.</p>
            <p role="status" className="sr-only">{checking ? 'Đang kiểm tra ảnh…' : uploading ? 'Đang tải ảnh lên…' : ''}</p>
          </>
          : readOnlyNote && <p className="text-xs text-muted-foreground">{readOnlyNote}</p>}
        {problem && <p role="alert" className="rounded-md border border-destructive/30 bg-destructive/8 px-3 py-2 text-[13px] text-destructive">{problem}</p>}
      </div>
    </div>
    {confirming && <ConfirmDialog title={`Gỡ ảnh của “${name}”?`} confirmLabel="Gỡ ảnh" danger close={() => setConfirming(false)} successMessage="Đã gỡ ảnh" successDescription={name}
      message={owner === 'product'
        ? <>Ảnh tải lên sẽ không còn hiện trên kiosk và trong danh sách. Nếu sản phẩm có đường dẫn ảnh nhập tay từ trước, ảnh đó sẽ hiện lại. Có thể tải ảnh mới bất cứ lúc nào.</>
        : <>Ảnh máy sẽ không còn hiện trong danh sách và chi tiết máy. Có thể tải ảnh mới bất cứ lúc nào.</>}
      onConfirm={async () => {
        let updated: ImageFields
        try { updated = await remove() } catch (error) { throw describeImageError(error, owner, 'remove') }
        onChanged(updated)
      }} />}
  </section>
}

/**
 * Image chosen in a create form, before the record exists: checked and previewed here, sent by the form right after
 * the record is created (`onChange(null)` when the choice is dropped).
 */
export function ImagePicker({ owner, name, file, onChange }: { owner: ImageOwner; name: string; file: File | null; onChange: (file: File | null) => void }) {
  const titleId = useId(), statusId = useId()
  const input = useRef<HTMLInputElement>(null)
  const [problem, setProblem] = useState('')
  const [checking, setChecking] = useState(false)
  const [url, setUrl] = useState<string | null>(null)
  const noun = owner === 'product' ? 'sản phẩm' : 'máy'

  // Preview URL follows the chosen file and is released when it changes or the form closes.
  useEffect(() => {
    if (!file) { setUrl(null); return }
    const next = URL.createObjectURL(file)
    setUrl(next)
    return () => URL.revokeObjectURL(next)
  }, [file])

  async function pick(chosen: File | undefined) {
    if (input.current) input.current.value = ''
    if (!chosen) return
    setProblem(''); setChecking(true)
    const check = await validateImageFile(chosen)
    setChecking(false)
    if (!check.ok) { setProblem(check.message); return }
    onChange(chosen)
  }

  return <section aria-labelledby={titleId} aria-busy={checking} className="mb-4 rounded-lg border px-3.5 py-3">
    <h3 id={titleId} className="mb-2.5 text-[13px] font-medium">Ảnh {noun} (không bắt buộc)</h3>
    <div className="flex flex-wrap items-start gap-3.5">
      <button type="button" onClick={() => input.current?.click()} aria-label={file ? `Chọn ảnh khác cho ${name || noun}` : `Chọn ảnh ${noun}`}
        className="grid size-32 shrink-0 cursor-pointer place-items-center overflow-hidden rounded-lg border border-dashed bg-muted outline-none hover:border-ring focus-visible:ring-3 focus-visible:ring-ring/40 max-[420px]:size-28">
        {url
          ? <img src={url} alt="" className="size-full object-contain" />
          : <span className="grid justify-items-center gap-1 text-xs text-muted-foreground"><ImagePlus aria-hidden="true" className="size-6" />Chọn ảnh</span>}
      </button>
      <div className="grid min-w-0 flex-1 basis-56 gap-2">
        <p className="text-[13px] break-words text-muted-foreground">
          {file ? `Đã chọn: ${file.name || 'ảnh'} (${formatBytes(file.size)}). Ảnh được tải lên ngay khi bấm nút lưu.` : `Chưa chọn ảnh. Có thể thêm sau bằng nút “Sửa”.`}
        </p>
        <input ref={input} type="file" accept={IMAGE_LIMITS.accept} hidden onChange={event => void pick(event.target.files?.[0])} />
        <div className="flex flex-wrap gap-2">
          <Button type="button" size="sm" variant="outline" className="max-sm:h-11" disabled={checking} aria-describedby={statusId} onClick={() => input.current?.click()}>
            <ImagePlus aria-hidden="true" />{file ? 'Chọn ảnh khác' : 'Chọn ảnh'}</Button>
          {file && <Button type="button" size="sm" variant="ghost" className="max-sm:h-11" onClick={() => { onChange(null); setProblem('') }}>Bỏ chọn</Button>}
        </div>
        <p id={statusId} className="text-xs text-muted-foreground">JPEG hoặc PNG, tối đa {formatBytes(IMAGE_LIMITS.maxBytes)}.</p>
        <p role="status" className="sr-only">{checking ? 'Đang kiểm tra ảnh…' : ''}</p>
        {problem && <p role="alert" className="rounded-md border border-destructive/30 bg-destructive/8 px-3 py-2 text-[13px] text-destructive">{problem}</p>}
      </div>
    </div>
  </section>
}
