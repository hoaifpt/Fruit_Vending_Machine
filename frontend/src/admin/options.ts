// Pickers of the forms. Đợt 4 (ĐX-9): the server searches (`/…/options?q=`, at most 20 short rows) instead of the FE
// loading the first 100 records; pass what the person typed as `q` to narrow the list.
import { machinesApi, optionsApi, slotsApi } from '../api/resources.ts'
import type { Machine, OptionRow } from '../api/resources.ts'
import { machineBlock } from './tickets.ts'
import { useApi } from './useApi.ts'
import { useSession } from './useSession.ts'

export interface Option { value: string; label: string }
export interface MachineOption extends Option { code: string }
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
/**
 * Machines of the stock filters (Hộp hàng, Lịch sử): every status, since a stopped machine still holds bowls and has a
 * history. /machines/options leaves INACTIVE machines out and stops at 20, so a machine went missing between the tabs.
 */
export function useStockMachineOptions(): MachineOption[] {
  const rows = useApi(signal => machinesApi.list({ page: 0, size: 100, sort: 'name,asc' }, signal), 'stock-machines').data?.content ?? []
  return rows.filter(row => row.id).map(row => ({ value: row.id as string, label: row.code ? `${row.name} (${row.code})` : row.name ?? '', code: row.code ?? '' }))
}
/** The machine chosen in a work order form and why it cannot have this work order yet. Unreadable: no block, the server decides. */
export function useMachineBlock(machineId: string, type: string): { machine?: Machine; block: string; checking: boolean } {
  const state = useApi(signal => machineId ? machinesApi.get(machineId, signal) : Promise.resolve(undefined), `machine-block|${machineId}`)
  const machine = state.data?.id === machineId ? state.data : undefined
  return { machine, block: machineBlock(machine, type), checking: !!machineId && !machine && !state.error }
}
/** The columns of one machine (a machine has a handful: one page of 20 is all of them). */
export function useSlotOptions(machineId: string): Option[] {
  const state = useApi(signal => machineId ? slotsApi.list(machineId, { page: 0, size: OPTIONS_LIMIT, sort: 'slotCode,asc' }, signal) : Promise.resolve(undefined), `slots|${machineId}`)
  return (state.data?.content ?? []).map(slot => ({ value: slot.id, label: `${slot.slotCode} · ${slot.capacity} hộp` }))
}
export function useBatchOptions(productId = '', q = ''): Option[] {
  const state = useApi(signal => optionsApi.batches({ productId, q }, signal), `batch-options|${productId}|${q}`)
  return (state.data ?? []).map(row => ({ value: row.id, label: row.code ? `${row.code} · ${row.name}` : row.name }))
}
/** Suffix of the signed-in person in the assignee lists. */
export const ME_SUFFIX = ' (Tôi)'

/**
 * Choices of a "Người phụ trách" list: the signed-in person first, marked "(Tôi)", then the others in the server's order
 * (by name). L4 of the manual test: an admin may take every staff job, so admins are in the list too.
 */
export function assigneeOptions(rows: readonly OptionRow[] | undefined, meId: string | undefined): Option[] {
  const options = (rows ?? []).map(user => ({ value: user.id, label: user.code ? `${user.name} (${user.code})` : user.name }))
  const mine = options.findIndex(option => option.value === meId)
  if (mine < 0) return options
  return [{ ...options[mine], label: `${options[mine].label}${ME_SUFFIX}` }, ...options.slice(0, mine), ...options.slice(mine + 1)]
}

/**
 * ACTIVE accounts who can be given a work ticket (FE 7.1): staff and admins, since ADMIN holds WORK_ORDER_EXECUTE and
 * MAINTENANCE_COMMAND_EXECUTE (backend V34, every permission). GET /users/options without `role` (role=STAFF would leave
 * the admins out). Needs USER_READ or WORK_ORDER_MANAGE; without it, or when `enabled` is false, no request is sent and
 * the list is empty. `state` tells loading and errors apart from "nobody".
 */
export function useStaffOptions(enabled: boolean, q = '') {
  const { session } = useSession()
  const state = useApi(signal => enabled ? optionsApi.users({ q }, signal) : Promise.resolve(undefined), `assignee-options|${enabled}|${q}`)
  const options = assigneeOptions(state.data, session?.user.id)
  return { options, loading: enabled && state.loading, error: state.error }
}
