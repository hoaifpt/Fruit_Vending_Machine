import { useEffect, useRef, useState } from 'react'
import type { KeyboardEvent } from 'react'
import { CalendarDays, ChevronLeft, ChevronRight, Clock } from 'lucide-react'
import { cn } from '../../lib/cn.ts'
import {
  addDays, addMonths, dateInRange, formatDateText, joinDateTime, maskDateText, maskTimeText, monthGrid, monthLabel,
  parseDateText, parseTimeText, splitDateTime, TIME_CHOICES, vnToday,
} from '../../lib/date-input.ts'
import { Button } from './button.tsx'
import { FormField } from './form-field.tsx'
import { Input } from './input.tsx'
import { Popover, PopoverContent, PopoverTrigger } from './popover.tsx'

/** Props FormField hands to its control (label link, message, state). */
interface ControlProps {
  id?: string
  disabled?: boolean
  'aria-describedby'?: string
  'aria-invalid'?: boolean
  'aria-required'?: boolean
  className?: string
}

const WEEKDAYS = ['T2', 'T3', 'T4', 'T5', 'T6', 'T7', 'CN']

/**
 * N1: a filled date or time (e.g. 23:59 put in by the form) is selected when the field gets focus, so typing replaces
 * it instead of hitting the length limit. The mouse-up right after a click focus would drop the selection: skipped once.
 */
function useSelectOnFocus() {
  const justFocused = useRef(false)
  return {
    onFocus: (event: { currentTarget: HTMLInputElement }) => { justFocused.current = true; event.currentTarget.select() },
    onMouseUp: (event: { preventDefault: () => void }) => { if (justFocused.current) { justFocused.current = false; event.preventDefault() } },
  }
}

/**
 * Typed text kept while it is incomplete; the form only gets a complete value (or empty). A new value from outside
 * (reset, another field) replaces the text unless the text already means that value.
 */
function useTypedText(value: string, parse: (text: string) => string | null, format: (value: string) => string) {
  const [text, setText] = useState(() => format(value))
  const [seen, setSeen] = useState(value)
  if (value !== seen) {
    setSeen(value)
    if ((parse(text) ?? '') !== value) setText(format(value))
  }
  return [text, setText] as const
}

/**
 * Date field: type `dd/mm/yyyy` (digits alone are enough, the `/` are put in) or pick a day on the calendar.
 * `value`/`onChange` use `YYYY-MM-DD`; empty while the typed text is not a full, real date.
 */
export function DateInput({ value, onChange, min, max, className, placeholder = 'dd/mm/yyyy', ...control }: ControlProps & {
  value: string
  onChange: (value: string) => void
  min?: string
  max?: string
  placeholder?: string
}) {
  const [text, setText] = useTypedText(value, parseDateText, formatDateText)
  const selectOnFocus = useSelectOnFocus()
  const [open, setOpen] = useState(false)
  const parsed = parseDateText(text)
  const wrong = text.trim() !== '' && (!parsed || !dateInRange(parsed, min, max))

  function type(raw: string) {
    const next = maskDateText(raw)
    setText(next)
    onChange(parseDateText(next) ?? '')
  }
  function pick(day: string) {
    setText(formatDateText(day))
    onChange(day)
    setOpen(false)
  }

  return <div className={cn('flex min-w-0 items-stretch gap-1.5', className)}>
    <Input {...control} {...selectOnFocus} type="text" inputMode="numeric" autoComplete="off" placeholder={placeholder} value={text} maxLength={10}
      aria-invalid={control['aria-invalid'] || wrong || undefined} className="min-w-0 flex-1 tabular-nums max-sm:h-11 max-sm:text-base"
      onChange={event => type(event.target.value)} onBlur={() => { if (parsed) setText(formatDateText(parsed)) }} />
    <Popover open={open} onOpenChange={setOpen}>
      <PopoverTrigger asChild>
        <Button type="button" variant="outline" size="icon" disabled={control.disabled} className="h-auto min-h-9 max-sm:min-h-11 max-sm:w-11"
          aria-label={`Chọn ngày trên lịch${parsed ? `, đang chọn ${formatDateText(parsed)}` : ''}`}><CalendarDays aria-hidden="true" /></Button>
      </PopoverTrigger>
      <PopoverContent className="w-auto p-3" onOpenAutoFocus={event => {
        // Opens on the chosen (or today's) day so the arrow keys work at once.
        event.preventDefault()
        ;(event.currentTarget as HTMLElement | null)?.querySelector<HTMLButtonElement>('[data-day][tabindex="0"]')?.focus()
      }}>
        <Calendar selected={parsed ?? ''} min={min} max={max} onPick={pick} />
      </PopoverContent>
    </Popover>
  </div>
}

/** Month calendar: arrows move a day or a week, PageUp/PageDown a month, Home/End the week, Enter picks. */
function Calendar({ selected, min, max, onPick }: { selected: string; min?: string; max?: string; onPick: (day: string) => void }) {
  const today = vnToday()
  const [focusDay, setFocusDay] = useState(() => selected || (min && today < min ? min : max && today > max ? max : today))
  const month = focusDay.slice(0, 7)
  const grid = monthGrid(focusDay)
  const gridRef = useRef<HTMLDivElement>(null)
  const moved = useRef(false)

  useEffect(() => {
    // After a key moved the day (maybe into another month), focus follows it.
    if (moved.current) gridRef.current?.querySelector<HTMLButtonElement>(`[data-day="${focusDay}"]`)?.focus()
    moved.current = false
  }, [focusDay])

  function move(event: KeyboardEvent<HTMLDivElement>) {
    const steps: Record<string, number> = { ArrowLeft: -1, ArrowRight: 1, ArrowUp: -7, ArrowDown: 7 }
    const weekday = (grid.indexOf(focusDay) % 7 + 7) % 7
    let next: string | undefined
    if (event.key in steps) next = addDays(focusDay, steps[event.key])
    else if (event.key === 'Home') next = addDays(focusDay, -weekday)
    else if (event.key === 'End') next = addDays(focusDay, 6 - weekday)
    else if (event.key === 'PageUp' || event.key === 'PageDown') {
      const target = addMonths(focusDay, event.key === 'PageUp' ? -1 : 1)
      const day = Math.min(Number(focusDay.slice(8)), new Date(Date.UTC(Number(target.slice(0, 4)), Number(target.slice(5, 7)), 0)).getUTCDate())
      next = `${target.slice(0, 8)}${String(day).padStart(2, '0')}`
    }
    if (!next) return
    event.preventDefault()
    moved.current = true
    setFocusDay(next)
  }

  const canPick = (day: string) => dateInRange(day, min, max)
  return <div className="w-[17.5rem]">
    <div className="mb-2 flex items-center justify-between gap-2">
      <Button type="button" variant="ghost" size="icon-sm" aria-label="Tháng trước" onClick={() => setFocusDay(addMonths(focusDay, -1))}><ChevronLeft aria-hidden="true" /></Button>
      <p className="text-sm font-semibold" aria-live="polite">{monthLabel(focusDay)}</p>
      <Button type="button" variant="ghost" size="icon-sm" aria-label="Tháng sau" onClick={() => setFocusDay(addMonths(focusDay, 1))}><ChevronRight aria-hidden="true" /></Button>
    </div>
    <div ref={gridRef} role="grid" aria-label={monthLabel(focusDay)} className="grid grid-cols-7 gap-0.5 text-center" onKeyDown={move}>
      {WEEKDAYS.map(day => <span key={day} role="columnheader" className="py-1 text-xs font-medium text-muted-foreground">{day}</span>)}
      {grid.map(day => {
        const outside = day.slice(0, 7) !== month
        const chosen = day === selected
        return <button key={day} type="button" data-day={day} tabIndex={day === focusDay ? 0 : -1} disabled={!canPick(day)}
          aria-pressed={chosen} aria-current={day === today ? 'date' : undefined} aria-label={`${formatDateText(day)}${day === today ? ', hôm nay' : ''}`}
          onClick={() => onPick(day)} onFocus={() => { if (day !== focusDay) setFocusDay(day) }}
          className={cn('h-9 rounded-md text-sm tabular-nums outline-none transition-colors hover:bg-muted focus-visible:ring-3 focus-visible:ring-ring/40 disabled:pointer-events-none disabled:opacity-30',
            outside && 'text-muted-foreground', day === today && 'font-semibold ring-1 ring-border', chosen && 'bg-primary text-primary-foreground hover:bg-primary')}>
          {Number(day.slice(8))}
        </button>
      })}
    </div>
    {canPick(today) && <div className="mt-2 flex justify-end">
      <Button type="button" variant="outline" size="sm" onClick={() => onPick(today)}>Hôm nay</Button>
    </div>}
  </div>
}

/**
 * Time field, 24 hours: type `HH:mm` (digits alone are enough: `0830`, also `8h30`) or pick from the list (every
 * 30 minutes). `value`/`onChange` use `HH:mm`; empty while the typed text is not a valid time.
 */
export function TimeInput({ value, onChange, className, placeholder = 'hh:mm', ...control }: ControlProps & {
  value: string
  onChange: (value: string) => void
  placeholder?: string
}) {
  const [text, setText] = useTypedText(value, parseTimeText, time => time)
  const selectOnFocus = useSelectOnFocus()
  const [open, setOpen] = useState(false)
  const parsed = parseTimeText(text)
  const wrong = text.trim() !== '' && !parsed
  const listRef = useRef<HTMLDivElement>(null)

  function type(raw: string) {
    const next = maskTimeText(raw)
    setText(next)
    onChange(parseTimeText(next) ?? '')
  }
  function pick(time: string) {
    setText(time)
    onChange(time)
    setOpen(false)
  }
  // The list opens on the chosen time, or the nearest half hour before it.
  const nearest = parsed ? TIME_CHOICES.filter(choice => choice <= parsed).at(-1) ?? TIME_CHOICES[0] : '08:00'

  return <div className={cn('flex min-w-0 items-stretch gap-1.5', className)}>
    <Input {...control} {...selectOnFocus} type="text" inputMode="numeric" autoComplete="off" placeholder={placeholder} value={text} maxLength={5}
      aria-invalid={control['aria-invalid'] || wrong || undefined} className="min-w-0 flex-1 tabular-nums max-sm:h-11 max-sm:text-base"
      onChange={event => type(event.target.value)} onBlur={() => { if (parsed) setText(parsed) }} />
    <Popover open={open} onOpenChange={setOpen}>
      <PopoverTrigger asChild>
        <Button type="button" variant="outline" size="icon" disabled={control.disabled} className="h-auto min-h-9 max-sm:min-h-11 max-sm:w-11"
          aria-label={`Chọn giờ nhanh${parsed ? `, đang chọn ${parsed}` : ''}`}><Clock aria-hidden="true" /></Button>
      </PopoverTrigger>
      <PopoverContent className="w-36 p-1" onOpenAutoFocus={event => {
        event.preventDefault()
        listRef.current?.querySelector<HTMLButtonElement>(`[data-time="${nearest}"]`)?.focus()
      }}>
        <div ref={listRef} role="listbox" aria-label="Giờ" className="max-h-64 overflow-y-auto"
          onKeyDown={event => {
            const items = [...(listRef.current?.querySelectorAll<HTMLButtonElement>('[data-time]') ?? [])]
            const index = items.indexOf(document.activeElement as HTMLButtonElement)
            const step = event.key === 'ArrowDown' ? 1 : event.key === 'ArrowUp' ? -1 : 0
            if (!step || index < 0) return
            event.preventDefault()
            items[Math.min(Math.max(index + step, 0), items.length - 1)]?.focus()
          }}>
          {TIME_CHOICES.map(time => <button key={time} type="button" role="option" data-time={time} aria-selected={time === parsed}
            tabIndex={time === nearest ? 0 : -1} onClick={() => pick(time)}
            className={cn('block w-full rounded-md px-3 py-1.5 text-left text-sm tabular-nums outline-none hover:bg-muted focus-visible:bg-muted focus-visible:ring-2 focus-visible:ring-ring/40',
              time === parsed && 'bg-primary text-primary-foreground hover:bg-primary')}>{time}</button>)}
        </div>
      </PopoverContent>
    </Popover>
  </div>
}

/**
 * Date and time as two fields side by side (`YYYY-MM-DDTHH:mm` for the form, Vietnam time). Picking a date while
 * the time is empty fills `defaultTime`, so one pick gives a complete value; the time can then be changed.
 */
export function DateTimeFields({ label, value, onChange, min, error, hint, required, disabled, defaultTime = '08:00', className }: {
  label: string
  value: string
  onChange: (value: string) => void
  /** `YYYY-MM-DDTHH:mm`: the calendar stops at its date; the form still checks the time. */
  min?: string
  error?: string
  hint?: string
  required?: boolean
  disabled?: boolean
  defaultTime?: string
  className?: string
}) {
  const outside = splitDateTime(value)
  const [parts, setParts] = useState(outside)
  const [seen, setSeen] = useState(value)
  if (value !== seen) {
    setSeen(value)
    if (joinDateTime(parts.date, parts.time) !== value) setParts(outside)
  }

  function change(next: { date: string; time: string }) {
    const filled = next.date && !next.time && !parts.date ? { ...next, time: defaultTime } : next
    setParts(filled)
    onChange(joinDateTime(filled.date, filled.time))
  }
  const missingTime = !!parts.date && !parts.time

  return <div className={cn('grid grid-cols-[minmax(0,1fr)_minmax(0,8.5rem)] gap-x-2', className)}>
    <FormField label={label} required={required} error={error} hint={hint} disabled={disabled}>
      <DateInput value={parts.date} min={min?.slice(0, 10)} disabled={disabled} onChange={date => change({ ...parts, date })} />
    </FormField>
    <FormField label="Giờ" required={required} disabled={disabled} error={missingTime ? 'Nhập giờ.' : undefined}>
      <TimeInput value={parts.time} disabled={disabled} onChange={time => change({ ...parts, time })} />
    </FormField>
  </div>
}
