-- Issue #89. Physical column operations (remove / empty / open and close the refill gate, manual removal, reconciliation) are Staff
-- work, done only under an IN_PROGRESS work order assigned to that Staff member. Admin plans and assigns but never operates a column.

-- 1. Manual removal of a bowl gets its own permission, Staff only.
INSERT INTO permissions (id, code, description) VALUES
    ('20000000-0000-0000-0000-000000000044', 'INVENTORY_REMOVE_EXECUTE',
     'Record a bowl taken out of a machine by hand (Staff executing an assigned work order)');
INSERT INTO role_permissions (role_id, permission_id) VALUES
    ('10000000-0000-0000-0000-000000000002', '20000000-0000-0000-0000-000000000044');

-- 2. Column commands become Staff only (STAFF keeps MAINTENANCE_COMMAND_EXECUTE; ADMIN keeps MACHINE_RESET and MAINTENANCE_COMMAND_READ).
DELETE FROM role_permissions
 WHERE role_id = '10000000-0000-0000-0000-000000000001'
   AND permission_id = (SELECT id FROM permissions WHERE code = 'MAINTENANCE_COMMAND_EXECUTE');

UPDATE permissions SET description = 'Send column commands (remove, empty, open/close refill gate) and reconcile them; Staff executing an assigned work order'
 WHERE code = 'MAINTENANCE_COMMAND_EXECUTE';
UPDATE permissions SET description = 'Legacy; removal requires INVENTORY_REMOVE_EXECUTE'
 WHERE code = 'INVENTORY_WRITE';
