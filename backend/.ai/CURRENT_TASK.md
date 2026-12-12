# Issue #104 — [BE] Admin Holds Every Staff Permission, Fixed Role Permissions

Source: https://github.com/hoaifpt/Fruit_Vending_Machine/issues/104
Branch: feature/104-admin-all-permissions (from origin/dev c5e0883), git worktree ../backend-104.
Authorized: implementation and local verification. Commit/push only on request; no PR/merge; no issue comments. Ticking verified
GitHub checkboxes allowed.

## Scope delivered
- V34__admin_all_permissions.sql: ADMIN = every permission; STAFF never holds WORK_ORDER_REVIEW / PERMISSION_MANAGE; descriptions.
- Removed: RoleController, PermissionController, RolePermissionService, their DTOs, PermissionRepository, RolePermissionRepository, unused
  RoleRepository queries, Permissions.ADMIN_FORBIDDEN / ADMIN_REQUIRED / HAS_PERMISSION_MANAGE, the /roles and /permissions URL rule.
- GET /api/v1/auth/me (CurrentUserResponse), any signed-in user, read from the database, no-store.
- ColumnOperationGuard.mayOperate: assignee or WORK_ORDER_MANAGE; used by commands, manual removal and reconcile. Task scope unchanged.
- Swagger descriptions, api-contract/api.yaml, .ai/PROJECT.md, .ai/DATABASE.md §37, .ai/ARCHITECTURE.md §23.

## Decisions / deviations
- Marking a task done / skipped / reopened stays assignee only (the issue changes the column operations, not this rule of #93).
- docs/permission-authorization.md, admin-staff-authorization.md, maintenance-commands.md and work-orders.md named by the issue were deleted
  from dev (741f820, 8c347f0), so the rules are documented in .ai/ and Swagger only.

## Non-goals
Self-assign in one click, frontend changes (permissions.ts, routes.ts, roles page, useSession).

## Status and verification
See HANDOFF.md.
