// Single HTTP client for the management API. Contract: api-contract/api.yaml (types in ./schema.d.ts).
import { beginProgress } from '../lib/progress.ts'
import { INVALID_REQUEST, isValidationFailedMessage, normalizeFieldErrors } from './field-errors.ts'

export class ApiError extends Error {
  readonly status: number
  readonly fieldErrors: Record<string, string>
  /** Seconds of the `Retry-After` header of a 429 (public report form), when the server sent one. */
  readonly retryAfterSeconds?: number
  /**
   * B5 (BE requirements 15/12/2026): the stable error code the backend will add next to `message` (e.g. VERSION_CONFLICT),
   * and its parameters. Until then undefined; errorCodeOf() falls back to the `CODE: message` prefix.
   */
  readonly code?: string
  readonly params?: Readonly<Record<string, unknown>>
  /** B5 (#147): the stable code of each field error (field → code, e.g. currentPassword → CURRENT_PASSWORD_WRONG). */
  readonly fieldCodes: Readonly<Record<string, string>>
  constructor(status: number, message: string, fieldErrors: Record<string, string> = {}, retryAfterSeconds?: number, extra: { code?: string; params?: Record<string, unknown>; fieldCodes?: Record<string, string> } = {}) {
    super(message)
    this.name = 'ApiError'
    this.status = status
    this.fieldErrors = fieldErrors
    if (retryAfterSeconds !== undefined) this.retryAfterSeconds = retryAfterSeconds
    if (extra.code) this.code = extra.code
    if (extra.params) this.params = extra.params
    this.fieldCodes = extra.fieldCodes ?? {}
  }
}

const CODE = /^[A-Z][A-Z0-9_]{2,}$/
/** The backend's error code: the `code` field (B5) when sent, else the `CODE:` prefix of the message; undefined otherwise. */
export function errorCodeOf(error: unknown): string | undefined {
  if (!(error instanceof ApiError)) return undefined
  return error.code ?? /^([A-Z][A-Z0-9_]{2,}):/.exec(error.message)?.[1]
}
/** Whether the error carries `code`: as its code (B5 or prefix), or still only named inside the English message. */
export function hasErrorCode(error: unknown, code: string): boolean {
  return error instanceof ApiError && (errorCodeOf(error) === code || new RegExp(`\\b${code}\\b`).test(error.message))
}

/** `Retry-After` as whole seconds (delta-seconds only; an HTTP date or anything else is ignored). */
export function retryAfterOf(value: string | null | undefined): number | undefined {
  const text = value?.trim() ?? ''
  return /^\d{1,6}$/.test(text) ? Number(text) : undefined
}

type QueryScalar = string | number | boolean | null | undefined
/** An array repeats the parameter (`status=OPEN&status=ASSIGNED`), as Spring binds a List. */
type QueryValue = QueryScalar | readonly QueryScalar[]
export interface RequestOptions {
  query?: Record<string, QueryValue>
  body?: unknown
  signal?: AbortSignal
  /** false for public endpoints (login) and kiosk calls: no Authorization header, no 401 session reset. */
  auth?: boolean
  /** Extra request headers (for example X-Kiosk-Key). Never logged. */
  headers?: Record<string, string>
  timeoutMs?: number
}

/** Unwrapped `data` plus envelope metadata: HTTP status and the server `timestamp` (for clock-skew correction). */
export interface ApiResult<T> { data: T; status: number; serverTime?: number }

export interface ClientConfig {
  baseUrl: string
  fetcher: typeof fetch
  getToken: () => string | null
  /** 401 on an authenticated call. `token` is the one that request sent, so a late 401 from an old session can be ignored. */
  onUnauthorized: (token: string | null) => void
  /** Before an authenticated call (BE #141): refreshes a session whose access token is about to expire. */
  beforeRequest: () => Promise<void>
  /** After a 401 for `token` (`code`: the server's error code): whether a newer access token is available, so the call is sent once more with it. */
  retryAfterUnauthorized: (token: string | null, code?: string) => Promise<boolean>
  /** BE #160: 403 PASSWORD_CHANGE_REQUIRED for `token` (a temporary password set by an administrator). */
  onPasswordChangeRequired: (token: string | null) => void
}

const API_PREFIX = '/api/v1'
const TIMEOUT_MS = 20_000

// Each variable is read by its full name (`import.meta.env.VITE_…`) so Vite inlines only that value: reading the whole
// `import.meta.env` object would put every VITE_* variable (also dev-only secrets) into the bundle. Outside Vite (node
// tests) `import.meta.env` is undefined, hence the try.
function envBaseUrl(): string {
  try { return (import.meta.env.VITE_API_BASE_URL ?? '').trim().replace(/\/+$/, '') } catch { return '' }
}

const config: ClientConfig = {
  baseUrl: envBaseUrl(),
  fetcher: (...args) => fetch(...args),
  getToken: () => null,
  onUnauthorized: () => {},
  beforeRequest: async () => {},
  retryAfterUnauthorized: async () => false,
  onPasswordChangeRequired: () => {},
}

export function configureClient(patch: Partial<ClientConfig>) {
  Object.assign(config, patch)
}

export function buildUrl(path: string, query?: Record<string, QueryValue>, baseUrl = config.baseUrl): string {
  const params = new URLSearchParams()
  for (const [key, value] of Object.entries(query ?? {})) {
    for (const item of Array.isArray(value) ? value : [value]) {
      if (item === undefined || item === null || item === '') continue
      params.append(key, String(item))
    }
  }
  const search = params.toString()
  return `${baseUrl}${API_PREFIX}${path}${search ? `?${search}` : ''}`
}

const GENERIC_MESSAGES: Record<number, string> = {
  401: 'Phiên đăng nhập đã hết hạn. Vui lòng đăng nhập lại.',
  403: 'Bạn không có quyền thực hiện thao tác này.',
  404: 'Không tìm thấy dữ liệu yêu cầu.',
}

async function readError(response: Response): Promise<ApiError> {
  let body: { message?: unknown; fieldErrors?: unknown; code?: unknown; params?: unknown } = {}
  try { body = await response.json() } catch { /* body is not JSON; never surface it */ }
  const fieldErrors: Record<string, string> = {}
  const fieldCodes: Record<string, string> = {}
  if (Array.isArray(body.fieldErrors)) {
    // B5: a list of {field, code, params, message}; the screens still read field → message, and field → code when they need it.
    for (const entry of body.fieldErrors as unknown[]) {
      const row = (entry && typeof entry === 'object' ? entry : {}) as Record<string, unknown>
      if (typeof row.field === 'string' && typeof row.message === 'string' && !(row.field in fieldErrors)) {
        fieldErrors[row.field] = row.message
        if (typeof row.code === 'string' && CODE.test(row.code)) fieldCodes[row.field] = row.code
      }
    }
  } else if (body.fieldErrors && typeof body.fieldErrors === 'object') {
    for (const [field, message] of Object.entries(body.fieldErrors)) if (typeof message === 'string') fieldErrors[field] = message
  }
  const code = typeof body.code === 'string' && CODE.test(body.code) ? body.code : undefined
  const params = code && body.params && typeof body.params === 'object' && !Array.isArray(body.params) ? body.params as Record<string, unknown> : undefined
  // `update.request.percent` (method validation) and `percent` (body validation) both reach the screens as `percent`.
  const fields = normalizeFieldErrors(fieldErrors)
  const { status } = response
  // Only 400/409 messages are business messages from the contract; everything else is generic.
  // The backend's generic "Request validation failed" says nothing: a 400 then gets one Vietnamese line with the next step.
  const backendMessage = (status === 400 || status === 409) && typeof body.message === 'string' && body.message.trim() && !isValidationFailedMessage(body.message) ? body.message : ''
  const message = backendMessage || GENERIC_MESSAGES[status] || (status >= 500 ? 'Hệ thống đang gặp sự cố. Vui lòng thử lại.' : status === 400 ? INVALID_REQUEST : 'Yêu cầu không hợp lệ.')
  return new ApiError(status, message, fields, status === 429 ? retryAfterOf(response.headers.get('Retry-After')) : undefined, { code, params, fieldCodes })
}

export async function request<T>(method: string, path: string, options: RequestOptions = {}): Promise<T> {
  return (await requestWithMeta<T>(method, path, options)).data
}

/** Signals of background work (polling): requests made with them do not move the top progress bar. */
const backgroundSignals = new WeakSet<AbortSignal>()
/** Marks requests made with `signal` as background work the user is not waiting on (no top progress bar). */
export function markBackground(signal: AbortSignal): AbortSignal {
  backgroundSignals.add(signal)
  return signal
}

/** A GET made with a signal: its path and, when it asks about one machine, that machine. */
export interface ApiRead { path: string; machineId?: string }
const signalReads = new WeakMap<AbortSignal, ApiRead[]>()
/** What was read with `signal` so far, so a screen can tell which announced changes concern it (admin/live.ts). */
export function readsOf(signal: AbortSignal | undefined): readonly ApiRead[] { return (signal && signalReads.get(signal)) ?? [] }
function noteRead(signal: AbortSignal, path: string, query: RequestOptions['query']) {
  const reads = signalReads.get(signal) ?? []
  const machineId = query?.machineId
  reads.push({ path, ...(typeof machineId === 'string' && machineId ? { machineId } : {}) })
  signalReads.set(signal, reads)
}

export async function requestWithMeta<T>(method: string, path: string, options: RequestOptions = {}): Promise<ApiResult<T>> {
  if (method === 'GET' && options.signal) noteRead(options.signal, path, options.query)
  const done = options.signal && backgroundSignals.has(options.signal) ? () => {} : beginProgress()
  try { return await send<T>(method, path, options) } finally { done() }
}

async function send<T>(method: string, path: string, options: RequestOptions, retried = false): Promise<ApiResult<T>> {
  const { query, body, signal, auth = true, timeoutMs = TIMEOUT_MS } = options
  const headers: Record<string, string> = { Accept: 'application/json', ...options.headers }
  // FormData (multipart, e.g. the public incident report with a photo) goes as is: the browser sets the boundary.
  const multipart = typeof FormData !== 'undefined' && body instanceof FormData
  if (body !== undefined && !multipart) headers['Content-Type'] = 'application/json'
  if (auth) await config.beforeRequest()
  const token = auth ? config.getToken() : null
  if (token) headers.Authorization = `Bearer ${token}`
  const timeout = AbortSignal.timeout(timeoutMs)
  let response: Response
  try {
    response = await config.fetcher(buildUrl(path, query), {
      method, headers, cache: 'no-store',
      body: body === undefined ? undefined : multipart ? body as FormData : JSON.stringify(body),
      signal: signal ? AbortSignal.any([signal, timeout]) : timeout,
    })
  } catch (error) {
    if (signal?.aborted) throw error
    if (timeout.aborted) throw new ApiError(0, 'Kết nối mất quá nhiều thời gian. Vui lòng thử lại.')
    throw new ApiError(0, 'Không thể kết nối đến hệ thống. Kiểm tra kết nối mạng và thử lại.')
  }
  if (!response.ok) {
    const error = await readError(response)
    if (response.status === 401 && auth) {
      // The access token was refused: once, with the session's newer token (refreshed now or by another tab).
      if (!retried && await config.retryAfterUnauthorized(token, errorCodeOf(error))) return send<T>(method, path, options, true)
      config.onUnauthorized(token)
    }
    if (response.status === 403 && auth && errorCodeOf(error) === 'PASSWORD_CHANGE_REQUIRED') config.onPasswordChangeRequired(token)
    throw error
  }
  if (response.status === 204) return { data: undefined as T, status: 204 }
  let envelope: { data?: T; timestamp?: unknown }
  try { envelope = await response.json() } catch { throw new ApiError(response.status, 'Phản hồi từ hệ thống không hợp lệ.') }
  const serverTime = typeof envelope.timestamp === 'string' ? Date.parse(envelope.timestamp) : NaN
  noteServerTime(Number.isFinite(serverTime) ? serverTime : undefined)
  return { data: envelope.data as T, status: response.status, serverTime: Number.isFinite(serverTime) ? serverTime : undefined }
}

/**
 * Server clock minus client clock (ms), from the `timestamp` of the last 2xx envelope; 0 until one arrives. Lets screens
 * compare server instants (e.g. `lastSeenAt`) with "now" on the server's clock, so a wrong PC clock does not show a
 * machine OFFLINE or online by mistake. Includes the response's transit time (a few hundred ms at most).
 */
let serverOffsetMs = 0
export function serverClockOffset(): number { return serverOffsetMs }
/** "Now" on the server's clock (ms). */
export function serverNow(): number { return Date.now() + serverOffsetMs }
/** Records the server time of a response received at `receivedAt` (client clock). Ignores unreadable times. */
export function noteServerTime(serverTime: number | undefined, receivedAt = Date.now()) {
  if (typeof serverTime === 'number' && Number.isFinite(serverTime)) serverOffsetMs = serverTime - receivedAt
}

/**
 * A binary response read with the session's Authorization header (a customer report photo, which a plain <img src>
 * could not authenticate). Errors and 401 behave as for JSON calls; the caller makes the object URL and revokes it.
 */
export async function requestBlob(path: string, signal?: AbortSignal): Promise<Blob> {
  return (await requestFile(path, { accept: 'image/jpeg, image/png', signal })).blob
}

/** A file answered by the server: its bytes, the name of `Content-Disposition` (when readable) and its type. */
export interface FileResult { blob: Blob; fileName?: string; contentType: string }

/**
 * File name of a `Content-Disposition` header: `filename*=UTF-8''…` (RFC 5987) wins over `filename="…"`. Path parts
 * and control characters are dropped, so the name can be given to a download link as is. Undefined when absent.
 */
export function fileNameFromDisposition(header: string | null | undefined): string | undefined {
  if (!header) return undefined
  let name: string | undefined
  const extended = /filename\*\s*=\s*([^']*)'[^']*'([^;]+)/i.exec(header)
  if (extended) {
    try { name = decodeURIComponent(extended[2].trim().replace(/^"|"$/g, '')) } catch { name = undefined }
  }
  if (!name) {
    const plain = /filename\s*=\s*("(?:[^"\\]|\\.)*"|[^;]+)/i.exec(header)
    if (plain) name = plain[1].trim().replace(/^"|"$/g, '').replace(/\\(.)/g, '$1')
  }
  // eslint-disable-next-line no-control-regex
  const clean = name?.split(/[\\/]/).pop()?.replace(/[\u0000-\u001f\u007f]/g, '').trim()
  return clean || undefined
}

/**
 * A binary response read with the session's Authorization header: a customer report photo (which a plain <img src>
 * could not authenticate) or a report export (CSV/PDF attachment). Errors and 401 behave as for JSON calls.
 */
export async function requestFile(path: string, options: { query?: RequestOptions['query']; accept?: string; signal?: AbortSignal; timeoutMs?: number } = {}): Promise<FileResult> {
  const { query, accept = '*/*', signal, timeoutMs = TIMEOUT_MS } = options
  const done = beginProgress()
  try {
    return await fetchFile(path, { query, accept, signal, timeoutMs }, false)
  } finally { done() }
}

async function fetchFile(path: string, options: { query?: RequestOptions['query']; accept: string; signal?: AbortSignal; timeoutMs: number }, retried: boolean): Promise<FileResult> {
  const { query, accept, signal, timeoutMs } = options
  await config.beforeRequest()
  const token = config.getToken()
  const timeout = AbortSignal.timeout(timeoutMs)
  {
    let response: Response
    try {
      response = await config.fetcher(buildUrl(path, query), {
        method: 'GET', cache: 'no-store', headers: { Accept: accept, ...(token ? { Authorization: `Bearer ${token}` } : {}) },
        signal: signal ? AbortSignal.any([signal, timeout]) : timeout,
      })
    } catch (error) {
      if (signal?.aborted) throw error
      throw new ApiError(0, timeout.aborted ? 'Kết nối mất quá nhiều thời gian. Vui lòng thử lại.' : 'Không thể kết nối đến hệ thống. Kiểm tra kết nối mạng và thử lại.')
    }
    if (!response.ok) {
      const error = await readError(response)
      if (response.status === 401) {
        if (!retried && await config.retryAfterUnauthorized(token, errorCodeOf(error))) return fetchFile(path, options, true)
        config.onUnauthorized(token)
      }
      throw error
    }
    const blob = await response.blob()
    return { blob, fileName: fileNameFromDisposition(response.headers.get('Content-Disposition')), contentType: response.headers.get('Content-Type') ?? blob.type }
  }
}

export const api = {
  get: <T>(path: string, query?: RequestOptions['query'], signal?: AbortSignal) => request<T>('GET', path, { query, signal }),
  /** `headers`: extra headers of an authenticated call, e.g. the Idempotency-Key of a maintenance command. */
  post: <T>(path: string, body?: unknown, headers?: Record<string, string>) => request<T>('POST', path, { body, headers }),
  put: <T>(path: string, body: unknown) => request<T>('PUT', path, { body }),
  patch: <T>(path: string, body: unknown) => request<T>('PATCH', path, { body }),
  /** Only for the few contract DELETEs (a restock line not loaded yet); records are never deleted otherwise. */
  delete: <T>(path: string) => request<T>('DELETE', path),
}
