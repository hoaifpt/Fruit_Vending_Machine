-- Issue #114. Two report forms with their own types, encrypted bank details for refunds, and batches taken off sale by an Admin.

-- 1. Types. PRODUCT_QUALITY is replaced by SPOILED_FRUIT.
ALTER TABLE customer_reports DROP CONSTRAINT ck_customer_reports_type;
UPDATE customer_reports SET type = 'SPOILED_FRUIT' WHERE type = 'PRODUCT_QUALITY';
ALTER TABLE customer_reports ADD CONSTRAINT ck_customer_reports_type CHECK (type IN (
    'PAID_NOT_RECEIVED', 'WRONG_ITEM', 'SPOILED_FRUIT', 'MACHINE_FAULT', 'SCREEN_FAULT', 'OTHER'));

-- 2. The form a report came through; NULL for reports from before this version, which have no bank details. (A NOT VALID check on the type
-- would still reject every later change of those rows, e.g. resolving them.)
ALTER TABLE customer_reports
    ADD COLUMN form VARCHAR(8),
    ADD COLUMN slot_id UUID REFERENCES machine_slots(id) ON DELETE RESTRICT,   -- column the sold bowl came from
    ADD COLUMN bank_name VARCHAR(100),
    ADD COLUMN bank_account_number_enc VARCHAR(255),   -- AES-256-GCM, "v1:<iv>:<ciphertext>" in base64
    ADD COLUMN bank_account_last4 VARCHAR(4),
    ADD COLUMN bank_account_holder_enc VARCHAR(512),   -- 100 characters may be 300 bytes before encryption
    ADD COLUMN bank_purged_at TIMESTAMPTZ,
    ADD CONSTRAINT ck_customer_reports_form CHECK (
        form IS NULL
        OR (form = 'ORDER' AND order_id IS NOT NULL AND type IN ('PAID_NOT_RECEIVED', 'WRONG_ITEM', 'SPOILED_FRUIT'))
        OR (form = 'MACHINE' AND type IN ('MACHINE_FAULT', 'SCREEN_FAULT', 'OTHER'))),
    ADD CONSTRAINT ck_customer_reports_refund_contact CHECK (
        form IS DISTINCT FROM 'ORDER'
        OR (contact_name IS NOT NULL AND contact_phone IS NOT NULL
            AND (bank_purged_at IS NOT NULL
                 OR (bank_name IS NOT NULL AND bank_account_number_enc IS NOT NULL AND bank_account_last4 IS NOT NULL AND bank_account_holder_enc IS NOT NULL)))),
    ADD CONSTRAINT ck_customer_reports_bank_purged CHECK (
        bank_purged_at IS NULL
        OR (bank_name IS NULL AND bank_account_number_enc IS NULL AND bank_account_last4 IS NULL AND bank_account_holder_enc IS NULL));
CREATE INDEX ix_customer_reports_batch_time ON customer_reports (batch_id, created_at) WHERE batch_id IS NOT NULL;
CREATE INDEX ix_customer_reports_slot ON customer_reports (slot_id) WHERE slot_id IS NOT NULL;
CREATE INDEX ix_customer_reports_bank ON customer_reports (resolved_at) WHERE bank_name IS NOT NULL;

-- 3. A batch taken off sale.
ALTER TABLE product_batches
    ADD COLUMN sale_blocked BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN sale_blocked_at TIMESTAMPTZ,
    ADD COLUMN sale_blocked_by UUID REFERENCES users(id) ON DELETE RESTRICT,
    ADD COLUMN sale_block_reason VARCHAR(500),
    ADD CONSTRAINT ck_product_batches_sale_block CHECK (
        sale_blocked = (sale_blocked_at IS NOT NULL) AND sale_blocked = (sale_block_reason IS NOT NULL) AND (sale_blocked OR sale_blocked_by IS NULL));
CREATE INDEX ix_product_batches_sale_blocked_by ON product_batches (sale_blocked_by) WHERE sale_blocked_by IS NOT NULL;

-- 4. Refund reasons of the two new complaint types; PRODUCT_QUALITY stays for recorded refunds.
ALTER TABLE payments DROP CONSTRAINT ck_payments_refund_reason;
ALTER TABLE payments ADD CONSTRAINT ck_payments_refund_reason CHECK (refund_reason IS NULL OR refund_reason IN (
    'DISPENSE_FAILED', 'LATE_PAYMENT', 'DUPLICATE_PAYMENT', 'PRODUCT_QUALITY', 'WRONG_ITEM', 'SPOILED_FRUIT', 'OTHER'));
