export type UserRole = 'ROLE_ADMIN' | 'ROLE_STAFF';

export interface AuthSession {
  accessToken: string;
  tokenType: string;
  expiresIn: number;
  expiresAtMs: number;
  sub: string;
  email: string;
  roles: UserRole[];
}

const JWT_STORAGE_KEY = 'fv_auth_session';
const KIOSK_KEY_STORAGE = 'fv_kiosk_key';

let memorySession: AuthSession | null = null;
const sessionListeners = new Set<() => void>();

function notifySessionChange(): void {
  sessionListeners.forEach((listener) => listener());
}

/**
 * Decode JWT payload safely without external dependencies.
 * Never logs or exposes raw token strings.
 */
export function decodeJwtClaims(token: string): { sub: string; email: string; roles: UserRole[]; exp?: number } {
  try {
    const parts = token.split('.');
    if (parts.length < 2) {
      return { sub: '', email: '', roles: [] };
    }
    const base64Url = parts[1];
    const base64 = base64Url.replace(/-/g, '+').replace(/_/g, '/');
    const padded = base64.padEnd(base64.length + ((4 - (base64.length % 4)) % 4), '=');
    const json = decodeURIComponent(
      atob(padded)
        .split('')
        .map((c) => `%${(`00${c.charCodeAt(0).toString(16)}`).slice(-2)}`)
        .join(''),
    );
    const payload = JSON.parse(json) as {
      sub?: string;
      email?: string;
      roles?: string[];
      exp?: number;
    };
    const roles = Array.isArray(payload.roles)
      ? payload.roles.filter((r): r is UserRole => r === 'ROLE_ADMIN' || r === 'ROLE_STAFF')
      : [];
    return {
      sub: typeof payload.sub === 'string' ? payload.sub : '',
      email: typeof payload.email === 'string' ? payload.email : '',
      roles,
      exp: typeof payload.exp === 'number' ? payload.exp : undefined,
    };
  } catch {
    return { sub: '', email: '', roles: [] };
  }
}

export function getAuthSession(): AuthSession | null {
  if (memorySession) {
    if (Date.now() >= memorySession.expiresAtMs) {
      clearAuthSession();
      return null;
    }
    return memorySession;
  }

  try {
    const raw = sessionStorage.getItem(JWT_STORAGE_KEY);
    if (!raw) return null;
    const parsed = JSON.parse(raw) as AuthSession;
    if (!parsed?.accessToken || Date.now() >= parsed.expiresAtMs) {
      sessionStorage.removeItem(JWT_STORAGE_KEY);
      return null;
    }
    memorySession = parsed;
    return parsed;
  } catch {
    return null;
  }
}

export function setAuthSession(accessToken: string, tokenType = 'Bearer', expiresIn = 3600): AuthSession {
  const claims = decodeJwtClaims(accessToken);
  const expiresAtMs = claims.exp ? claims.exp * 1000 : Date.now() + expiresIn * 1000;
  const session: AuthSession = {
    accessToken,
    tokenType,
    expiresIn,
    expiresAtMs,
    sub: claims.sub,
    email: claims.email,
    roles: claims.roles,
  };
  memorySession = session;
  try {
    sessionStorage.setItem(JWT_STORAGE_KEY, JSON.stringify(session));
  } catch {
    // Ignore storage quota errors; memory session remains active.
  }
  notifySessionChange();
  return session;
}

export function clearAuthSession(): void {
  memorySession = null;
  try {
    sessionStorage.removeItem(JWT_STORAGE_KEY);
  } catch {
    // Ignore
  }
  notifySessionChange();
}

export function subscribeAuthSession(listener: () => void): () => void {
  sessionListeners.add(listener);
  return () => {
    sessionListeners.delete(listener);
  };
}

export function isAdmin(session: AuthSession | null): boolean {
  return Boolean(session?.roles.includes('ROLE_ADMIN'));
}

export function isStaff(session: AuthSession | null): boolean {
  return Boolean(session?.roles.includes('ROLE_STAFF'));
}

export function getKioskKey(): string | null {
  try {
    const value = localStorage.getItem(KIOSK_KEY_STORAGE);
    return value && value.trim().length > 0 ? value.trim() : null;
  } catch {
    return null;
  }
}

export function setKioskKey(kioskKey: string): void {
  try {
    localStorage.setItem(KIOSK_KEY_STORAGE, kioskKey.trim());
  } catch {
    // Ignore
  }
}

export function clearKioskKey(): void {
  try {
    localStorage.removeItem(KIOSK_KEY_STORAGE);
  } catch {
    // Ignore
  }
}
