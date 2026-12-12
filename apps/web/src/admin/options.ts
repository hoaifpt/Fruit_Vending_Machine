// Pickers of the forms. Đợt 4 (ĐX-9): the server searches (`/…/options?q=`, at most 20 short rows) instead of the FE
// loading the first 100 records; pass what the person typed as `q` to narrow the list.
import { optionsApi, slotsApi } from '../api/resources.ts'
import type { OptionRow } from '../api/resources.ts'
import { useApi } from './useApi.ts'

export interface Option { value: string; label: string }
export const OPTIONS_LIMIT = 20

export const optionLabel = (row: OptionRow) => (row.code ? `${row.name} (${row.code})` : row.name)
export const toOptions = (rows: readonly OptionRow[] | undefined): Option[] => (rows ?? []).map(row => ({ value: row.id, label: optionLabel(row) }))

export function useProductOptions(activeOnly = false, q = ''): Option[] {
  const state = useApi(signal => optionsApi.products({ q, activeOnly }, signal), `product-options|${activeOnly}|${q}`)
  return toOptions(state.data)
}
export function useMachineOptions(q = ''): Option[] {
  const state = useApi(signal => optionsApi.machines({ q }, signal), `machine-options|${q}`)
  return toOptions(state.data)
}
/** The columns of one machine (a machine has a handful: one page of 20 is all of them). */
export function useSlotOptions(machineId: string): Option[] {
  const state = useApi(signal => machineId ? slotsApi.list(machineId, { page: 0, size: OPTIONS_LIMIT, sort: 'slotCode,asc' }, signal) : Promise.resolve(undefined), `slots|${machineId}`)
  return (state.data?.content ?? []).map(slot => ({ value: slot.id, label: `${slot.slotCode} · ${slot.capacity} hộp` }))
}
export function useBatchOptions(productId = '', q = ''): Option[] {
  const state = useApi(signal => optionsApi.batches({ productId, q }, signal), `batch-options|${productId}|${q}`)
  return (state.data ?? []).map(row => ({ value: row.id, label: `${row.code ?? ''} · ${row.name}` }))
}
/**
 * ACTIVE staff accounts who can be given a work ticket (FE 7.1). Needs USER_READ (admins); without it, or when `enabled`
 * is false, no request is sent and the list is empty. `state` tells loading and errors apart from "no staff".
 */
export function useStaffOptions(enabled: boolean, q = '') {
  const state = useApi(signal => enabled ? optionsApi.users({ role: 'STAFF', q }, signal) : Promise.resolve(undefined), `staff-options|${enabled}|${q}`)
  const options: Option[] = (state.data ?? []).map(user => ({ value: user.id, label: user.code ? `${user.name} (${user.code})` : user.name }))
  return { options, loading: enabled && state.loading, error: state.error }
}
