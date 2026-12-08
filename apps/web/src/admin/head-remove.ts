// Shared state of the stock map's "Rút hộp" buttons for dispense-failed heads (./head-remove-parts.tsx): the machine's
// status and connection (read every 30 s), its newest maintenance command, its open columns (#91) and the caller's
// IN_PROGRESS work order of the machine with its tasks (#89/#93), read once for the whole map.
import { useState } from 'react'
import { machinesApi, maintenanceCommandsApi } from '../api/resources.ts'
import type { Machine, MaintenanceCommand, Slot } from '../api/resources.ts'
import { CONNECTION_POLL_MS } from './connection.ts'
import { useMachineWork } from './machine-work.ts'
import type { MachineWork } from './machine-work.ts'
import { MAINTENANCE_IDLE_POLL_MS, createAttempts, isMaintenanceMissing, openColumns, runningCommand } from './maintenance-commands.ts'
import type { Attempts } from './maintenance-commands.ts'
import { useApi } from './useApi.ts'
import { useConnection } from './useConnection.ts'

/** What every head button of one machine shares: fresh machine status and connection, the running command, reloads. */
export interface HeadCommandEnv {
  machine: Machine
  connection: ReturnType<typeof useConnection>
  running?: MaintenanceCommand
  missing: boolean
  attempts: Attempts
  /** Columns of the machine open for emptying (#91): no REMOVE_ITEM until they are closed. */
  openColumns: string[]
  /** The work order the command is sent under (#89) and its tasks (#93). */
  work: MachineWork
  /** Reload the map (boxes, summaries) and the commands. */
  refresh: () => void
}

/**
 * One read of the machine (status, lastSeenAt, every 30 s) and of its newest maintenance command for all heads of the
 * map, read again whenever the map reloads (`mapLoadedAt`). `enabled`: only when the map has a dispense-failed head and the account may send commands.
 */
export function useHeadCommandEnv(machine: Machine | undefined, enabled: boolean, reloadMap: () => void, mapLoadedAt?: number, slots?: readonly Slot[]): HeadCommandEnv | undefined {
  const machineId = machine?.id ?? ''
  const [tick, setTick] = useState(0)
  const live = useApi(signal => (enabled && machineId ? machinesApi.get(machineId, signal) : Promise.resolve(undefined)),
    `${machineId}|head-command-machine|${enabled}|${tick}|${mapLoadedAt ?? ''}`, { pollMs: CONNECTION_POLL_MS })
  const fresh = live.data?.id === machineId ? live.data : undefined
  const connection = useConnection(fresh ? fresh.lastSeenAt : machine?.lastSeenAt, live, fresh ? fresh.connectivity : machine?.connectivity)
  const newest = useApi(signal => (enabled && machineId ? maintenanceCommandsApi.list({ machineId, page: 0, size: 1 }, signal) : Promise.resolve(undefined)),
    `${machineId}|head-command|${enabled}|${tick}|${mapLoadedAt ?? ''}`, { pollMs: MAINTENANCE_IDLE_POLL_MS, stopOn: isMaintenanceMissing })
  const [attempts] = useState(createAttempts)
  const work = useMachineWork(machineId || undefined, enabled, undefined, mapLoadedAt)
  if (!machine || !enabled) return undefined
  return {
    machine: fresh ? { ...machine, status: fresh.status } : machine,
    connection,
    running: runningCommand(newest.data?.content),
    missing: isMaintenanceMissing(newest.error) && !newest.data,
    attempts,
    openColumns: openColumns(slots),
    work,
    refresh: () => { setTick(value => value + 1); work.reload(); reloadMap() },
  }
}
