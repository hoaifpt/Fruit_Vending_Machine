-- Issue #104: ADMIN is a superset of STAFF and role permissions are fixed by migrations (no editing endpoint any more).
-- Rule for later migrations: every new permission is granted to ADMIN in the same migration.

-- ADMIN: every permission (idempotent; covers the two revoked by V30 and any removed through the former editing endpoint).
INSERT INTO role_permissions (role_id, permission_id)
SELECT '10000000-0000-0000-0000-000000000001', p.id
FROM permissions p
WHERE NOT EXISTS (SELECT 1 FROM role_permissions rp
                  WHERE rp.role_id = '10000000-0000-0000-0000-000000000001' AND rp.permission_id = p.id);

-- STAFF: the field set of the earlier seeds, never the management codes.
DELETE FROM role_permissions
WHERE role_id = '10000000-0000-0000-0000-000000000002'
  AND permission_id IN (SELECT id FROM permissions WHERE code IN ('WORK_ORDER_REVIEW', 'PERMISSION_MANAGE'));

UPDATE permissions SET description = 'Send column commands and reconcile them under an IN_PROGRESS work order (Staff and Admin)'
WHERE code = 'MAINTENANCE_COMMAND_EXECUTE';
UPDATE permissions SET description = 'Record a bowl taken out by hand under an IN_PROGRESS work order (Staff and Admin)'
WHERE code = 'INVENTORY_REMOVE_EXECUTE';
UPDATE permissions SET description = 'Unused since V34'
WHERE code = 'PERMISSION_MANAGE';
