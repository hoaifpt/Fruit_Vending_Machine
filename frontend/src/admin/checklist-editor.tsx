// Checklist rows editor (backend #82): used by the maintenance schedule sheet (template) and the create work order sheet.
import { ArrowDown, ArrowUp, ListPlus, X } from 'lucide-react'
import { useEffect, useRef } from 'react'
import { Button } from '../components/ui/button.tsx'
import { FormField } from '../components/ui/form-field.tsx'
import { Input } from '../components/ui/input.tsx'
import { CHECKLIST_LIMITS, checklistField, moveChecklistItem, newChecklistItem } from './maintenance-schedules.ts'
import type { ChecklistDraftItem } from './maintenance-schedules.ts'

const PLAN_HELP = 'Mỗi phiếu bảo trì tạo từ lịch này nhận một bản sao checklist; sửa checklist không đổi các phiếu đã tạo. Người làm phải tick các mục “Bắt buộc” và chụp ảnh cho mục “Cần ảnh” trước khi check-out. Để trống nếu không cần checklist.'

/**
 * Checklist template: rows in order, each with its text, "Bắt buộc" (must be ticked before submitting for review) and
 * "Cần ảnh" (needs a CHECKLIST photo); add (up to 30), move up / down, take a row out. Focus follows the row that moved,
 * the new row, or the next row after one is taken out.
 */
export function ChecklistEditor({ items, errors, onChange, legend = 'Checklist mẫu', help }: {
  items: ChecklistDraftItem[]; errors: Record<string, string>; onChange: (items: ChecklistDraftItem[], row?: string) => void; legend?: string; help?: string
}) {
  const root = useRef<HTMLFieldSetElement>(null)
  const focusTarget = useRef<string | null>(null)
  useEffect(() => {
    const key = focusTarget.current
    if (!key) return
    focusTarget.current = null
    const candidates = root.current?.querySelectorAll<HTMLElement>('[data-checklist-focus]') ?? []
    const target = Array.from(candidates).find(element => element.dataset.checklistFocus === key && !(element as HTMLButtonElement).disabled)
    target?.focus()
  }, [items])
  const full = items.length >= CHECKLIST_LIMITS.items
  const photos = items.filter(item => item.photoRequired).length
  const patch = (index: number, change: Partial<ChecklistDraftItem>) => onChange(items.map((item, at) => (at === index ? { ...item, ...change } : item)), checklistField(index))
  function move(index: number, delta: -1 | 1) {
    const item = items[index]
    const target = index + delta
    // Keep focus on the same arrow while it can still move that way, else on the other one.
    const edge = target === 0 || target === items.length - 1
    focusTarget.current = `${item.key}:${edge ? (delta < 0 ? 'down' : 'up') : delta < 0 ? 'up' : 'down'}`
    onChange(moveChecklistItem(items, index, delta))
  }
  function takeOut(index: number) {
    const next = items[index + 1] ?? items[index - 1]
    focusTarget.current = next ? `${next.key}:label` : 'add'
    onChange(items.filter((_, at) => at !== index))
  }
  function add() {
    const item = newChecklistItem()
    focusTarget.current = `${item.key}:label`
    onChange([...items, item])
  }
  return <fieldset ref={root} className="mb-2 min-w-0 rounded-lg border px-3.5 pt-2.5 pb-3.5">
    <legend className="px-1 text-[13px] font-medium">{legend} ({items.length}/{CHECKLIST_LIMITS.items} mục{photos ? `, ${photos} cần ảnh` : ''})</legend>
    <p className="mb-3! text-xs text-muted-foreground">{help ?? PLAN_HELP}</p>
    {errors.checklist && <p role="alert" className="mb-3! text-xs font-medium text-destructive">{errors.checklist}</p>}
    {items.length > 0 && <ol className="mb-3 grid gap-2.5" aria-label="Các mục checklist">
      {items.map((item, index) => <li key={item.key} className="grid gap-2 rounded-md border bg-muted/30 p-2.5">
        <FormField label={`Mục ${index + 1}`} required error={errors[checklistField(index)]}
          hint={item.label.trim().length > CHECKLIST_LIMITS.label - 20 ? `${item.label.trim().length}/${CHECKLIST_LIMITS.label} ký tự.` : undefined}>
          <Input value={item.label} maxLength={CHECKLIST_LIMITS.label} data-checklist-focus={`${item.key}:label`} placeholder="Ví dụ: Vệ sinh khay nhả hàng"
            className="max-sm:h-11 max-sm:text-base" onChange={event => patch(index, { label: event.target.value })} />
        </FormField>
        <div className="flex flex-wrap items-center gap-x-4 gap-y-2 text-[13px]">
          <label className="inline-flex min-h-8 items-center gap-2">
            <input type="checkbox" className="size-4 accent-primary" checked={item.required} onChange={event => patch(index, { required: event.target.checked })} />Bắt buộc
          </label>
          <label className="inline-flex min-h-8 items-center gap-2">
            <input type="checkbox" className="size-4 accent-primary" checked={item.photoRequired} onChange={event => patch(index, { photoRequired: event.target.checked })} />Cần ảnh
          </label>
          <span className="ml-auto flex gap-1">
            <Button type="button" size="icon-sm" variant="ghost" className="max-sm:size-11" aria-label={`Đưa mục ${index + 1} lên`} disabled={index === 0}
              data-checklist-focus={`${item.key}:up`} onClick={() => move(index, -1)}><ArrowUp aria-hidden="true" /></Button>
            <Button type="button" size="icon-sm" variant="ghost" className="max-sm:size-11" aria-label={`Đưa mục ${index + 1} xuống`} disabled={index === items.length - 1}
              data-checklist-focus={`${item.key}:down`} onClick={() => move(index, 1)}><ArrowDown aria-hidden="true" /></Button>
            <Button type="button" size="icon-sm" variant="destructive-ghost" className="max-sm:size-11" aria-label={`Bỏ mục ${index + 1} khỏi checklist`}
              onClick={() => takeOut(index)}><X aria-hidden="true" /></Button>
          </span>
        </div>
      </li>)}
    </ol>}
    <Button type="button" size="sm" variant="outline" className="max-sm:h-11" disabled={full} data-checklist-focus="add" onClick={add}>
      <ListPlus aria-hidden="true" />Thêm mục</Button>
    {full && <p className="mt-2! text-xs text-muted-foreground">Đã đủ {CHECKLIST_LIMITS.items} mục, mức tối đa của một checklist.</p>}
  </fieldset>
}
