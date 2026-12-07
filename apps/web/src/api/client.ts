import {
  ApiError,
  type ApiErrorEnvelope,
  extractBusinessCode,
  normalizeFieldErrors,
} from './errors';
import {
  clearAuthSession,
  clearKioskKey,
  getAuthSession,
  getKioskKey,
} from './session';

export interface ApiEnvelope<T> {
  timestamp: string;
  message: string;
  data: T;
}

export interface PageResult<T> {
  content: T[];
  page: number;
  size: number;
  totalElements: number;
  totalPages: number;
}

export type AuthMode = 'jwt' | 'kiosk' | 'public';

export interface RequestOptions extends Omit<RequestInit, 'body'> {
  auth?: AuthMode;
  body?: unknown;
  query?: Record<string, string | number | boolean | Array<string | number> | undefined | null>;
  idempotencyKey?: string;
}

const API_BASE = (import.meta.env.VITE_API_BASE_URL as string | undefined)?.replace(/\/+$/, '') ?? '';

let serverClockSkewMs = 0;

export function getServerClockSkewMs(): number {
  return serverClockSkewMs;
}

function updateClockSkew(serverTimestamp?: string): void {
  if (!serverTimestamp) return;
  const parsed = Date.parse(serverTimestamp);
  if (!Number.isNaN(parsed)) {
    serverClockSkewMs = parsed - Date.now();
  }
}

export function buildApiUrl(
  path: string,
  query?: Record<string, string | number | boolean | Array<string | number> | undefined | null>,
): string {
  const normalizedPath = path.startsWith('/api/v1') ? path : `/api/v1${path.startsWith('/') ? path : `/${path}`}`;
  const url = new URL(`${API_BASE}${normalizedPath}`, window.location.origin);

  if (query) {
    Object.entries(query).forEach(([key, value]) => {
      if (value === undefined || value === null || value === '') return;
      if (Array.isArray(value)) {
        value.forEach((item) => {
          if (item !== undefined && item !== null && item !== '') {
            url.searchParams.append(key, String(item));
          }
        });
      } else {
        url.searchParams.set(key, String(value));
      }
    });
  }

  return API_BASE ? url.toString() : `${url.pathname}${url.search}`;
}

export async function apiRequest<T>(path: string, options: RequestOptions = {}): Promise<ApiEnvelope<T>> {
  const { auth = 'jwt', body, query, idempotencyKey, headers: customHeaders, ...rest } = options;
  const headers = new Headers(customHeaders);

  if (auth === 'jwt') {
    const session = getAuthSession();
    if (session?.accessToken) {
      headers.set('Authorization', `${session.tokenType || 'Bearer'} ${session.accessToken}`);
    }
  } else if (auth === 'kiosk') {
    const kioskKey = getKioskKey();
    if (kioskKey) {
      headers.set('X-Kiosk-Key', kioskKey);
    }
  }

  if (idempotencyKey) {
    headers.set('Idempotency-Key', idempotencyKey);
  }

  let preparedBody: BodyInit | undefined;
  if (body instanceof FormData) {
    preparedBody = body;
  } else if (body !== undefined) {
    if (!headers.has('Content-Type')) {
      headers.set('Content-Type', 'application/json');
    }
    preparedBody = JSON.stringify(body);
  }

  let response: Response;
  try {
    response = await fetch(buildApiUrl(path, query), {
      ...rest,
      headers,
      body: preparedBody,
    });
  } catch {
    throw new ApiError({
      status: 0,
      message: 'Network error',
      isNetworkError: true,
    });
  }

  if (response.status === 204) {
    return {
      timestamp: new Date(Date.now() + serverClockSkewMs).toISOString(),
      message: 'OK',
      data: undefined as T,
    };
  }

  const retryAfterHeader = response.headers.get('Retry-After');
  const retryAfterSeconds = retryAfterHeader ? Number.parseInt(retryAfterHeader, 10) : null;

  let parsedBody: unknown = null;
  const contentType = response.headers.get('Content-Type') ?? '';
  if (contentType.includes('application/json')) {
    try {
      parsedBody = await response.json();
    } catch {
      parsedBody = null;
    }
  } else {
    try {
      const text = await response.text();
      parsedBody = text ? { message: text } : null;
    } catch {
      parsedBody = null;
    }
  }

  if (!response.ok) {
    if (response.status === 401) {
      if (auth === 'jwt') {
        clearAuthSession();
      } else if (auth === 'kiosk') {
        clearKioskKey();
      }
    }

    const errEnvelope = (parsedBody ?? {}) as ApiErrorEnvelope;
    const rawMessage = errEnvelope.message || response.statusText || 'Request failed';
    throw new ApiError({
      status: response.status,
      message: rawMessage,
      businessCode: extractBusinessCode(rawMessage),
      fieldErrors: normalizeFieldErrors(errEnvelope.fieldErrors),
      retryAfterSeconds: Number.isNaN(retryAfterSeconds ?? NaN) ? null : retryAfterSeconds,
      rawBody: parsedBody,
    });
  }

  const envelope = parsedBody as ApiEnvelope<T>;
  updateClockSkew(envelope?.timestamp);
  return envelope;
}

export async function apiDownloadBlob(
  path: string,
  query?: Record<string, string | number | boolean | Array<string | number> | undefined | null>,
): Promise<{ blob: Blob; filename: string | null }> {
  const headers = new Headers();
  const session = getAuthSession();
  if (session?.accessToken) {
    headers.set('Authorization', `${session.tokenType || 'Bearer'} ${session.accessToken}`);
  }

  const response = await fetch(buildApiUrl(path, query), { method: 'GET', headers });
  if (!response.ok) {
    if (response.status === 401) clearAuthSession();
    throw new ApiError({ status: response.status, message: 'Không thể tải tệp xuất.' });
  }

  const disposition = response.headers.get('Content-Disposition') ?? '';
  const match = /filename\*?=(?:UTF-8'')?"?([^";]+)"?/i.exec(disposition);
  return {
    blob: await response.blob(),
    filename: match ? decodeURIComponent(match[1]) : null,
  };
}
