/**
 * Generate a unique Idempotency-Key (8-64 chars matching [A-Za-z0-9_-]).
 * Call once per user click and reuse the same key on retries.
 */
export function createIdempotencyKey(prefix = 'fv'): string {
  const cleanPrefix = prefix.replace(/[^A-Za-z0-9_-]/g, '').slice(0, 12) || 'fv';
  if (typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function') {
    return `${cleanPrefix}_${crypto.randomUUID().replace(/-/g, '')}`;
  }
  const randomPart = `${Date.now().toString(36)}_${Math.random().toString(36).slice(2, 12)}`;
  return `${cleanPrefix}_${randomPart}`.slice(0, 64);
}
