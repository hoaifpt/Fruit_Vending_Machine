// The backend's realtime channel (api-contract/realtime.md): one native WebSocket that says WHAT changed (topic, id), never
// the data; screens read it again through the REST API. Nothing depends on it: while it is down, screens refresh slowly.
// The credential goes into the first message only, never into the URL or a log.

export interface Change { topic: string; id?: string; machineId?: string }
/** `off`: not configured or nobody signed in; `connecting`: not ready (yet, or again); `ready`: changes are being told. */
export type RealtimeStatus = 'off' | 'connecting' | 'ready'

export const CLOSE_UNAUTHENTICATED = 4401
export const CLOSE_PASSWORD_CHANGE = 4403
export const CLOSE_TOO_MANY = 4429

export const REALTIME_PATH = '/ws/v1/realtime'
export const MAX_BACKOFF_MS = 60_000
export const TOO_MANY_RETRY_MS = 180_000

/** 1 s, 2 s, 4 s … 60 s, each between half and the whole of it, so clients do not all come back at the same moment. */
export function backoffMs(failures: number, random = Math.random()): number {
  const full = Math.min(MAX_BACKOFF_MS, 1000 * 2 ** Math.min(Math.max(failures - 1, 0), 10))
  return Math.round(full / 2 + (full / 2) * random)
}

/** http(s)://host → ws(s)://host/ws/v1/realtime; '' when there is no usable address. */
export function realtimeAddress(origin: string): string {
  const base = origin.trim().replace(/\/+$/, '').replace(/^http/i, 'ws')
  return /^wss?:\/\/[^/]+/i.test(base) ? base + REALTIME_PATH : ''
}

/**
 * Where the channel is: VITE_REALTIME_URL (the web on Vercel cannot proxy a WebSocket, so it names the backend), else the
 * API's own host, else the dev server's proxy. '' (no channel) in the mock and in a build that names none.
 */
export function configuredRealtimeAddress(): string {
  try {
    if (import.meta.env.VITE_API_MOCK) return ''
    const named = import.meta.env.VITE_REALTIME_URL || import.meta.env.VITE_API_BASE_URL
    return realtimeAddress(named || (import.meta.env.DEV ? window.location.origin : ''))
  } catch { return '' }
}

/** A message of the server as this client uses it; undefined for anything it does not know. */
export function readMessage(data: unknown): { type: 'READY' } | { type: 'CHANGED'; change: Change } | undefined {
  if (typeof data !== 'string') return undefined
  let body: Record<string, unknown>
  try { body = JSON.parse(data) as Record<string, unknown> } catch { return undefined }
  if (body?.type === 'READY') return { type: 'READY' }
  if (body?.type !== 'CHANGED' || typeof body.topic !== 'string') return undefined
  const text = (value: unknown) => (typeof value === 'string' && value ? value : undefined)
  return { type: 'CHANGED', change: { topic: body.topic, id: text(body.id), machineId: text(body.machineId) } }
}

export type Credential = { accessToken: string } | { kioskKey: string }
/** The parts of a WebSocket this uses (tests pass a fake). */
export interface Socket {
  onopen: ((event: never) => void) | null
  onmessage: ((event: { data: unknown }) => void) | null
  onclose: ((event: { code: number }) => void) | null
  send(data: string): void
  close(): void
}
export interface RealtimeOptions {
  url: string
  /** Read before every AUTH; null: nobody to connect for now (connects again on `authenticate()`). */
  credential: () => Promise<Credential | null>
  /** A new connection is ready: what changed while disconnected is not sent again, so reload what is on screen. */
  onReady: () => void
  onChange: (change: Change) => void
  /** 4401 / 4403. Resolve true to connect again (with a back-off), false to wait for `authenticate()`. */
  onRefused: (code: number) => Promise<boolean>
  onStatus?: (status: RealtimeStatus) => void
  createSocket?: (url: string) => Socket
  random?: () => number
  setTimer?: (callback: () => void, ms: number) => unknown
  clearTimer?: (handle: unknown) => void
}
export interface RealtimeConnection {
  /** Connects now; on a ready connection sends the (new) credential again, so it outlives the old token. */
  authenticate(): void
  /** Drops the connection and does not come back by itself (the network is gone, or the user changed). */
  disconnect(): void
  dispose(): void
}

export function createRealtime(options: RealtimeOptions): RealtimeConnection {
  const createSocket = options.createSocket ?? (url => new WebSocket(url) as unknown as Socket)
  const setTimer = options.setTimer ?? ((callback, ms) => setTimeout(callback, ms))
  const clearTimer = options.clearTimer ?? (handle => clearTimeout(handle as ReturnType<typeof setTimeout>))
  let socket: Socket | null = null
  let ready = false
  let timer: unknown = null
  let failures = 0
  let disposed = false
  /** Bumped whenever the current attempt is given up, so an answer that arrives late is ignored. */
  let attempt = 0

  const status = (next: RealtimeStatus) => { if (!disposed) options.onStatus?.(next) }
  function drop() {
    attempt += 1
    if (timer !== null) { clearTimer(timer); timer = null }
    const old = socket
    socket = null; ready = false
    if (old) { old.onopen = old.onmessage = old.onclose = null; try { old.close() } catch { /* already closed */ } }
  }
  function later(ms: number) {
    if (disposed) return
    if (timer !== null) clearTimer(timer)
    timer = setTimer(() => { timer = null; void connect() }, ms)
  }
  const retry = () => { failures += 1; later(backoffMs(failures, options.random?.())) }

  async function connect() {
    drop()
    const own = attempt
    status('connecting')
    const credential = await options.credential().catch(() => null)
    if (disposed || own !== attempt) return
    if (!credential) { status('off'); return }
    let next: Socket
    try { next = createSocket(options.url) } catch { retry(); return }
    socket = next
    next.onopen = () => { next.send(JSON.stringify({ type: 'AUTH', ...credential })) }
    next.onmessage = event => {
      const message = readMessage(event.data)
      // READY after an AUTH on the same connection: nothing was missed.
      if (message?.type === 'READY') { if (!ready) { ready = true; failures = 0; status('ready'); options.onReady() } }
      else if (message) options.onChange(message.change)
    }
    next.onclose = event => {
      drop()
      status('connecting')
      const closed = attempt
      if (event.code === CLOSE_UNAUTHENTICATED || event.code === CLOSE_PASSWORD_CHANGE) {
        void options.onRefused(event.code).catch(() => true).then(again => {
          if (disposed || closed !== attempt) return
          if (again) retry()
          else status('off')
        })
      } else if (event.code === CLOSE_TOO_MANY) later(TOO_MANY_RETRY_MS)
      else retry()
    }
  }

  return {
    authenticate() {
      if (disposed) return
      if (!ready) { failures = 0; void connect(); return }
      const own = attempt
      void options.credential().catch(() => null).then(credential => {
        if (disposed || own !== attempt || !socket) return
        if (credential) socket.send(JSON.stringify({ type: 'AUTH', ...credential }))
        else { drop(); status('off') }
      })
    },
    disconnect() { drop(); status('off') },
    dispose() { drop(); status('off'); disposed = true },
  }
}
