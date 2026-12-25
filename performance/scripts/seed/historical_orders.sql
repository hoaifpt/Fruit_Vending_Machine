-- Historical volume for list/filter queries (issue #47, perf database only; never a Flyway migration).
-- psql variable :orders = number of past orders (default seed: 100000). 90 % COMPLETED with a SUCCESS payment,
-- 10 % CANCELLED with an EXPIRED payment, created over the last 90 days on the PERF-#### machines and products.
\set ON_ERROR_STOP on
BEGIN;
CREATE TEMP TABLE hist ON COMMIT DROP AS
WITH m AS (SELECT array_agg(id ORDER BY code) AS ids FROM machines WHERE code LIKE 'PERF-0%'),
     p AS (SELECT array_agg(id ORDER BY sku) AS ids, array_agg(price ORDER BY sku) AS prices FROM products WHERE sku LIKE 'PERF-P%')
SELECT g,
       gen_random_uuid() AS order_id,
       m.ids[1 + g % array_length(m.ids, 1)] AS machine_id,
       p.ids[1 + g % array_length(p.ids, 1)] AS product_id,
       p.prices[1 + g % array_length(p.prices, 1)] AS price,
       date_trunc('second', now() - random() * interval '90 days') AS created,
       (g % 10 = 0) AS cancelled
FROM generate_series(1, :orders) g, m, p;

INSERT INTO orders (id, order_code, machine_id, status, subtotal, total_amount, created_at, paid_at, completed_at, cancelled_at)
SELECT order_id, 'ORD-HIST-' || lpad(g::text, 9, '0'), machine_id,
       CASE WHEN cancelled THEN 'CANCELLED' ELSE 'COMPLETED' END, price, price, created,
       CASE WHEN cancelled THEN NULL ELSE created + interval '40 seconds' END,
       CASE WHEN cancelled THEN NULL ELSE created + interval '55 seconds' END,
       CASE WHEN cancelled THEN created + interval '5 minutes' END
FROM hist;

INSERT INTO order_items (order_id, product_id, quantity, original_unit_price, unit_price, total_price, created_at)
SELECT order_id, product_id, 1, price, price, price, created FROM hist;

INSERT INTO payments (order_id, provider, transaction_id, payment_reference, amount, status, qr_code, created_at, paid_at, expired_at)
SELECT order_id, 'MOCK',
       CASE WHEN cancelled THEN NULL ELSE 'HIST-TXN-' || lpad(g::text, 9, '0') END,
       'HIST-' || lpad(g::text, 9, '0'), price,
       CASE WHEN cancelled THEN 'EXPIRED' ELSE 'SUCCESS' END, NULL, created + interval '5 seconds',
       CASE WHEN cancelled THEN NULL ELSE created + interval '40 seconds' END,
       CASE WHEN cancelled THEN created + interval '5 minutes' END
FROM hist;
COMMIT;
ANALYZE orders; ANALYZE order_items; ANALYZE payments;
SELECT 'historical orders inserted: ' || count(*) FROM orders WHERE order_code LIKE 'ORD-HIST-%';
