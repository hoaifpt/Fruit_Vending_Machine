-- Issue #122. Batches are created by the Administrator when goods are received; Staff only picks existing batches while loading.
-- ADMIN keeps every permission (V34). Permissions are read per request, so signed-in Staff lose it without signing in again.
DELETE FROM role_permissions
WHERE role_id = '10000000-0000-0000-0000-000000000002'
  AND permission_id = (SELECT id FROM permissions WHERE code = 'BATCH_CREATE');

UPDATE permissions SET description = 'Create product batches (Admin)' WHERE code = 'BATCH_CREATE';
