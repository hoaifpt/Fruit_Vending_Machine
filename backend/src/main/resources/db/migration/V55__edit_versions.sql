-- Issue #166: version check on edits.
-- Products, batches and customer reports: JPA @Version (every change bumps it, system changes included).
ALTER TABLE products         ADD COLUMN version BIGINT NOT NULL DEFAULT 0;
ALTER TABLE product_batches  ADD COLUMN version BIGINT NOT NULL DEFAULT 0;
ALTER TABLE customer_reports ADD COLUMN version BIGINT NOT NULL DEFAULT 0;
-- Machines and slots: an edit version, bumped only by edits through the API (presence, gates, heads and firmware writes never touch it).
ALTER TABLE machines      ADD COLUMN edit_version BIGINT NOT NULL DEFAULT 0;
ALTER TABLE machine_slots ADD COLUMN edit_version BIGINT NOT NULL DEFAULT 0;
