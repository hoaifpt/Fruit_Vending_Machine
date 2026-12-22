// Typed date and time fields (components/ui/date-time-input.tsx): the text the user types, Vietnamese order
// `dd/mm/yyyy` and 24-hour `HH:mm`, and the values the forms keep (`YYYY-MM-DD`, `HH:mm`, `YYYY-MM-DDTHH:mm`).

const pad = (value: number) => String(value).padStart(2, '0')

/** `YYYY-MM-DD` → `dd/mm/yyyy` (anything else → empty). */
export function formatDateText(value: string): string {
  const match = /^(\d{4})-(\d{2})-(\d{2})$/.exec(value)
  return match ? `${match[3]}/${match[2]}/${match[1]}` : ''
}

/** Whether `YYYY-MM-DD` is a real calendar day (no 31/02). */
export function isRealDate(value: string): boolean {
  const match = /^(\d{4})-(\d{2})-(\d{2})$/.exec(value)
  if (!match) return false
  const [year, month, day] = [Number(match[1]), Number(match[2]), Number(match[3])]
  const date = new Date(Date.UTC(year, month - 1, day))
  return year >= 1000 && date.getUTCFullYear() === year && date.getUTCMonth() === month - 1 && date.getUTCDate() === day
}

/**
 * Typed date → `YYYY-MM-DD`, or null while it is incomplete or not a real day. Accepts `d/m/yyyy` with `/`, `-` or `.`
 * between the parts, and 8 digits `ddmmyyyy`.
 */
export function parseDateText(text: string): string | null {
  const trimmed = text.trim()
  const parts = /^(\d{1,2})[/.-](\d{1,2})[/.-](\d{4})$/.exec(trimmed) ?? /^(\d{2})(\d{2})(\d{4})$/.exec(trimmed)
  if (!parts) return null
  const value = `${parts[3]}-${pad(Number(parts[2]))}-${pad(Number(parts[1]))}`
  return isRealDate(value) ? value : null
}

/**
 * Puts the separators in while typing: digits overflow into the next part (`1211` → `12/11`, `12112026` →
 * `12/11/2026`) and a typed `/`, `-` or `.` ends the current part early (`1/2/2026`).
 */
function maskParts(raw: string, limits: readonly number[], separator: string, typed: RegExp): string {
  const parts = ['']
  for (const char of raw) {
    const last = parts.length - 1
    if (typed.test(char)) { if (parts[last] !== '' && parts.length < limits.length) parts.push(''); continue }
    if (!/\d/.test(char)) continue
    if (parts[last].length < limits[last]) parts[last] += char
    else if (parts.length < limits.length) parts.push(char)
  }
  return parts.join(separator)
}
export function maskDateText(raw: string): string { return maskParts(raw, [2, 2, 4], '/', /[/.-]/) }

/** Typed time → `HH:mm` (24 hours), or null. Accepts `8:05`, `08:05`, `0805`, `8h05`, `8h` and `8`. */
export function parseTimeText(text: string): string | null {
  const trimmed = text.trim().toLowerCase()
  const parts = /^(\d{1,2})(?:[:h.](\d{2})?)?$/.exec(trimmed) ?? /^(\d{2})(\d{2})$/.exec(trimmed)
  if (!parts) return null
  const hour = Number(parts[1])
  const minute = parts[2] === undefined ? 0 : Number(parts[2])
  return hour <= 23 && minute <= 59 ? `${pad(hour)}:${pad(minute)}` : null
}

/** Same for a time: `0830` → `08:30`; a typed `:`, `h` or `.` ends the hour (`8h30` → `8:30`). */
export function maskTimeText(raw: string): string { return maskParts(raw, [2, 2], ':', /[:hH.]/) }

/** Whether `YYYY-MM-DD` lies within the optional bounds (both inclusive). */
export function dateInRange(value: string, min?: string, max?: string): boolean {
  return (!min || value >= min) && (!max || value <= max)
}

/** `YYYY-MM-DD` moved by whole days. */
export function addDays(value: string, days: number): string {
  const [year, month, day] = value.split('-').map(Number)
  const date = new Date(Date.UTC(year, month - 1, day + days))
  return `${date.getUTCFullYear()}-${pad(date.getUTCMonth() + 1)}-${pad(date.getUTCDate())}`
}

/** First day (`YYYY-MM-01`) of the month `months` away from the month of `value`. */
export function addMonths(value: string, months: number): string {
  const [year, month] = value.split('-').map(Number)
  const date = new Date(Date.UTC(year, month - 1 + months, 1))
  return `${date.getUTCFullYear()}-${pad(date.getUTCMonth() + 1)}-01`
}

/** The 6 weeks (Monday first) shown for the month of `value`: 42 `YYYY-MM-DD` days. */
export function monthGrid(value: string): string[] {
  const first = `${value.slice(0, 7)}-01`
  const [year, month] = first.split('-').map(Number)
  const weekday = (new Date(Date.UTC(year, month - 1, 1)).getUTCDay() + 6) % 7
  const start = addDays(first, -weekday)
  return Array.from({ length: 42 }, (_, index) => addDays(start, index))
}

/** `Tháng 12, 2026`. */
export function monthLabel(value: string): string {
  return `Tháng ${Number(value.slice(5, 7))}, ${value.slice(0, 4)}`
}

/** Today in Vietnam, `YYYY-MM-DD`. */
export function vnToday(now = Date.now()): string {
  return new Date(now + 7 * 3_600_000).toISOString().slice(0, 10)
}

/** Quick choices of the time list: every 30 minutes of the day. */
export const TIME_CHOICES: readonly string[] = Array.from({ length: 48 }, (_, index) => `${pad(Math.floor(index / 2))}:${index % 2 ? '30' : '00'}`)

/** `YYYY-MM-DDTHH:mm` → its date and time parts (empty when missing). */
export function splitDateTime(value: string): { date: string; time: string } {
  const match = /^(\d{4}-\d{2}-\d{2})T(\d{2}:\d{2})$/.exec(value)
  return match ? { date: match[1], time: match[2] } : { date: '', time: '' }
}

/** Date and time parts → `YYYY-MM-DDTHH:mm`, or empty until both are there. */
export function joinDateTime(date: string, time: string): string {
  return date && time ? `${date}T${time}` : ''
}
