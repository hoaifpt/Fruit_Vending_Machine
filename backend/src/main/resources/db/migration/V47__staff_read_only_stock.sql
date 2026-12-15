-- Issue #136 (X4): Staff reads stock only; every stock change goes through work order tasks and restock loads.
DELETE FROM role_permissions
WHERE role_id = '10000000-0000-0000-0000-000000000002'
  AND permission_id = (SELECT id FROM permissions WHERE code = 'INVENTORY_WRITE');
