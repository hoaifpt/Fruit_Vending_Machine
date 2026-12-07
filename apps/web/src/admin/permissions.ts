// The single place that decides what the web shows to whom. Pages, navigation and route guards ask `can()`;
// none of them compare roles directly. Permission codes are the backend's (V13, V16–V30 of
// backend/src/main/resources/db/migration): UPPER_SNAKE, one per endpoint group, read and write kept apart exactly as the
// backend's @PreAuthorize checks them.
//
// Today the permissions are derived from the roles in the JWT (the backend has no endpoint returning them yet, see
// api-contract/drafts/auth-me.yaml). When GET /auth/me ships, pass its `permissions` array as `Subject.permissions`
// and nothing else changes. This is a UI hint only: the backend remains the authority and every call must still handle 403.
import type { Role } from '../api/session.ts'

/** Every code of the backend's permissions table, in migration order. */
export const PERMISSIONS = [
  // V13 (#48)
  'USER_READ', 'USER_WRITE', 'PERMISSION_MANAGE',
  'PRODUCT_READ', 'PRODUCT_WRITE',
  'MACHINE_READ', 'MACHINE_WRITE', 'KIOSK_CREDENTIAL_MANAGE',
  'BATCH_READ', 'BATCH_CREATE',
  'INVENTORY_READ', 'INVENTORY_WRITE',
  'ORDER_READ', 'PAYMENT_READ', 'PAYMENT_WEBHOOK_LOG_READ',
  // V16 audit log, V17 alerts, V18 near-expiry pricing
  'AUDIT_LOG_READ',
  'ALERT_READ', 'ALERT_MANAGE', 'ALERT_NOTIFY',
  'PRICING_READ', 'PRICING_MANAGE',
  // V19 maintenance commands, V20 work orders, V21 restock, V22 maintenance plans
  'MAINTENANCE_COMMAND_READ', 'MAINTENANCE_COMMAND_EXECUTE', 'MACHINE_RESET',
  'WORK_ORDER_READ_ALL', 'WORK_ORDER_READ_ASSIGNED', 'WORK_ORDER_MANAGE', 'WORK_ORDER_EXECUTE',
  'RESTOCK_PLAN', 'RESTOCK_EXECUTE', 'INVENTORY_LOAD_DIRECT',
  'MAINTENANCE_PLAN_READ', 'MAINTENANCE_PLAN_MANAGE',
  // V23 refunds, V24 customer reports, V25 dashboard and sales reports
  'PAYMENT_REFUND', 'REFUND_READ',
  'CUSTOMER_REPORT_READ', 'CUSTOMER_REPORT_MANAGE', 'MACHINE_REPORT_LINK_MANAGE',
  'DASHBOARD_READ', 'REPORT_SALES_READ', 'REPORT_EXPORT',
  // V26 kiosk pairing codes (#78), ADMIN only
  'KIOSK_PAIRING_MANAGE',
  // V28 work order evidence (#82), ADMIN only: approve / reject submitted work orders
  'WORK_ORDER_REVIEW',
  // V30 staff column operations (#89), STAFF only: take a bowl out by hand under an assigned work order
  'INVENTORY_REMOVE_EXECUTE',
] as const
export type Permission = (typeof PERMISSIONS)[number]

export const ROLES: readonly Role[] = ['ADMIN', 'STAFF']

/**
 * Column work (#89, V30): sending column commands, reconciling them and taking bowls out by hand belong to STAFF under an
 * assigned work order. The backend never grants them to ADMIN (400 ADMIN_CANNOT_OPERATE_MACHINE on the role API).
 */
export const STAFF_ONLY_PERMISSIONS: readonly Permission[] = ['MAINTENANCE_COMMAND_EXECUTE', 'INVENTORY_REMOVE_EXECUTE']

/**
 * Role → permission seed of the migrations (the backend grants each code separately; a write code does not imply its
 * read code). ADMIN: every permission but the column work of STAFF (V30). STAFF: operations on site, never payments,
 * refunds, users, roles or sales figures.
 */
export const ROLE_PERMISSIONS: Readonly<Record<Role, readonly Permission[]>> = {
  ADMIN: PERMISSIONS.filter(code => !STAFF_ONLY_PERMISSIONS.includes(code)),
  STAFF: [
    'PRODUCT_READ', 'MACHINE_READ', 'BATCH_READ', 'BATCH_CREATE', 'INVENTORY_READ', 'INVENTORY_WRITE', 'ORDER_READ', // V13
    'ALERT_READ', 'ALERT_MANAGE', // V17
    'PRICING_READ', // V18
    'MAINTENANCE_COMMAND_READ', 'MAINTENANCE_COMMAND_EXECUTE', // V19
    'WORK_ORDER_READ_ASSIGNED', 'WORK_ORDER_EXECUTE', // V20
    'RESTOCK_EXECUTE', // V21
    'MAINTENANCE_PLAN_READ', // V22
    'CUSTOMER_REPORT_READ', // V24 (only reports of their own work orders, server-side)
    'DASHBOARD_READ', // V25
    'INVENTORY_REMOVE_EXECUTE', // V30
  ],
}
const KNOWN: readonly string[] = PERMISSIONS

/** Who is asking: roles from the session and, once the backend provides them, explicit permissions. */
export interface Subject { roles: readonly Role[]; permissions?: readonly string[] }

/** Effective permissions of a subject; explicit permissions win over the role table, unknown codes are ignored. */
export function permissionsOf(subject: Subject | readonly Role[]): Set<Permission> {
  const { roles, permissions } = Array.isArray(subject) ? { roles: subject as readonly Role[], permissions: undefined } : subject as Subject
  const granted = new Set<Permission>()
  const source = permissions ?? roles.flatMap(role => ROLE_PERMISSIONS[role] ?? [])
  for (const name of source) if (KNOWN.includes(name)) granted.add(name as Permission)
  return granted
}

export function can(subject: Subject | readonly Role[], permission: Permission): boolean {
  return permissionsOf(subject).has(permission)
}

/** Roles that hold a permission, in ROLES order (used for display and the legacy `roles` field of routes). */
export function rolesWith(permission: Permission): Role[] {
  return ROLES.filter(role => can([role], permission))
}

/**
 * Field work: pulling a jammed box, taking expired boxes out, loading boxes (restock, with or without a work order),
 * sending maintenance commands and carrying out a work order on site. It is done by STAFF; an ADMIN only assigns it
 * (ko, 2026-12-07). The backend still grants ADMIN every permission, so the screens (useSession().can) do not offer
 * these actions to an ADMIN account and point to the work orders instead.
 */
export const FIELD_WORK_PERMISSIONS: readonly Permission[] = [
  'WORK_ORDER_EXECUTE', 'RESTOCK_EXECUTE', 'INVENTORY_LOAD_DIRECT', 'INVENTORY_WRITE', 'MAINTENANCE_COMMAND_EXECUTE', 'INVENTORY_REMOVE_EXECUTE',
]
const rolesOf = (subject: Subject | readonly Role[]) => Array.isArray(subject) ? subject as readonly Role[] : (subject as Subject).roles
/** Whether this account only assigns field work (ADMIN) instead of doing it. */
export function assignsOnly(subject: Subject | readonly Role[]): boolean {
  return rolesOf(subject).includes('ADMIN')
}
/** What the screens offer: the granted permissions, without field work for an ADMIN. */
export function screenPermissions(subject: Subject | readonly Role[]): Set<Permission> {
  const granted = permissionsOf(subject)
  if (assignsOnly(subject)) for (const code of FIELD_WORK_PERMISSIONS) granted.delete(code)
  return granted
}
/** STAFF doing work orders on site: their home is "Việc của tôi". */
export function doesFieldWork(subject: Subject | readonly Role[]): boolean {
  return screenPermissions(subject).has('WORK_ORDER_EXECUTE')
}
