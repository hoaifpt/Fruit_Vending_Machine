-- Issue #113. Every order has its own public report link, valid 7 days from the order; one open report per order, later submissions are
-- follow-ups of it.

ALTER TABLE orders ADD COLUMN report_token VARCHAR(32);
-- Orders older than 7 days stay without a token (their link would have expired). 32 hexadecimal characters from gen_random_uuid, as in
-- V24 (pgcrypto is not required); the application writes 22 base64url characters.
UPDATE orders SET report_token = replace(gen_random_uuid()::text, '-', '') WHERE created_at > now() - INTERVAL '7 days';
ALTER TABLE orders
    ADD CONSTRAINT uq_orders_report_token UNIQUE (report_token),
    ADD CONSTRAINT ck_orders_report_token CHECK (report_token IS NULL OR report_token ~ '^[A-Za-z0-9_-]{22,32}$');

ALTER TABLE customer_reports
    ADD COLUMN parent_report_id UUID REFERENCES customer_reports(id) ON DELETE RESTRICT,
    ADD CONSTRAINT ck_customer_reports_parent CHECK (parent_report_id IS NULL OR (parent_report_id <> id AND order_id IS NOT NULL));
CREATE INDEX ix_customer_reports_parent ON customer_reports (parent_report_id, created_at) WHERE parent_report_id IS NOT NULL;

-- Until now an order could have several open reports: the later ones become follow-ups of the oldest, or the index below could not be built.
UPDATE customer_reports r SET parent_report_id = first.id
FROM (SELECT DISTINCT ON (order_id) order_id, id FROM customer_reports
      WHERE order_id IS NOT NULL AND status IN ('NEW', 'IN_REVIEW') ORDER BY order_id, created_at, id) first
WHERE r.order_id = first.order_id AND r.id <> first.id AND r.status IN ('NEW', 'IN_REVIEW');

CREATE UNIQUE INDEX uq_customer_reports_open_order ON customer_reports (order_id)
    WHERE order_id IS NOT NULL AND parent_report_id IS NULL AND status IN ('NEW', 'IN_REVIEW');
