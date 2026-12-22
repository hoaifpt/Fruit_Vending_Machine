-- Issue #124. Alerts, customer reports and the dashboard are the Administrator's coordination work; Staff removes bowls only through
-- work order tasks, never by hand through POST /inventory/{id}/remove. ADMIN keeps every permission (V34).
DELETE FROM role_permissions
WHERE role_id = '10000000-0000-0000-0000-000000000002'
  AND permission_id IN (SELECT id FROM permissions WHERE code IN (
      'ALERT_READ', 'ALERT_MANAGE', 'CUSTOMER_REPORT_READ', 'DASHBOARD_READ', 'INVENTORY_REMOVE_EXECUTE'));
UPDATE permissions SET description = 'Record a bowl taken out by hand (Admin, stock correction)' WHERE code = 'INVENTORY_REMOVE_EXECUTE';
