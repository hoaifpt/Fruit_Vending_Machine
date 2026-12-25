-- Data volume actually present in the perf database (copied into the report).
SELECT 'machines (ACTIVE, PERF-*)' AS item, count(*) AS rows FROM machines WHERE code LIKE 'PERF-%' AND status = 'ACTIVE'
UNION ALL SELECT 'slots', count(*) FROM machine_slots s JOIN machines m ON m.id = s.machine_id WHERE m.code LIKE 'PERF-%'
UNION ALL SELECT 'products (ACTIVE)', count(*) FROM products WHERE sku LIKE 'PERF-P%' AND status = 'ACTIVE'
UNION ALL SELECT 'batches (unexpired)', count(*) FROM product_batches WHERE expires_at > now()
UNION ALL SELECT 'inventory items AVAILABLE', count(*) FROM inventory_items WHERE status = 'AVAILABLE'
UNION ALL SELECT 'kiosk credentials ACTIVE', count(*) FROM kiosk_credentials WHERE status = 'ACTIVE'
UNION ALL SELECT 'users', count(*) FROM users
UNION ALL SELECT 'orders (all)', count(*) FROM orders
UNION ALL SELECT 'payments (all)', count(*) FROM payments
UNION ALL SELECT 'sensor readings', count(*) FROM sensor_readings;
