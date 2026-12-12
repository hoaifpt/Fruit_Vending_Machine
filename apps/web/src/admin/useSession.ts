import { useCallback, useMemo, useSyncExternalStore } from 'react'
import { getMe, getSession, subscribeSession } from '../api/session.ts'
import type { Role } from '../api/session.ts'
import { permissionsOf } from './permissions.ts'
import type { Permission, Subject } from './permissions.ts'

const NO_ROLES: Role[] = []

/**
 * Current session plus `can(permission)`; screens ask `can` instead of comparing roles (see permissions.ts).
 * `subject` carries the permissions of GET /auth/me once loaded (role table until then).
 */
export function useSession() {
  const session = useSyncExternalStore(subscribeSession, () => getSession(), () => null)
  const me = useSyncExternalStore(subscribeSession, () => getMe(), () => null)
  const roles = session?.user.roles ?? NO_ROLES
  const subject = useMemo<Subject>(() => ({ roles, permissions: me?.permissions }), [roles, me])
  const granted = useMemo(() => permissionsOf(subject), [subject])
  const can = useCallback((permission: Permission) => granted.has(permission), [granted])
  return { session, roles, subject, me, can }
}
