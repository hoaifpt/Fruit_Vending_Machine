// ĐX-9 (Đợt 4): a picker that asks the server (`/…/options?q=`, at most 20 rows) instead of loading the first 100
// records: a search box above the select narrows the list as the person types. The chosen value stays offered even when
// the current search no longer finds it (`currentLabel`, or the label seen when it was picked).
import { useEffect, useId, useState } from 'react'
import { optionsApi } from '../api/resources.ts'
import type { OptionsQuery } from '../api/resources.ts'
import { Input, NativeSelect } from '../components/ui/input.tsx'
import { OPTIONS_LIMIT, toOptions } from './options.ts'
import { useApi } from './useApi.ts'

export type OptionKind = keyof typeof optionsApi
const SEARCH_DELAY_MS = 250
const SEARCH_HINT: Record<OptionKind, string> = {
  machines: 'Gõ tên hoặc mã máy',
  products: 'Gõ tên hoặc mã sản phẩm',
  batches: 'Gõ mã lô hoặc tên sản phẩm',
  users: 'Gõ tên hoặc email',
}

/** What was typed, sent once the person stops typing for a moment. */
export function useSettled(value: string): string {
  const [settled, setSettled] = useState(value)
  useEffect(() => {
    const timer = setTimeout(() => setSettled(value), SEARCH_DELAY_MS)
    return () => clearTimeout(timer)
  }, [value])
  return settled
}

export function SearchSelect({ kind, query, value, onChange, empty, currentLabel, enabled = true, label, id }: {
  kind: OptionKind; query?: Omit<OptionsQuery, 'q'>; value: string; onChange: (value: string) => void
  /** Text of the "no choice" option, such as "Tất cả máy". */
  empty: string
  /** Label of the chosen value when the current rows do not hold it. */
  currentLabel?: string
  /** false: no request (no permission); only the chosen value and `empty` are offered. */
  enabled?: boolean
  /** Accessible name of the pair, such as "Máy". */
  label: string
  id?: string
}) {
  const [typed, setTyped] = useState('')
  const q = useSettled(typed.trim())
  const [picked, setPicked] = useState<{ value: string; label: string } | null>(null)
  const state = useApi(signal => enabled ? optionsApi[kind]({ ...query, q }, signal) : Promise.resolve(undefined), `${kind}|${JSON.stringify(query ?? {})}|${q}|${enabled}`)
  const options = toOptions(state.data)
  const hintId = useId()
  const chosenLabel = picked?.value === value ? picked.label : currentLabel
  const missing = !!value && !options.some(option => option.value === value)
  const full = (state.data?.length ?? 0) >= OPTIONS_LIMIT
  return <span className="grid gap-1.5">
    {enabled && <Input type="search" value={typed} placeholder={SEARCH_HINT[kind]} aria-label={`Tìm ${label.toLowerCase()}`} aria-describedby={hintId} autoComplete="off"
      onChange={event => setTyped(event.target.value)} />}
    <NativeSelect id={id} value={value} aria-label={label} onChange={event => {
      const next = event.target.value
      const option = options.find(candidate => candidate.value === next)
      setPicked(option ?? null)
      onChange(next)
    }}>
      <option value="">{empty}</option>
      {missing && <option value={value}>{chosenLabel ?? 'Đang lọc'}</option>}
      {options.map(option => <option key={option.value} value={option.value}>{option.label}</option>)}
    </NativeSelect>
    <span id={hintId} className="text-xs text-muted-foreground">
      {!enabled ? '' : state.error ? 'Không tải được danh sách; thử gõ lại.' : state.loading && !state.data ? 'Đang tải…'
        : full ? `Chỉ hiện ${OPTIONS_LIMIT} kết quả đầu; gõ thêm để thu hẹp.` : q && !options.length ? 'Không tìm thấy kết quả nào.' : ''}
    </span>
  </span>
}
