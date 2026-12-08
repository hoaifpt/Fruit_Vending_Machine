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
