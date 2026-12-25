import { useCallback, useEffect, useRef, useState } from 'react'
import { ApiError, markBackground, readsOf } from '../api/client.ts'
import { createLiveTrigger } from '../lib/live-trigger.ts'
import { createPoller, documentVisibility, normalizeInterval } from '../lib/poller.ts'
import type { RunKind } from '../lib/poller.ts'
import { concerns, gapFor, interestsOf, liveStatus, onLive } from './live.ts'

export interface ApiState<T> {
  data?: T
  error?: ApiError | Error
  /** Foreground load (first load, filter change, reload): screens may show a skeleton when there is no data yet. */
  loading: boolean
  /** Background poll in progress: keep showing the current data, at most a quiet indicator. */
  refreshing: boolean
  /** When the shown data was received (ms since epoch). */
  updatedAt?: number
  reload: () => void
}

export interface ApiOptions {
  /** Reload every `pollMs` ms (minimum 2 s) while the tab is visible. Stops after a 401/403. */
  pollMs?: number
  /** Extra errors that end polling for good (besides 401/403), e.g. an endpoint the backend has not shipped yet (404). */
  stopOn?: (error: unknown) => boolean
}

/** Quiet reload of what the server announces, while the realtime channel is down. */
export const SLOW_REFRESH_MS = 30_000

type LoadState<T> = Omit<ApiState<T>, 'reload'>

/** 401 (session gone) and 403 (no permission) will not fix themselves by polling again. */
export function stopsPolling(error: unknown): boolean {
  return error instanceof ApiError && (error.status === 401 || error.status === 403)
}

/** The record is no longer there for this user (a work order given to someone else, a permission taken away). */
export function isGone(error: unknown): boolean {
  if (error instanceof ApiError) return error.status === 403 || error.status === 404
  return !!error && typeof error === 'object' && (error as { kind?: unknown }).kind === 'not-found'
}

/**
 * Nothing is reloaded behind the user's back while the tab is hidden or a dialog is open: an edit keeps the data and the
 * `version` it was opened with, so someone else's change still answers 409 instead of being overwritten.
 */
function liveBlocked(): boolean {
  return document.visibilityState === 'hidden' || !!document.querySelector('[role="dialog"], [role="alertdialog"]')
}

/**
 * Runs `loader` whenever `key` changes (key must encode every input the loader reads), optionally polling.
 * It also runs, quietly, when the server announces a change of something the loader read (live.ts).
 * Only one request is in flight: a new load aborts the previous one, and polls wait for the last to settle.
 */
export function useApi<T>(loader: (signal: AbortSignal) => Promise<T>, key: string, options: ApiOptions = {}): ApiState<T> {
  const loaderRef = useRef({ loader, stopOn: options.stopOn })
  loaderRef.current = { loader, stopOn: options.stopOn }
  const pollMs = normalizeInterval(options.pollMs)
  const [state, setState] = useState<LoadState<T>>({ loading: true, refreshing: false })
  const [tick, setTick] = useState(0)
  useEffect(() => {
    let controller: AbortController | null = null
    /** Set after an error that a reload cannot fix (signed out, no permission, no such endpoint). */
    let stopped = false
    const run = (kind: RunKind | 'live') => new Promise<boolean>(resolve => {
      controller?.abort()
      const own = new AbortController()
      controller = own
      const background = kind !== 'initial'
      // Polls are not something the user waits on: their requests do not run the top progress bar.
      if (background) markBackground(own.signal)
      setState(previous => background ? { ...previous, refreshing: true } : { data: previous.data, updatedAt: previous.updatedAt, loading: true, refreshing: false })
      loaderRef.current.loader(own.signal).then(
        data => {
          if (!own.signal.aborted) setState({ data, loading: false, refreshing: false, updatedAt: Date.now() })
          resolve(true)
        },
        (error: ApiError | Error) => {
          if (own.signal.aborted) { resolve(true); return }
          stopped = stopsPolling(error) || !!loaderRef.current.stopOn?.(error)
          if (kind === 'live') {
            // Gone: take it off the screen. Any other failure stays quiet when there is something to show; it is tried again.
            setState(previous => isGone(error) || previous.data === undefined ? { error, loading: false, refreshing: false } : { ...previous, refreshing: false })
            resolve(stopped || isGone(error))
            return
          }
          // A failed poll keeps the data on screen next to the error; a failed foreground load shows the error alone.
          setState(previous => background ? { ...previous, error, loading: false, refreshing: false } : { error, loading: false, refreshing: false })
          resolve(!stopped)
        },
      )
    })
    const poller = createPoller({ intervalMs: pollMs, run, visibility: documentVisibility() })
    poller.start()
    const reads = () => readsOf(controller?.signal)
    const trigger = createLiveTrigger({ run: () => (stopped ? Promise.resolve(true) : run('live')), gapMs: () => gapFor(reads()), blocked: liveBlocked })
    const announced = () => reads().some(read => interestsOf(read).length > 0)
    const stopListening = onLive(signal => {
      if (signal.type === 'resync' ? announced() : concerns(signal.change, reads())) trigger.poke()
    })
    const slow = setInterval(() => {
      if (!pollMs && liveStatus() === 'connecting' && announced()) trigger.poke()
    }, SLOW_REFRESH_MS)
    return () => { stopListening(); clearInterval(slow); trigger.dispose(); poller.dispose(); controller?.abort() }
  }, [key, tick, pollMs])
  const reload = useCallback(() => setTick(value => value + 1), [])
  return { ...state, reload }
}

export function errorMessage(error: unknown): string {
  return error instanceof Error ? error.message : 'Đã xảy ra lỗi. Vui lòng thử lại.'
}
