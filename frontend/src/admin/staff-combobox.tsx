// Người phụ trách: one control that opens like a dropdown and searches as you type. The list comes from
// GET /users/options?q= (at most 20 active staff and admins, matched on name or email by the server; the signed-in person
// first, marked "(Tôi)"), so typing narrows it without loading every account. The chosen person stays shown even when the current search no longer finds them.
import { CheckIcon, ChevronDownIcon } from 'lucide-react'
import { useState } from 'react'
import type { ComponentProps } from 'react'
import { Command, CommandGroup, CommandInput, CommandItem, CommandList } from '../components/ui/command.tsx'
import { control } from '../components/ui/input.tsx'
import { Popover, PopoverContent, PopoverTrigger } from '../components/ui/popover.tsx'
import { cn } from '../lib/cn.ts'
import { OPTIONS_LIMIT, useStaffOptions } from './options.ts'
import { useSettled } from './options-parts.tsx'

type TriggerProps = Pick<ComponentProps<'button'>, 'id' | 'disabled' | 'aria-describedby' | 'aria-invalid' | 'aria-required' | 'className'>

export function StaffCombobox({ value, onChange, enabled, empty, placeholder = 'Chọn nhân viên…', currentLabel, className, ...button }: TriggerProps & {
  value: string
  onChange: (value: string) => void
  /** false (no USER_READ): no request; only `empty` and the current person are offered. */
  enabled: boolean
  /** The "nobody" choice, such as "Chưa phân công"; null when a person must be picked. */
  empty: string | null
  /** Placeholder when `empty` is null and nobody is picked. */
  placeholder?: string
  /** Label of the current person when the list does not hold them (an assignee who is no longer active). */
  currentLabel?: string
}) {
  const [open, setOpen] = useState(false)
  const [typed, setTyped] = useState('')
  const q = useSettled(typed.trim())
  const staff = useStaffOptions(enabled, q)
  const [picked, setPicked] = useState<{ value: string; label: string } | null>(null)
  const chosen = !value ? undefined : staff.options.find(option => option.value === value)?.label ?? (picked?.value === value ? picked.label : currentLabel) ?? 'Nhân viên đã chọn'
  const choose = (next: string, label?: string) => {
    setPicked(next && label ? { value: next, label } : null)
    onChange(next)
    setOpen(false)
    setTyped('')
  }
  const searching = q !== typed.trim() || staff.loading
  const status = !enabled ? 'Tài khoản này không có quyền xem danh sách nhân viên.' : staff.error ? 'Không tải được danh sách nhân viên.'
    : searching && !staff.options.length ? 'Đang tìm…' : staff.options.length ? '' : typed.trim() ? 'Không tìm thấy nhân viên nào.' : 'Chưa có nhân viên đang hoạt động.'
  return <Popover open={open} onOpenChange={next => { setOpen(next); if (!next) setTyped('') }}>
    <PopoverTrigger asChild>
      <button type="button" role="combobox" aria-expanded={open} aria-haspopup="listbox" {...button}
        className={cn(control, 'flex h-10 items-center justify-between gap-2 text-left max-sm:h-11 max-sm:text-base', className)}>
        <span className={cn('truncate', !chosen && 'text-muted-foreground')}>{chosen ?? empty ?? placeholder}</span>
        <ChevronDownIcon className="size-4 shrink-0 text-muted-foreground" aria-hidden="true" />
      </button>
    </PopoverTrigger>
    <PopoverContent align="start" className="w-(--radix-popover-trigger-width) min-w-64">
      <Command shouldFilter={false}>
        {enabled && <CommandInput value={typed} onValueChange={setTyped} placeholder="Gõ tên hoặc email người phụ trách" aria-label="Tìm người phụ trách" />}
        <CommandList>
          <CommandGroup>
            {empty !== null && !typed.trim() && <CommandItem value="__none__" onSelect={() => choose('')}>
              <CheckIcon className={cn(value ? 'opacity-0' : 'opacity-100')} />{empty}
            </CommandItem>}
            {staff.options.map(option => <CommandItem key={option.value} value={option.value} onSelect={() => choose(option.value, option.label)}>
              <CheckIcon className={cn(option.value === value ? 'opacity-100' : 'opacity-0')} /><span className="truncate">{option.label}</span>
            </CommandItem>)}
          </CommandGroup>
          {status && <p role="status" className="px-3 py-3 text-center text-sm text-muted-foreground">{status}</p>}
          {staff.options.length >= OPTIONS_LIMIT && <p className="px-3 pb-2 text-xs text-muted-foreground">Chỉ hiện {OPTIONS_LIMIT} người đầu; gõ thêm để thu hẹp.</p>}
        </CommandList>
      </Command>
    </PopoverContent>
  </Popover>
}
