// The work order a STAFF account is carrying out on one machine (#89): column commands and bowls taken out by hand need
// an IN_PROGRESS work order of that machine assigned to the caller, and (#93) one of its tasks. Read once per screen:
// GET /work-orders/me?status=IN_PROGRESS (the caller's own), kept to this machine, then the tasks of the chosen one.
import { useState } from 'react'
import { workOrderTasksApi, workOrdersApi } from '../api/resources.ts'
import type { WorkOrder, WorkOrderTask } from '../api/resources.ts'
import { isLegacy } from './work-order-tasks.ts'
import { useApi } from './useApi.ts'

export interface MachineWork {
  /** Still reading the work orders. */
  loading: boolean
  error?: Error
  /** The caller's IN_PROGRESS work orders of the machine (undefined while loading or disabled). */
  orders?: WorkOrder[]
  /** The one used for commands: the chosen one, else the first. */
  selected?: WorkOrder
  select: (workOrderId: string) => void
  /** Tasks of the selected work order (undefined while loading, or for a legacy work order). */
  tasks?: WorkOrderTask[]
  tasksError?: Error
  /** false once loaded without any work order: column work is locked (NO_WORK_ORDER). */
  hasWorkOrder?: boolean
  reload: () => void
}

/** The picked work order of a list: the preferred id when it is there, else the first. */
export function pickWorkOrder(orders: readonly WorkOrder[] | undefined, preferred?: string): WorkOrder | undefined {
  return orders?.find(order => order.id === preferred) ?? orders?.[0]
}

/**
 * `enabled`: only for an account that does column work (STAFF with MAINTENANCE_COMMAND_EXECUTE or
 * INVENTORY_REMOVE_EXECUTE). `preferred`: a work order id to pick first (e.g. ?workOrder= from the work order page).
 * `stamp`: a value that changes when the screen reloads, to read the tasks again (progress, allowedOperations).
 */
export function useMachineWork(machineId: string | undefined, enabled: boolean, preferred?: string, stamp?: string | number): MachineWork {
  const [chosen, setChosen] = useState(preferred)
  const [tick, setTick] = useState(0)
  const orders = useApi(signal => (enabled && machineId
    ? workOrdersApi.mine({ status: ['IN_PROGRESS'], page: 0, size: 100 }, signal).then(page => page.content.filter(order => order.machineId === machineId))
    : Promise.resolve(undefined)), `${machineId}|my-work-orders|${enabled}|${tick}`)
  const selected = pickWorkOrder(orders.data, chosen ?? preferred)
  const withTasks = !!selected && !isLegacy(selected)
  const tasks = useApi(signal => (withTasks ? workOrderTasksApi.list(selected.id!, signal) : Promise.resolve(undefined)),
    `${selected?.id ?? ''}|machine-work-tasks|${withTasks}|${tick}|${stamp ?? ''}`)
  return {
    loading: enabled && !orders.data && !orders.error,
    error: orders.error,
    orders: orders.data,
    selected,
    select: setChosen,
    tasks: withTasks ? tasks.data : undefined,
    tasksError: withTasks ? tasks.error : undefined,
    hasWorkOrder: orders.data ? orders.data.length > 0 : undefined,
    reload: () => setTick(value => value + 1),
  }
}

/** Work orders still on the caller's list: what field work (STAFF) may look at in Tồn kho (X4, decided 2026-12-15). */
export const ON_SITE_OPEN_STATUSES = ['ASSIGNED', 'ACCEPTED', 'IN_PROGRESS'] as const
export interface OnSiteMachine { value: string; label: string; name: string; code: string }
/** The machines of the caller's open work orders, once each, by code. */
export function machinesOfWorkOrders(orders: readonly WorkOrder[] | undefined): OnSiteMachine[] {
  const seen = new Map<string, OnSiteMachine>()
  for (const order of orders ?? []) {
    if (!order.machineId || seen.has(order.machineId) || !ON_SITE_OPEN_STATUSES.includes(order.status as never)) continue
    const code = order.machineCode ?? '', name = order.machineName ?? code
    seen.set(order.machineId, { value: order.machineId, label: [name, code && code !== name ? code : ''].filter(Boolean).join(' · '), name, code })
  }
  return [...seen.values()].sort((a, b) => a.code.localeCompare(b.code))
}
/**
 * X4: field work sees Tồn kho read-only, only on the machines of its open work orders. undefined while loading or when
 * `enabled` is false (an Admin sees every machine). The server must scope GET /inventory the same way (BE doc).
 */
export function useOnSiteMachines(enabled: boolean): { machines?: OnSiteMachine[]; error?: Error; reload: () => void } {
  const state = useApi(signal => (enabled
    ? workOrdersApi.mine({ status: [...ON_SITE_OPEN_STATUSES], page: 0, size: 100 }, signal).then(page => machinesOfWorkOrders(page.content))
    : Promise.resolve(undefined)), `on-site-machines|${enabled}`)
  return { machines: state.data, error: state.error, reload: state.reload }
}
export const ON_SITE_STOCK_NOTE = 'Bạn chỉ xem tồn kho, ở các máy có phiếu công việc của bạn. Nạp hoặc lấy hộp ra làm trong phiếu đang làm ở máy.'
export const ON_SITE_NO_MACHINE = 'Bạn chưa có phiếu công việc nào đang mở nên chưa có máy để xem tồn kho. Phiếu được giao sẽ hiện ở Việc của tôi.'
export const ON_SITE_OTHER_MACHINE = 'Máy này không có phiếu công việc đang mở của bạn nên không xem được tồn kho. Chọn một máy trong ô Máy.'
