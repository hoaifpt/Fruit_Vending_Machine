// Photos chosen for a check-in (one, at the machine) or a check-out (one or more, the result) before they are sent with
// the step itself (V33, ĐX-3): nothing is uploaded on its own, so the step cannot go through without its photo.
import { useEffect, useId, useMemo, useRef, useState } from 'react'
import { Camera, X } from 'lucide-react'
import { Button } from '../components/ui/button.tsx'
import { cn } from '../lib/cn.ts'
import { PHOTO_ACCEPT, photoFileError } from './work-order-evidence.ts'

const TOUCH = 'max-sm:h-11'

function Preview({ file, label, remove }: { file: File; label: string; remove?: () => void }) {
  const url = useMemo(() => URL.createObjectURL(file), [file])
  useEffect(() => () => URL.revokeObjectURL(url), [url])
  return <li className="relative">
    <img src={url} alt={label} className="aspect-4/3 w-full rounded-md border object-cover" />
    {remove && <Button type="button" size="icon" variant="outline" className="absolute top-1 right-1 size-8 bg-card/90 max-sm:size-11" aria-label={`Bỏ ${label.toLowerCase()}`} onClick={remove}>
      <X aria-hidden="true" />
    </Button>}
  </li>
}

/**
 * Pick or take photos (camera first on a phone). `max` 1 replaces the photo on a new pick; more appends. Invalid files
 * (not JPEG/PNG, over 10 MB) are refused here with the reason; the server checks again.
 */
export function PhotoPicker({ files, onChange, max, label, error, hint }: {
  files: readonly File[]; onChange: (files: File[]) => void; max: number; label: string; error?: string; hint?: string
}) {
  const inputRef = useRef<HTMLInputElement>(null)
  const [problem, setProblem] = useState('')
  const id = useId()
  const shown = error || problem
  function choose(list: FileList | null) {
    const picked = [...(list ?? [])]
    if (inputRef.current) inputRef.current.value = ''
    if (!picked.length) return
    const bad = picked.map(file => photoFileError(file)).find(Boolean)
    if (bad) { setProblem(bad); return }
    setProblem('')
    const next = max === 1 ? picked.slice(0, 1) : [...files, ...picked]
    if (next.length > max) { setProblem(`Tối đa ${max} ảnh.`); onChange(next.slice(0, max)); return }
    onChange(next)
  }
  return <fieldset className="mb-4 grid gap-2" aria-describedby={`${id}-hint${shown ? ` ${id}-error` : ''}`}>
    <legend className="mb-1 text-[14px] font-medium">{label} <span className="text-destructive" aria-hidden="true">*</span><span className="sr-only"> (bắt buộc)</span></legend>
    <input ref={inputRef} type="file" accept={PHOTO_ACCEPT} capture="environment" multiple={max > 1} className="sr-only" tabIndex={-1} aria-hidden="true"
      onChange={event => choose(event.target.files)} />
    {files.length > 0 && <ul className="grid grid-cols-3 gap-2 max-[480px]:grid-cols-2">
      {files.map((file, index) => <Preview key={`${file.name}-${index}`} file={file} label={`Ảnh ${index + 1}`}
        remove={() => onChange(files.filter((_, other) => other !== index))} />)}
    </ul>}
    {files.length < max && <Button type="button" variant="outline" className={cn('w-fit', TOUCH)} onClick={() => inputRef.current?.click()}>
      <Camera aria-hidden="true" />{files.length ? 'Thêm ảnh' : max === 1 ? 'Chụp ảnh' : 'Chụp hoặc chọn ảnh'}<span className="sr-only">: {label}</span>
    </Button>}
    <small id={`${id}-hint`} className="text-xs text-muted-foreground">{hint ?? 'Ảnh JPEG hoặc PNG, tối đa 10 MB mỗi ảnh.'}{max > 1 ? ` ${files.length}/${max} ảnh.` : ''}</small>
    {shown && <p id={`${id}-error`} role="alert" className="text-[13px] text-destructive">{shown}</p>}
  </fieldset>
}
