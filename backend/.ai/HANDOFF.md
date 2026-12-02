# Chat handoff - Issue #80, 2026-12-02

Repository C:/Users/north/Documents/School/9/FruitMachine/backend, Spring module backend/.
Issue https://github.com/hoaifpt/Fruit_Vending_Machine/issues/80, Azure Blob Storage for media.
Branch feature/80-azure-blob-media from origin/dev.
Git delivery: see the final report; do not assume commit/push/PR/merge happened.

Delivered: V27, media package (storage, pipeline, cleanup job, report photo migration runner), product / machine image endpoints,
kiosk + catalog thumbnailUrl, report photos via signed URL, GlobalExceptionHandler 503, Azure SDK (BOM 1.2.28, OkHttp, no Netty),
Azurite in infra/docker-compose.yml (local-only on staging), infra/azure/setup-storage.sh + README, docs/media-storage.md and related docs,
.env.example, compose.yaml env, AGENTS.md (never log connection string / keys / SAS URLs), api.yaml.

Verification: `mvn clean verify` 912 tests, 0 failures, BUILD SUCCESS (Docker Desktop must be running; pulls Azurite 3.33.0).
Environment: JAVA_HOME=C:/Program Files/Java/jdk-21.0.10, use `mvn` (no wrapper), always `mvn clean ...`.
Deploy note: run infra/azure/setup-storage.sh, set AZURE_STORAGE_CONNECTION_STRING and MEDIA_PUBLIC_BASE_URL on staging BEFORE deploying
(backend will not start without them); then MEDIA_MIGRATE_REPORT_PHOTOS=true once and restart.
