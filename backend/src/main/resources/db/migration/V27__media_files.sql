-- Issue #80: images live in Azure Blob Storage (catalog = public, private = signed URLs); this table is the index of every
-- stored image. Rows are never deleted: soft delete (deleted_at) first, the cleanup job removes the blobs later (purged_at).
CREATE TABLE media_files (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    kind VARCHAR(32) NOT NULL,
    container VARCHAR(16) NOT NULL,
    blob_name VARCHAR(512) NOT NULL,
    content_type VARCHAR(16) NOT NULL,
    size_bytes INTEGER NOT NULL,
    width INTEGER NOT NULL,
    height INTEGER NOT NULL,
    sha256 VARCHAR(64) NOT NULL,
    thumbnail_blob_name VARCHAR(512),
    captured_at TIMESTAMPTZ,                      -- from EXIF before stripping; informational only
    uploaded_by UUID REFERENCES users(id) ON DELETE RESTRICT,   -- NULL = public customer or system
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted_at TIMESTAMPTZ,
    purged_at TIMESTAMPTZ,                        -- blobs removed by the cleanup job; the row stays for audit
    CONSTRAINT uq_media_files_blob UNIQUE (container, blob_name),
    CONSTRAINT ck_media_files_kind CHECK (kind IN (
        'PRODUCT_IMAGE', 'MACHINE_IMAGE', 'CUSTOMER_REPORT_PHOTO', 'WORK_ORDER_EVIDENCE')),
    CONSTRAINT ck_media_files_container CHECK (container IN ('catalog', 'private')),
    CONSTRAINT ck_media_files_container_kind CHECK (
        (kind IN ('PRODUCT_IMAGE', 'MACHINE_IMAGE')) = (container = 'catalog')),
    CONSTRAINT ck_media_files_type CHECK (content_type IN ('image/jpeg', 'image/png')),
    CONSTRAINT ck_media_files_size CHECK (size_bytes BETWEEN 1 AND 5242880),
    CONSTRAINT ck_media_files_dims CHECK (width BETWEEN 1 AND 4000 AND height BETWEEN 1 AND 4000),
    CONSTRAINT ck_media_files_sha CHECK (sha256 ~ '^[0-9a-f]{64}$'),
    CONSTRAINT ck_media_files_blob_name CHECK (btrim(blob_name) <> ''),
    CONSTRAINT ck_media_files_purged CHECK (purged_at IS NULL OR deleted_at IS NOT NULL)
);
CREATE INDEX ix_media_files_sha256 ON media_files (sha256);
CREATE INDEX ix_media_files_purge ON media_files (deleted_at) WHERE deleted_at IS NOT NULL AND purged_at IS NULL;

ALTER TABLE products ADD COLUMN image_media_id UUID REFERENCES media_files(id) ON DELETE RESTRICT;
ALTER TABLE machines ADD COLUMN image_media_id UUID REFERENCES media_files(id) ON DELETE RESTRICT;

-- New photos are blobs (data NULL); rows of V24 keep their bytes until ReportPhotoMigrationRunner moves them.
ALTER TABLE customer_report_photos
    ADD COLUMN media_id UUID REFERENCES media_files(id) ON DELETE RESTRICT,
    ALTER COLUMN data DROP NOT NULL,
    ADD CONSTRAINT ck_customer_report_photos_storage CHECK (data IS NOT NULL OR media_id IS NOT NULL);
-- size_bytes mirrors the stored image, which may now be a re-encoded PNG up to the media limit.
ALTER TABLE customer_report_photos DROP CONSTRAINT ck_customer_report_photos_size;
ALTER TABLE customer_report_photos ADD CONSTRAINT ck_customer_report_photos_size CHECK (size_bytes BETWEEN 1 AND 5242880);
CREATE UNIQUE INDEX uq_customer_report_photos_media ON customer_report_photos (media_id) WHERE media_id IS NOT NULL;
