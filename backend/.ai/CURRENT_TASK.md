# Issue #80 — [DevOps/BE] Azure Blob Storage for media and migration of existing images

Source: https://github.com/hoaifpt/Fruit_Vending_Machine/issues/80
Branch: feature/80-azure-blob-media (from origin/dev)
Authorized: implementation, local verification, Azure SDK + Azurite image downloads. Commit/push only on request; no PR/merge.
Ticking verified GitHub checkboxes allowed. The user runs infra/azure/setup-storage.sh on Azure themselves (staging items stay open).

## Scope
V27 (media_files, products/machines.image_media_id, customer_report_photos.media_id + nullable data), media package (MediaStorage,
AzureBlobMediaStorage, InMemoryMediaStorage for tests, ImageProcessor, ExifReader, MediaService, MediaAudit, MediaCleanupJob,
ReportPhotoMigrationRunner), PUT/DELETE /products/{id}/image and /machines/{id}/image, thumbnailUrl in product / machine / kiosk
responses, report photos in the private container (302 to a signed URL), 503 MEDIA_STORAGE_UNAVAILABLE, Azurite in infra compose,
infra/azure/setup-storage.sh + README, docs/media-storage.md, api.yaml.

## Non-goals
Running the Azure script (user), frontend upload UI, Entra ID / managed identity, CDN, dropping customer_report_photos.data (later
migration after staging check), work order evidence upload.

## Status and verification
Done locally, not committed. `mvn clean verify`: see HANDOFF.md.
New tests: ImageProcessorTest, MediaIntegrationTest, AzuriteMediaStorageTest (Testcontainers Azurite 3.33.0, random account),
AzureBlobConfigTest. Adjusted: V27 counts, served operations, matrix NEW_OPERATIONS, path and field lists, CustomerReportIntegrationTest.

Decisions / notes:
- No connection string = startup failure except the test profile / surefire flag app.media.in-memory-for-tests (in-memory storage);
  the dev profile falls back to UseDevelopmentStorage=true (Azurite), also when .env has an empty value.
- media_files.purged_at added (beyond spec) so the cleanup job keeps the audit row.
- DELETE image removes only the uploaded image; the deprecated text imageUrl stays and shows again.
- Public report photos keep the 2 MB per-photo input limit; admin uploads 10 MB.
