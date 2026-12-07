# Issue #89 — [BE] Restrict Physical Column Operations to Staff with an Assigned Work Order

Source: https://github.com/hoaifpt/Fruit_Vending_Machine/issues/89
Branch: feature/89-staff-column-operations (from origin/dev 013b9a8)
Authorized: implementation and local verification. Commit/push only on request; no PR/merge. Ticking verified GitHub checkboxes allowed.

## Scope
V30 (INVENTORY_REMOVE_EXECUTE → STAFF; MAINTENANCE_COMMAND_EXECUTE revoked from ADMIN; descriptions), ColumnOperationGuard
(workorder/service), maintenance command create (workOrderId required for the four column operations) and reconcile (assignee of the
command's work order while IN_PROGRESS / PENDING_REVIEW; legacy or DONE/CANCELLED work order: any holder), manual removal
`POST /api/v1/inventory/{id}/remove` body { workOrderId, reason } (AVAILABLE / EXPIRED / DISPENSE_FAILED, history reference = work order),
RolePermissionService rejects the two permissions for ADMIN (400 ADMIN_CANNOT_OPERATE_MACHINE), WorkOrderResponse.canOperateMachine,
SecurityConfig, Swagger, api.yaml, docs.

## Non-goals
Per-work-order removal tasks / slot scoping / assignment restrictions (next work order issue), command behaviour, frontend.

## Status and verification
Done locally, not committed. See HANDOFF.md for the test result.
New: WorkOrderFixtures (test support), column-guard tests in MaintenanceCommandIntegrationTest and InventoryManagementIntegrationTest.
Adjusted: migration counts (30), permission catalog (44; ADMIN 42, STAFF 19), SeededAuthorities, authorization matrix (STAFF_ONLY_OPERATIONS),
inventory removal tests (Staff + work order), core flow / kiosk catalog / order race removal.

Notes:
- Breaking API: Admin loses column buttons; Staff needs an IN_PROGRESS work order assigned to them. Notify the frontend owner.
- A file rename by the editor (report/repository/SalesReportQueries.java → zSalesReportQueries.java) was undone on request; not part of #89.
- User WIP on dev (api-contract/mqtt-contract.md 1.8.1) is stashed: `git stash list` "user WIP: mqtt-contract 1.8.1".
