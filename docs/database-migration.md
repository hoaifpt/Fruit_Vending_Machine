# Database migration — Fruit Machine

Phạm vi: PostgreSQL 18, Flyway SQL, seed development và kiểm chứng database.
Entity JPA và bootstrap Spring Boot đã được bổ sung trong bước tiếp theo:
[jpa-entities.md](jpa-entities.md). Chưa triển khai repository, service, controller, auth, MQTT
hay payment integration. Các SQL migration trong tài liệu này giữ nguyên.
Root repository chứa thư mục `backend/`; resource thực tế là
`backend/src/main/resources/db/migration/`.

## 1. Phân tích và quyết định thiết kế

1. Một `inventory_items` là đúng một tô, thuộc một batch. Bỏ `machine_id` khỏi bảng này:
   máy được suy ra qua `slot_id → machine_slots.machine_id`. `slot_id` NULL trước khi nạp;
   AVAILABLE trong kho chưa đồng nghĩa với hàng có thể bán tại máy. Khi bán/loại bỏ giữ
   slot cuối để truy vết. Không dùng quantity trên slot làm tồn kho.
2. `order_items.quantity` có thể lớn hơn 1, nên không đặt một `inventory_item_id` ở đây.
   `order_item_allocations` liên kết từng tô với dòng đơn, có RESERVED / DISPENSED / RELEASED.
   Partial UNIQUE ngăn cấp phát đồng thời và tái bán tô đã nhả. Hủy đặt trước chuyển RELEASED,
   lưu thời điểm; lần đặt tiếp theo tạo dòng mới. Số dòng phân bổ, đúng sản phẩm và đúng máy
   là quy tắc cross-table của service.
3. `dispense_commands` giữ các khóa yêu cầu của prompt. Composite FK kiểm tra order–machine,
   slot–machine và inventory–slot. Các UNIQUE `(id, machine_id)` và `(id, slot_id)` là đích
   cần thiết cho FK; không tạo index lặp lại. Service phải kiểm tra command khớp allocation
   đang hoạt động của chính order đó.
4. `inventory_transactions.machine_id/slot_id` là snapshot vị trí tại sự kiện. Composite FK
   MATCH FULL bảo đảm cả hai NULL hoặc slot thuộc máy đó. LOAD / RESERVE / SALE phải có vị trí.
   `reference_id` là tham chiếu đa hình nên không FK; service quy định reference theo type
   (ví dụ SALE → order).
5. `unit_price` và `total_price` lưu giá chốt, không đọc giá hiện tại của sản phẩm.
   CHECK `total_price = quantity * unit_price`; tổng dòng và tổng order do service bảo đảm.
   Tiền dùng NUMERIC(12,2), không âm; upper bound loại cả NaN. Thiết kế hiện dùng một tiền tệ
   VND toàn hệ thống; bổ sung currency bằng migration nếu cần nhiều tiền tệ.
6. Payment có nhiều attempts trên cùng order; không UNIQUE(order_id). Transaction ID chỉ
   UNIQUE theo `(provider, transaction_id)` khi không NULL. Đây phải là mã giao dịch tài chính
   riêng của provider, không phải mã order/request có thể dùng lại. `payment_reference`
   không UNIQUE vì semantics chưa có hợp đồng provider xác định. Không giới hạn một SUCCESS:
   hai attempts có thể thực sự cùng thu tiền; service phải ghi nhận cả hai và đối soát/hoàn tiền,
   không bỏ mất giao dịch thứ hai.
7. Provider và machine event type là vocabulary mở. Status/type đã quy định dùng VARCHAR + CHECK,
   không dùng PostgreSQL ENUM. Thay đổi vocabulary đóng bằng migration mới.
8. Webhook giữ `raw_payload` JSONB nullable và thêm `raw_body` TEXT NOT NULL để lưu nguyên văn
   dữ liệu nhận được, kể cả JSON/chữ ký lỗi. JSONB không giữ byte gốc để kiểm chữ ký.
   `order_code` không FK để lưu callback cho order chưa biết; signature TEXT không cắt dữ liệu dài.
   Không UNIQUE webhook: giữ mọi callback để audit; xử lý idempotent ở service.
9. FK nghiệp vụ dùng ON DELETE RESTRICT để giữ lịch sử. Cascade duy nhất là users → user_roles
   (membership). Roles có thể mở rộng; ADMIN và STAFF được seed cố định trong V8, không account.
10. Inventory history có một statement trigger nhỏ chặn UPDATE / DELETE / TRUNCATE: lý do cụ thể
    là bảo đảm yêu cầu append-only. Sửa sai bằng ADJUSTMENT mới. Không có workflow trigger,
    trigger kiểm hết hạn, tính tồn kho hay tự cập nhật timestamp. Owner/superuser vẫn có thể
    tắt trigger; runtime role cần chỉ được INSERT/SELECT history và không sở hữu schema.
11. Sensor dùng BIGINT GENERATED ALWAYS AS IDENTITY; recorded_at là event time, không thêm
    created_at. B-tree `(machine_id, recorded_at DESC)` cho latest/range per-machine;
    BRIN(recorded_at) cho khoảng thời gian toàn hệ thống khi ingest gần thứ tự thời gian.
    Chưa partition trước khi có lưu lượng/retention thực tế; heavy backfill giảm lợi ích BRIN.
12. Nullable: batch creator, alert resolver, actor audit/history cho tác vụ hệ thống, vị trí hàng
    chưa nạp và snapshot history ngoài máy. Các quan hệ bắt buộc còn lại dùng NOT NULL.
    Miền môi trường là -100..100 °C và 0..100 %RH, min ≤ max; cần migration nếu thiết bị vượt miền.

Không dùng CHECK dựa trên `now()` để bảo đảm hết hạn: CHECK chỉ chạy khi ghi, không tự đánh giá
lại khi đồng hồ trôi, và expires_at nằm ở batch. Service kiểm hết hạn khi reserve, xác nhận
payment và trước gửi command, trong transaction với row lock. Schema hỗ trợ truy vấn chính xác
bằng expires_at, nhưng **không tự chặn SQL trực tiếp bán hàng hết hạn**. Đây là ranh giới chủ ý
theo yêu cầu không xây workflow trigger.

## 2. ERD cuối cùng

ERD vật lý theo đúng các migration V1–V33 hiện có (39 bảng nghiệp vụ, đủ mọi cột). Ký hiệu
Crow's Foot: `||` đúng một, `|o` không hoặc một (FK nullable), `o{` không hoặc nhiều.
`dispense_commands.machine_id` và `inventory_transactions.machine_id` không có FK trực tiếp tới
`machines`: máy được kiểm qua composite FK tới `orders (id, machine_id)` và
`machine_slots (id, machine_id)`.

```mermaid
erDiagram
    users {
        uuid id PK
        varchar email UK "lower-case"
        varchar password_hash "BCrypt"
        varchar full_name
        varchar phone "nullable"
        varchar status "ACTIVE, INACTIVE, LOCKED"
        timestamptz created_at
        timestamptz updated_at
    }
    roles {
        uuid id PK
        varchar name UK "ADMIN, STAFF"
        varchar description "nullable"
        timestamptz created_at
    }
    user_roles {
        uuid user_id PK, FK
        uuid role_id PK, FK
    }
    permissions {
        uuid id PK
        varchar code UK "CHECK ^[A-Z][A-Z0-9_]{2,63}$"
        varchar description
        timestamptz created_at
    }
    role_permissions {
        uuid role_id PK, FK "CASCADE"
        uuid permission_id PK, FK "RESTRICT"
    }
    machines {
        uuid id PK
        varchar code UK
        varchar report_token UK "public report QR token (V24)"
        varchar name
        varchar location "nullable"
        varchar status "ACTIVE, INACTIVE, MAINTENANCE"
        numeric temperature_min "default 2"
        numeric temperature_max "default 8"
        timestamptz last_seen_at "nullable"
        timestamptz last_heartbeat_at "nullable (V15)"
        timestamptz last_offline_at "nullable (V15)"
        varchar firmware_version "nullable, not blank (V15)"
        bigint uptime_seconds "nullable, >= 0 (V15)"
        smallint wifi_rssi "nullable, -127..0 (V15)"
        bigint free_heap_bytes "nullable, >= 0 (V15)"
        uuid image_media_id FK "nullable, catalog image (V27)"
        timestamptz created_at
        timestamptz updated_at
    }
    machine_slots {
        uuid id PK "UK (id, machine_id)"
        uuid machine_id FK "UK (machine, slot_code)"
        varchar slot_code "A, B (V14)"
        int capacity "> 0"
        varchar status "ACTIVE, INACTIVE, ERROR"
        boolean refill_gate_open "V19"
        boolean column_open "V31, both gates open"
        timestamptz column_opened_at "V31, set iff column_open"
        timestamptz column_open_reminded_at "V31, nullable, only while open"
        timestamptz created_at
        timestamptz updated_at
    }
    kiosk_credentials {
        uuid id PK
        uuid machine_id FK "1 ACTIVE per machine"
        varchar key_prefix UK "12 chars"
        varchar secret_hash "SHA-256 hex"
        varchar status "ACTIVE, REVOKED"
        uuid created_by FK "nullable"
        timestamptz created_at
        uuid revoked_by FK "nullable"
        timestamptz revoked_at "nullable"
        varchar issued_via "ADMIN, PAIRING (V26)"
        varchar device_label "nullable (V26)"
        timestamptz last_used_at "nullable, throttled (V26)"
    }
    products {
        uuid id PK
        varchar sku UK
        varchar name
        text description "nullable"
        numeric price "numeric(12,2)"
        varchar image_url "nullable, legacy text URL (deprecated V27)"
        uuid image_media_id FK "nullable, uploaded image (V27)"
        varchar status "ACTIVE, INACTIVE"
        timestamptz created_at
        timestamptz updated_at
    }
    product_batches {
        uuid id PK
        varchar batch_code UK
        uuid product_id FK
        timestamptz manufactured_at
        timestamptz expires_at "> manufactured_at"
        int quantity "> 0"
        uuid created_by FK "nullable"
        timestamptz created_at
    }
    inventory_items {
        uuid id PK "UK (id, slot_id)"
        uuid batch_id FK
        uuid slot_id FK "nullable"
        varchar status "enum E3"
        timestamptz loaded_at "nullable"
        timestamptz reserved_at "nullable"
        timestamptz sold_at "nullable"
        timestamptz removed_at "nullable"
        timestamptz created_at
        timestamptz updated_at
    }
    inventory_transactions {
        uuid id PK
        uuid inventory_item_id FK
        uuid machine_id FK "null; FK (slot, machine)"
        uuid slot_id FK "nullable"
        varchar type "enum E4"
        uuid reference_id "nullable, no FK"
        uuid performed_by FK "nullable"
        varchar reason "nullable"
        varchar status_before "nullable"
        varchar status_after "nullable"
        timestamptz created_at "append-only"
    }
    sensor_readings {
        bigint id PK "identity"
        uuid machine_id FK
        numeric temperature "NOT NULL (V29)"
        timestamptz recorded_at
    }
    alerts {
        uuid id PK
        uuid machine_id FK
        varchar type "enum E5"
        varchar severity "INFO, WARNING, CRITICAL"
        varchar title
        text message "nullable"
        varchar status "OPEN, ACKNOWLEDGED, RESOLVED"
        timestamptz triggered_at
        timestamptz resolved_at "nullable"
        uuid resolved_by FK "nullable"
        uuid slot_id FK "nullable, (slot_id, machine_id) (V17)"
        varchar error_code "nullable (V17)"
        varchar dedupe_key "one unresolved per key (V17)"
        timestamptz acknowledged_at "nullable (V17)"
        uuid acknowledged_by FK "nullable (V17)"
        varchar resolution_note "nullable (V17)"
        timestamptz created_at
        timestamptz updated_at
    }
    orders {
        uuid id PK "UK (id, machine_id)"
        varchar order_code UK
        uuid machine_id FK
        varchar status "enum E1"
        numeric subtotal "sum of original prices"
        numeric discount_amount "subtotal - total_amount (V18)"
        numeric total_amount "amount charged"
        timestamptz expires_at "nullable (V11)"
        timestamptz created_at
        timestamptz paid_at "nullable"
        timestamptz completed_at "nullable"
        timestamptz cancelled_at "nullable"
        timestamptz refunded_at "nullable; set iff REFUNDED (V23)"
    }
    order_items {
        uuid id PK
        uuid order_id FK
        uuid product_id FK
        int quantity "> 0"
        numeric original_unit_price "product price at reservation (V18)"
        numeric unit_price "price charged"
        numeric total_price "quantity x unit_price"
        smallint discount_percent "0..90 (V18)"
        varchar discount_reason "NONE, NEAR_EXPIRY (V18)"
        timestamptz created_at
    }
    kiosk_pairing_codes {
        uuid id PK "V26"
        uuid machine_id FK
        varchar code_hash UK "HMAC-SHA256 hex, never the code"
        timestamptz expires_at "> created_at"
        uuid created_by FK
        timestamptz created_at
        timestamptz used_at "nullable; set iff used_credential_id"
        uuid used_credential_id FK "nullable"
        timestamptz cancelled_at "nullable; not with used_at"
        uuid cancelled_by FK "nullable"
    }
    customer_reports {
        uuid id PK "V24"
        varchar code UK "RPT-yyyyMMdd-XXXX"
        uuid machine_id FK
        varchar type "PAID_NOT_RECEIVED, PRODUCT_QUALITY, MACHINE_FAULT, OTHER"
        varchar description "nullable; required except PAID_NOT_RECEIVED"
        varchar order_code_input "nullable; required for PAID_NOT_RECEIVED"
        uuid order_id FK "nullable (verified order)"
        uuid batch_id FK "nullable (PRODUCT_QUALITY)"
        varchar verdict "7 values"
        varchar contact_name "nullable, personal data"
        varchar contact_phone "nullable, personal data"
        varchar contact_email "nullable, personal data"
        varchar status "NEW, IN_REVIEW, RESOLVED, REJECTED"
        uuid work_order_id FK "nullable"
        varchar resolution "nullable; set iff RESOLVED/REJECTED"
        varchar resolution_note "nullable"
        uuid resolved_by FK "nullable"
        timestamptz resolved_at "nullable"
        varchar source_ip_hash "HMAC-SHA256, never the raw IP"
        timestamptz created_at
        timestamptz updated_at
    }
    customer_report_photos {
        uuid id PK "V24"
        uuid report_id FK "ON DELETE CASCADE"
        varchar content_type "image/jpeg, image/png"
        int size_bytes "1..2097152"
        bytea data "nullable since V27; legacy rows until moved"
        uuid media_id FK "nullable, UNIQUE, private blob (V27)"
        timestamptz created_at
    }
    media_files {
        uuid id PK "V27, chosen before upload"
        varchar kind "PRODUCT_IMAGE, MACHINE_IMAGE, CUSTOMER_REPORT_PHOTO, WORK_ORDER_EVIDENCE"
        varchar container "catalog (product, machine), private (others)"
        varchar blob_name "UNIQUE with container, immutable"
        varchar content_type "image/jpeg, image/png"
        int size_bytes "1..5242880"
        int width "1..4000"
        int height "1..4000"
        varchar sha256 "hex 64 of the stored bytes"
        varchar thumbnail_blob_name "nullable"
        timestamptz captured_at "nullable, EXIF DateTimeOriginal"
        uuid uploaded_by FK "nullable = public customer / system"
        timestamptz created_at
        timestamptz deleted_at "nullable, soft delete"
        timestamptz purged_at "nullable, blobs removed (needs deleted_at)"
    }
    maintenance_plans {
        uuid id PK "V22"
        uuid machine_id FK
        varchar title
        varchar instructions "nullable"
        int interval_days "1..365"
        int lead_days "0..30, < interval_days"
        time due_time "local time, default 17:00"
        varchar priority "LOW, NORMAL, HIGH, URGENT"
        uuid default_assignee_id FK "nullable"
        date next_due_date "business-zone date"
        boolean active
        timestamptz last_completed_at "nullable"
        varchar last_generation_note "nullable, V33: GENERATED, MACHINE_INACTIVE, PLAN_HAS_OPEN_WORK_ORDER, OCCURRENCE_ALREADY_GENERATED, ASSIGNEE_NOT_VALID"
        timestamptz last_generation_at "nullable, V33, with the note"
        date last_generation_for "nullable, V33, occurrence of the note"
        uuid created_by FK
        bigint version
        timestamptz created_at
        timestamptz updated_at
    }
    restock_lines {
        uuid id PK "V21"
        uuid work_order_id FK
        uuid machine_id "with slot_id: FK to machine_slots"
        uuid slot_id FK
        uuid product_id FK
        int planned_quantity "0..1000"
        int loaded_quantity "0..1000, = LOAD rows of the line"
        varchar variance_reason "nullable"
        timestamptz created_at
        timestamptz updated_at
    }
    work_orders {
        uuid id PK "V20"
        varchar code UK "WO-yyyyMMdd-XXXX"
        varchar type "RESTOCK, MAINTENANCE, INCIDENT"
        varchar source "MANUAL, ALERT, SCHEDULE, CUSTOMER_REPORT"
        uuid machine_id FK
        varchar title
        varchar description "nullable"
        varchar priority "LOW, NORMAL, HIGH, URGENT"
        varchar status "OPEN, ASSIGNED, IN_PROGRESS, PENDING_REVIEW (V28), DONE, CANCELLED"
        uuid assignee_id FK "nullable"
        timestamptz due_at "nullable"
        uuid created_by FK "nullable = system"
        timestamptz started_at "nullable"
        timestamptz completed_at "nullable"
        uuid completed_by FK "nullable"
        varchar result_note "nullable; required for DONE"
        timestamptz cancelled_at "nullable"
        uuid cancelled_by FK "nullable"
        varchar cancel_reason "nullable; required for CANCELLED"
        timestamptz overdue_notified_at "nullable"
        uuid maintenance_plan_id FK "nullable (V22)"
        date scheduled_for "nullable (V22)"
        timestamptz submitted_at "nullable (V28)"
        uuid submitted_by FK "nullable (V28)"
        timestamptz reviewed_at "nullable (V28)"
        uuid reviewed_by FK "nullable (V28)"
        varchar review_note "nullable (V28)"
        int rejection_count "V28, >= 0"
        timestamptz review_reminded_at "nullable (V28)"
        boolean legacy_column_scope "V32, started before tasks"
        bigint version
        timestamptz created_at
        timestamptz updated_at
    }
    work_order_alerts {
        uuid work_order_id PK,FK
        uuid alert_id PK,FK
        timestamptz created_at
    }
    work_order_events {
        uuid id PK "append-only (trigger)"
        uuid work_order_id FK
        varchar type "CREATED..OVERDUE, ATTACHMENT_*, CHECKLIST_*, SUBMITTED, APPROVED, REJECTED, REVIEW_REMINDER (V28)"
        varchar status_before "nullable"
        varchar status_after "nullable"
        uuid actor_id FK "nullable = system"
        varchar note "nullable"
        jsonb details "nullable"
        timestamptz created_at
    }
    work_order_tasks {
        uuid id PK "V32"
        uuid work_order_id FK
        uuid machine_id FK "(slot_id, machine_id)"
        uuid slot_id FK "UK (work_order_id, slot_id, type)"
        varchar type "REMOVE_EXPIRED, REMOVE_JAMMED, REMOVE_DAMAGED, EMPTY_COLUMN, GATE_SERVICE"
        varchar status "OPEN, DONE, SKIPPED"
        varchar instructions "nullable"
        int removed_count ">= 0"
        varchar skip_reason "iff SKIPPED"
        timestamptz done_at "iff DONE"
        uuid done_by FK "nullable = automatic"
        uuid created_by FK "nullable = system"
        bigint version
        timestamptz created_at
        timestamptz updated_at
    }
    maintenance_plan_task_templates {
        uuid id PK "V32"
        uuid plan_id FK "cascade"
        uuid machine_id FK "(slot_id, machine_id)"
        uuid slot_id FK "UK (plan_id, slot_id, type)"
        varchar type
        varchar instructions "nullable"
    }
    work_order_checklist_items {
        uuid id PK "V28"
        uuid work_order_id FK
        int position "UK with work_order_id, >= 1"
        varchar label
        boolean required
        boolean photo_required
        timestamptz checked_at "nullable"
        uuid checked_by FK "nullable, with checked_at"
        varchar note "nullable"
    }
    maintenance_plan_checklist_items {
        uuid id PK "V28"
        uuid plan_id FK "CASCADE"
        int position "UK with plan_id, >= 1"
        varchar label
        boolean required
        boolean photo_required
    }
    work_order_attachments {
        uuid id PK "V28"
        uuid work_order_id FK
        uuid media_id FK,UK "private blob"
        varchar phase "AT_MACHINE, BEFORE, AFTER, CHECKLIST"
        uuid checklist_item_id FK "CHECKLIST only; (item, work_order_id)"
        varchar caption "nullable"
        uuid uploaded_by FK
        timestamptz uploaded_at
        uuid duplicate_of_attachment_id FK "nullable"
        timestamptz deleted_at "nullable, soft delete"
        uuid deleted_by FK "nullable, with deleted_at"
    }
    maintenance_commands {
        uuid id PK "V19"
        varchar command_code UK "MC-<32 hex>"
        uuid machine_id FK
        uuid slot_id FK "nullable, (slot_id, machine_id); null for RESET"
        varchar operation "REMOVE_ITEM, EMPTY_COLUMN, CLOSE_COLUMN (V31), OPEN_REFILL, CLOSE_REFILL, RESET"
        varchar status "PENDING..RECONCILED; one unfinished per machine"
        varchar reason "nullable; required to remove bowls"
        varchar note "nullable"
        uuid target_inventory_item_id FK "REMOVE_ITEM only"
        uuid requested_by FK
        uuid work_order_id FK "nullable (V21)"
        varchar idempotency_key "UK with requested_by"
        int attempt_count
        timestamptz sent_at "nullable"
        timestamptz accepted_at "nullable"
        timestamptz finished_at "nullable"
        varchar failure_reason "nullable"
        int removed_count "nullable"
        uuid parent_command_id FK "nullable, CLOSE_COLUMN only (V31)"
        int bowl_count "nullable, >= 0 (V31)"
        uuid task_id FK "nullable (V32)"
        uuid reconciled_by FK "nullable"
        timestamptz reconciled_at "nullable"
        varchar reconciliation_outcome "DONE, NOT_DONE"
        timestamptz created_at
        timestamptz updated_at
    }
    pricing_settings {
        uuid id PK "singleton (V18)"
        boolean near_expiry_enabled
        smallint near_expiry_percent "1..90"
        bigint version
        timestamptz updated_at
        uuid updated_by FK "nullable"
        boolean singleton "UNIQUE, CHECK true"
    }
    order_item_allocations {
        uuid id PK
        uuid order_item_id FK
        uuid inventory_item_id FK "UK while live"
        varchar status "RESERVED, DISPENSED, RELEASED"
        timestamptz created_at
        timestamptz updated_at
        timestamptz released_at "nullable"
    }
    payments {
        uuid id PK
        uuid order_id FK
        varchar provider "PAYOS, MOCK"
        varchar transaction_id "null; UK w/ provider"
        varchar payment_reference "null; UK w/ provider"
        numeric amount
        varchar status "enum E6"
        text qr_code "nullable"
        timestamptz created_at
        timestamptz paid_at "nullable"
        timestamptz expired_at "nullable"
        timestamptz refunded_at "nullable (V23)"
        uuid refunded_by FK "nullable (V23)"
        varchar refund_reason "nullable (V23)"
        varchar refund_transfer_ref "nullable; partial UK (V23)"
        varchar refund_note "nullable (V23)"
    }
    payment_webhook_logs {
        uuid id PK
        varchar provider
        varchar event_type "nullable"
        varchar order_code "nullable, no FK"
        jsonb raw_payload "nullable"
        text raw_body
        text signature "nullable"
        boolean is_verified
        timestamptz received_at
    }
    dispense_commands {
        uuid id PK
        varchar command_code UK
        uuid order_id FK "FK (order, machine)"
        uuid machine_id FK "via composite FKs"
        uuid slot_id FK "FK (slot, machine)"
        uuid inventory_item_id FK "FK (item, slot)"
        varchar status "enum E2"
        timestamptz sent_at "nullable"
        timestamptz acknowledged_at "nullable"
        timestamptz completed_at "nullable"
        varchar failure_reason "nullable, set iff FAILED/TIMEOUT (V14)"
        timestamptz created_at
        timestamptz updated_at
    }
    machine_events {
        uuid id PK
        uuid machine_id FK "UK (machine, message_id) partial"
        varchar event_type
        jsonb payload
        varchar source "MACHINE, BACKEND (V16)"
        varchar message_id "required for MACHINE (V16)"
        timestamptz created_at
    }
    audit_logs {
        uuid id PK
        uuid user_id FK "nullable"
        varchar action
        varchar entity_type
        uuid entity_id "no FK"
        jsonb old_value "nullable"
        jsonb new_value "nullable"
        varchar ip_address "nullable"
        timestamptz created_at
    }
    notifications {
        uuid id PK
        uuid user_id FK
        uuid alert_id FK "nullable"
        uuid work_order_id FK "nullable (V20)"
        varchar title
        varchar message "nullable"
        varchar severity "INFO, WARNING, CRITICAL"
        timestamptz read_at "nullable"
        timestamptz created_at
    }

    users ||--o{ user_roles : "has"
    roles ||--o{ user_roles : "granted in"
    roles ||--o{ role_permissions : "grants"
    permissions ||--o{ role_permissions : "granted by"
    users |o--o{ kiosk_credentials : "created_by"
    users |o--o{ kiosk_credentials : "revoked_by"
    users |o--o{ product_batches : "created_by"
    users |o--o{ inventory_transactions : "performed_by"
    users |o--o{ alerts : "resolved_by"
    users |o--o{ alerts : "acknowledged_by"
    users |o--o{ pricing_settings : "updated_by"
    users ||--o{ maintenance_commands : "requested_by"
    machines ||--o{ work_orders : "work on"
    work_orders ||--o{ restock_lines : "plans"
    machines ||--o{ maintenance_plans : "maintained by"
    users |o--o{ maintenance_plans : "default_assignee, created_by"
    maintenance_plans |o--o{ work_orders : "maintenance_plan_id (V22)"
    machines ||--o{ customer_reports : "reported at (V24)"
    machines ||--o{ kiosk_pairing_codes : "paired by (V26)"
    kiosk_credentials |o--o| kiosk_pairing_codes : "used_credential_id (V26)"
    users ||--o{ kiosk_pairing_codes : "created_by, cancelled_by (V26)"
    orders |o--o{ customer_reports : "order_id (V24)"
    product_batches |o--o{ customer_reports : "batch_id (V24)"
    work_orders |o--o{ customer_reports : "work_order_id (V24)"
    users |o--o{ customer_reports : "resolved_by (V24)"
    customer_reports ||--o{ customer_report_photos : "photos (V24)"
    media_files |o--o| customer_report_photos : "media_id (V27)"
    media_files |o--o{ products : "image_media_id (V27)"
    media_files |o--o{ machines : "image_media_id (V27)"
    users |o--o{ media_files : "uploaded_by (V27)"
    users |o--o{ payments : "refunded_by (V23)"
    machine_slots ||--o{ restock_lines : "slot"
    products ||--o{ restock_lines : "product"
    work_orders |o--o{ maintenance_commands : "work_order_id (V21)"
    users |o--o{ work_orders : "assignee, created_by, completed_by, cancelled_by"
    work_orders ||--o{ work_order_alerts : "handles"
    alerts ||--o{ work_order_alerts : "handled by"
    work_orders ||--o{ work_order_events : "history"
    work_orders ||--o{ work_order_checklist_items : "checklist (V28)"
    work_orders ||--o{ work_order_tasks : "tasks (V32)"
    machine_slots ||--o{ work_order_tasks : "slot"
    work_order_tasks |o--o{ maintenance_commands : "task_id (V32)"
    maintenance_plans ||--o{ maintenance_plan_task_templates : "task templates (V32)"
    machine_slots ||--o{ maintenance_plan_task_templates : "slot"
    work_orders ||--o{ work_order_attachments : "evidence (V28)"
    work_order_checklist_items |o--o{ work_order_attachments : "checklist photo (V28)"
    media_files ||--o| work_order_attachments : "media_id (V28)"
    work_order_attachments |o--o{ work_order_attachments : "duplicate_of (V28)"
    maintenance_plans ||--o{ maintenance_plan_checklist_items : "template (V28)"
    users |o--o{ work_order_attachments : "uploaded_by / deleted_by (V28)"
    users |o--o{ work_order_checklist_items : "checked_by (V28)"
    users |o--o{ work_orders : "submitted_by / reviewed_by (V28)"
    users |o--o{ work_order_events : "actor"
    work_orders |o--o{ notifications : "work_order_id"
    users |o--o{ maintenance_commands : "reconciled_by"
    machines ||--o{ maintenance_commands : "maintains"
    machine_slots |o--o{ maintenance_commands : "slot_id"
    inventory_items |o--o{ maintenance_commands : "target"
    maintenance_commands |o--o{ maintenance_commands : "parent_command_id (V31)"
    users ||--o{ notifications : "receives"
    alerts |o--o{ notifications : "announced by"
    machine_slots |o--o{ alerts : "slot_id"
    users |o--o{ audit_logs : "user_id"

    machines ||--o{ machine_slots : "has"
    machines ||--o{ kiosk_credentials : "authenticates"
    machines ||--o{ sensor_readings : "reports"
    machines ||--o{ alerts : "raises"
    machines ||--o{ machine_events : "emits"
    machines ||--o{ orders : "sells"

    products ||--o{ product_batches : "produced in"
    products ||--o{ order_items : "ordered as"
    product_batches ||--o{ inventory_items : "contains"
    machine_slots |o--o{ inventory_items : "holds"
    inventory_items ||--o{ inventory_transactions : "history"
    machine_slots |o--o{ inventory_transactions : "location snapshot"

    orders ||--o{ order_items : "contains"
    order_items ||--o{ order_item_allocations : "reserves"
    inventory_items ||--o{ order_item_allocations : "allocated by"
    orders ||--o{ payments : "paid by"

    orders ||--o{ dispense_commands : "triggers"
    machine_slots ||--o{ dispense_commands : "targets"
    inventory_items ||--o{ dispense_commands : "dispenses"
```

Các cột trạng thái dài được ghi mã E1–E6 trong sơ đồ; giá trị CHECK tương ứng:

| Mã | Cột | Giá trị |
| --- | --- | --- |
| E1 | orders.status | PENDING_PAYMENT, PAID, DISPENSING, COMPLETED, CANCELLED, PAYMENT_FAILED, DISPENSE_FAILED, REFUNDED |
| E2 | dispense_commands.status | PENDING, SENT, ACKNOWLEDGED, SUCCESS, FAILED, TIMEOUT |
| E3 | inventory_items.status | AVAILABLE, RESERVED, SOLD, EXPIRED, REMOVED, DISPENSE_FAILED |
| E4 | inventory_transactions.type | LOAD, RESERVE, SALE, EXPIRE, REMOVE, RETURN, ADJUSTMENT |
| E5 | alerts.type | HIGH_TEMPERATURE, LOW_TEMPERATURE, MACHINE_OFFLINE, PRODUCT_EXPIRED, PRODUCT_EXPIRING, DISPENSE_FAILED, LOW_STOCK, HARDWARE_FAULT (V17; V29 bỏ chỉ số môi trường thứ hai) |
| E6 | payments.status | PENDING, SUCCESS, FAILED, EXPIRED, REFUNDED |

Webhook logs độc lập với payment/order ở cấp FK: đối soát bằng provider, order_code và
transaction ID trong payload. Audit entity_id là tham chiếu đa hình không FK.

## 3. Danh sách bảng, quan hệ và data dictionary

Mọi `id` là UUID DEFAULT gen_random_uuid(), trừ sensor identity; user_roles dùng PK kép.
Timestamp dùng TIMESTAMPTZ; created_at và updated_at (nếu có) NOT NULL có default.
Mapping JPA dùng Spring Data auditing @LastModifiedDate để ghi updated_at; SQL trực tiếp phải tự ghi timestamp này,
vì default không tự chạy lại khi UPDATE.
PK/UNIQUE tự có index PostgreSQL, không tạo lại bằng CREATE INDEX.

| Bảng / mục đích | PK và FK quan trọng | Ràng buộc quan trọng | Index ngoài PK/UNIQUE |
| --- | --- | --- | --- |
| users — tài khoản quản trị | id | email UNIQUE lowercase/trim; hash/name không rỗng; ACTIVE/INACTIVE/LOCKED | email đã có UNIQUE index |
| roles — quyền | id | name UNIQUE uppercase/trim; ADMIN/STAFF khởi tạo, cho phép quyền mới | name đã có UNIQUE index |
| user_roles — membership | (user_id, role_id); users, roles | không lặp membership; cascade chỉ từ user | role_id; PK hỗ trợ user_id |
| permissions — quyền hạn (V13) | id | code UNIQUE, CHECK chữ hoa/số/gạch dưới, không bắt đầu bằng ROLE_; seed 15 code với UUID cố định | code đã có UNIQUE index |
| role_permissions — role → permission (V13) | (role_id, permission_id); roles CASCADE, permissions RESTRICT | không lặp; xóa permission đang được cấp bị chặn | ix_role_permissions_permission; PK hỗ trợ role_id |
| machines — máy, ngưỡng và presence | id | code UNIQUE; ACTIVE/INACTIVE/MAINTENANCE; min/max đúng miền; presence/chẩn đoán do hệ thống ghi (V15: uptime >= 0, RSSI -127..0, heap >= 0, firmware không rỗng) | code đã có UNIQUE index |
| machine_slots — slot vật lý = một cột | id; machine_id → machines | UNIQUE(machine_id, slot_code), slot_code A/B (V14), capacity > 0; ACTIVE/INACTIVE/ERROR; UNIQUE(id, machine_id) cho FK | UNIQUE(machine_id, slot_code) hỗ trợ lọc máy |
| kiosk_credentials — khóa API của kiosk (V10) | id; machine_id → machines; created_by, revoked_by → users nullable | key_prefix UNIQUE 12 ký tự; secret_hash SHA-256 hex; ACTIVE/REVOKED; REVOKED cần revoked_at ≥ created_at | partial UNIQUE một ACTIVE/máy, machine/time |
| products — danh mục, giá hiện tại | id | sku UNIQUE; giá không âm hợp lệ; ACTIVE/INACTIVE | sku đã có UNIQUE index |
| product_batches — lô sản xuất | id; product_id → products; created_by → users nullable | batch_code UNIQUE; quantity > 0; finite expires_at > manufactured_at | product_id, expires_at, creator partial |
| inventory_items — từng tô | id; batch_id → batches; slot_id → slots nullable | status CHECK; loaded/reserved/sold/removed timestamps cơ bản; UNIQUE(id, slot_id) cho FK | (slot_id, status), batch_id, status |
| sensor_readings — chuỗi thời gian | BIGINT identity id; machine_id → machines | ít nhất một reading; giá trị trong miền; finite recorded_at | (machine_id, recorded_at DESC), BRIN(recorded_at) |
| alerts — cảnh báo | id; machine_id → machines; resolved_by → users nullable | type/severity/status CHECK; RESOLVED cần resolved_at ≥ triggered_at; error_code CHECK, slot thuộc đúng máy (V17) | machine/time, status/time, triggered_at, resolver partial, partial UNIQUE dedupe_key khi chưa RESOLVED, slot, acknowledger (V17) |
| orders — đơn tại máy | id; machine_id → machines | order_code UNIQUE; status CHECK; tiền hợp lệ; thứ tự thời gian; expires_at > created_at (V11); UNIQUE(id, machine_id) cho FK; 0 ≤ discount_amount ≤ subtotal, total_amount = subtotal − discount_amount (V18); REFUNDED ⇔ refunded_at (V23) | machine/time, status/time, created_at, partial expires_at khi PENDING_PAYMENT |
| order_items — dòng đơn, giá chốt | id; order_id → orders; product_id → products | quantity > 0; giá không âm; total_price = quantity × unit_price; unit_price ≤ original_unit_price, discount_percent 0–90, discount_reason NONE/NEAR_EXPIRY nhất quán (V18) | order_id, product_id |
| kiosk_pairing_codes — mã ghép kiosk (V26) | id; machine_id → machines; used_credential_id → kiosk_credentials; created_by, cancelled_by → users | code_hash hex 64, UNIQUE; expires_at > created_at; used_at ⇔ used_credential_id; không vừa dùng vừa hủy | partial UNIQUE (machine_id) khi chưa dùng và chưa hủy; (machine_id, created_at) |
| customer_reports — phản ánh của khách (V24) | id; machine_id → machines; order_id → orders; batch_id → product_batches; work_order_id → work_orders; resolved_by → users | code UNIQUE; type, status, verdict, resolution CHECK; PAID_NOT_RECEIVED cần order_code_input; loại khác cần description không rỗng; RESOLVED/REJECTED ⇔ resolution + resolved_at | (status, created_at), (machine, created_at), partial order_id, work_order_id |
| customer_report_photos — ảnh phản ánh (V24) | id; report_id → customer_reports (CASCADE); media_id → media_files (V27) | content_type JPEG/PNG; size 1..5 MB (V27); data hoặc media_id phải có (V27) | report_id; partial UNIQUE media_id |
| media_files — chỉ mục ảnh trong Azure Blob (V27) | id; uploaded_by → users nullable | kind / container CHECK, catalog ⇔ PRODUCT_IMAGE / MACHINE_IMAGE; JPEG/PNG; 1 B..5 MB; 1..4000 px; sha256 hex 64; purged_at cần deleted_at | UNIQUE (container, blob_name); sha256; partial deleted_at khi chưa purge |
| maintenance_plans — kế hoạch bảo trì (V22) | id; machine_id → machines; default_assignee_id, created_by → users | title không rỗng; interval 1–365; lead 0–30 < interval; priority CHECK | next_due_date partial khi active, machine, assignee partial, created_by |
| restock_lines — dòng nạp hàng (V21) | id; work_order_id → work_orders; (slot_id, machine_id) → machine_slots; product_id → products | UNIQUE (work_order, slot, product); planned/loaded 0–1000; variance_reason không rỗng | work_order, slot, product |
| work_orders — việc tại máy (V20) | id; machine_id → machines; assignee/created_by/completed_by/cancelled_by → users | type/source/priority/status CHECK; OPEN không người nhận, các trạng thái khác (trừ CANCELLED) có; DONE cần completed_at/by + result_note; CANCELLED cần cancelled_at + cancel_reason; mã WO-… | assignee/status/due, machine/time, partial status/due khi chưa xong, created_by, completed_by, cancelled_by |
| work_order_alerts — cảnh báo do WO xử lý (V20) | PK (work_order_id, alert_id) | một WO chưa xong mỗi cảnh báo (service, khóa dòng cảnh báo) | alert_id |
| work_order_checklist_items — checklist của WO (V28) | id; work_order_id → work_orders; checked_by → users nullable | label không rỗng; position ≥ 1; checked_at ⇔ checked_by; UNIQUE (id, work_order_id) làm đích FK kép | UNIQUE (work_order_id, position); checked_by partial |
| maintenance_plan_checklist_items — checklist mẫu của lịch (V28) | id; plan_id → maintenance_plans (CASCADE) | label không rỗng; position ≥ 1 | UNIQUE (plan_id, position) |
| work_order_attachments — ảnh bằng chứng (V28) | id; work_order_id → work_orders; media_id → media_files (UNIQUE); (checklist_item_id, work_order_id) → work_order_checklist_items; duplicate_of → chính nó; uploaded_by / deleted_by → users | phase CHECK; CHECKLIST ⇔ có mục; deleted_at ⇔ deleted_by; caption không rỗng | work_order partial (chưa xóa), checklist_item, uploaded_by, duplicate_of, deleted_by |
| work_order_events — lịch sử WO (V20) | id; work_order_id → work_orders; actor_id → users nullable | type/status CHECK; append-only trigger | work_order/time, actor partial |
| maintenance_commands — lệnh bảo trì từ xa (V19) | id; machine_id → machines; (slot_id, machine_id) → machine_slots; target → inventory_items; requested_by, reconciled_by → users | operation/status/reason/outcome CHECK; RESET không có slot, thao tác khác có slot; REMOVE_ITEM có target; OTHER cần note; command_code `MC-…`; UNIQUE (requested_by, idempotency_key) | partial UNIQUE machine_id khi PENDING/SENT/ACCEPTED, machine/time, status partial, slot, target, reconciler |
| pricing_settings — giảm giá sắp hết hạn (V18) | id; updated_by → users nullable | một dòng (singleton UNIQUE + CHECK); percent 1–90 | updated_by partial |
| order_item_allocations — phân bổ tô và lịch sử release | id; order_item_id → order_items; inventory_item_id → inventory_items | RESERVED/DISPENSED/RELEASED; RELEASED cần released_at; một live allocation/tô | order_item_id, inventory_item_id, partial UNIQUE live inventory |
| payments — mỗi lần thử | id; order_id → orders | provider mở; status CHECK; amount không âm; SUCCESS/REFUNDED cần transaction_id, paid_at; refunded_by → users (V23); REFUNDED ⇔ đủ refunded_at/by, reason, transfer_ref; reason CHECK; mã chuyển khoản theo mẫu; OTHER cần note; refunded_at ≥ paid_at (V23) | order/time, status, partial UNIQUE(provider, transaction_id), partial UNIQUE(provider, payment_reference) (V12), partial UNIQUE(refund_transfer_ref), partial refunded_at khi REFUNDED (V23) |
| payment_webhook_logs — callback thô kể cả lỗi | id; không FK order | provider không rỗng; raw_body bắt buộc; JSONB nullable; is_verified mặc định false | order_code/time, provider/time |
| dispense_commands — lệnh có retry | id; composite FK orders/machine_slots/inventory_items | command_code UNIQUE; status CHECK; SUCCESS cần completed_at; failure_reason có đúng khi FAILED/TIMEOUT (V14); một active/success command/tô | machine/time, order_id, slot_id, status, inventory_item_id, partial UNIQUE live inventory, partial machine in-flight (V14) |
| inventory_transactions — lịch sử bất biến | id; inventory_item_id → inventory_items; (slot_id, machine_id) → slots; performed_by → users nullable | type CHECK; MATCH FULL snapshot vị trí; append-only trigger | item/time, machine/time, slot_id, created_at, actor partial |
| machine_events — lịch sử máy | id; machine_id → machines | event_type mở không rỗng; payload JSONB; source MACHINE/BACKEND, message_id bắt buộc với MACHINE (V16) | machine/time, created_at, machine/type/time (V16), partial UNIQUE (machine_id, message_id) (V16) |
| audit_logs — lịch sử thay đổi | id; user_id → users nullable; entity_id đa hình | action/entity_type không rỗng; old/new JSONB | user/time, entity_type/entity_id/time, created_at |
| notifications — thông báo portal (V17) | id; user_id → users (CASCADE); alert_id → alerts nullable | title không rỗng; severity CHECK; read_at ≥ created_at | user/time, user unread partial, alert partial |

Các index prefix khác nhau không thay thế nhau: machine/time không phục vụ tốt lọc status
toàn hệ thống; index thời gian riêng phục vụ báo cáo/retention toàn hệ thống. Index transaction
ID có provider prefix cố ý yêu cầu truy vấn biết provider; chưa cần index transaction_id toàn cục.
Partial index allocations/commands chỉ chứa live rows; index inventory_id toàn bộ cần cho lịch sử
và FK checks của terminal/released rows. JSONB chưa có GIN vì chưa có predicate JSON cụ thể.
Đo EXPLAIN và tải thực trước khi thêm index.

## 4. Flyway và chạy local

| Migration | Nội dung |
| --- | --- |
| V1 | users, roles, user_roles |
| V2 | machines, machine_slots |
| V3 | products, product_batches, inventory_items |
| V4 | sensor_readings, alerts |
| V5 | orders, order_items, order_item_allocations, payments, payment_webhook_logs |
| V6 | dispense_commands, inventory_transactions/trigger, machine_events, audit_logs |
| V7 | query indexes và partial uniqueness |
| V8 | ADMIN và STAFF, không user/password |
| V9 | inventory_transactions: nullable reason/status_before/status_after; bảo toàn lịch sử cũ |
| V10 | kiosk_credentials: khóa API gắn một máy, tối đa một khóa ACTIVE mỗi máy |
| V11 | orders.expires_at và partial index cho đơn PENDING_PAYMENT |
| V12 | partial UNIQUE payments(provider, payment_reference) |
| V13 | permissions, role_permissions và seed mapping ADMIN/STAFF (issue #48, [permission-authorization.md](permission-authorization.md)) |
| V14 | machine_slots: đổi `A1`/`B1` → `A`/`B` khi không mơ hồ (mơ hồ thì dừng, không đổi gì), CHECK slot_code A/B; dispense_commands.failure_reason (+ CHECK, backfill `LEGACY_UNKNOWN`), index lệnh đang chạy theo máy (issue #52, [mqtt-dispense.md](mqtt-dispense.md)) |
| V15 | machines: last_heartbeat_at, last_offline_at, firmware_version, uptime_seconds, wifi_rssi, free_heap_bytes + CHECK (issue #53, [machine-health.md](machine-health.md)) |
| V16 | machine_events.source, message_id + CHECK, partial UNIQUE (machine_id, message_id), index (machine_id, event_type, created_at DESC); quyền AUDIT_LOG_READ → ADMIN (issue #56, [machine-event-logging.md](machine-event-logging.md)) |
| V17 | alerts: slot_id (FK ghép), error_code, dedupe_key (backfill `LEGACY:{id}`) + partial UNIQUE khi chưa RESOLVED, acknowledged_at/by, resolution_note, loại HARDWARE_FAULT; bảng notifications; quyền ALERT_READ, ALERT_MANAGE → ADMIN, STAFF, ALERT_NOTIFY → ADMIN (issue #58, [alerts.md](alerts.md)) |
| V32 | Việc theo cột của work order (issue #93): work_order_tasks (+ FK ghép slot, UK (work order, slot, loại), CHECK loại / trạng thái / done / skip), maintenance_commands.task_id, work_orders.legacy_column_scope (TRUE cho work order chưa xong lúc migrate), loại sự kiện TASK_*, maintenance_plan_task_templates ([work-orders.md](work-orders.md)) |
| V31 | Xả cột hai bước (issue #91): machine_slots.column_open, column_opened_at, column_open_reminded_at (+ CHECK); maintenance_commands.parent_command_id (FK tự tham chiếu, chỉ CLOSE_COLUMN), bowl_count (≥ 0), operation thêm CLOSE_COLUMN, reason bắt buộc cho CLOSE_COLUMN, index parent ([maintenance-commands.md](maintenance-commands.md)) |
| V30 | Thao tác cột chỉ cho Staff (issue #89): quyền `INVENTORY_REMOVE_EXECUTE` (…0044) → STAFF; thu hồi `MAINTENANCE_COMMAND_EXECUTE` khỏi ADMIN; cập nhật mô tả `MAINTENANCE_COMMAND_EXECUTE`, `INVENTORY_WRITE`. Không đổi bảng |
| V29 | Chỉ theo dõi nhiệt độ (issue #87): xóa cảnh báo của chỉ số môi trường đã bỏ (kèm notifications, liên kết work_order_alerts; work order giữ lại) và loại nó khỏi CHECK `alerts.type`; xóa bản ghi `sensor_readings` không có nhiệt độ, bỏ cột của chỉ số đó, `temperature` NOT NULL; bỏ khoảng ngưỡng của chỉ số đó trên `machines` |
| V28 | work_orders: status PENDING_REVIEW (CHECK status / started, index plan-open và status-due tính cả nó), submitted_at/by, reviewed_at/by, review_note, rejection_count, review_reminded_at; work_order_events: loại sự kiện mới; work_order_checklist_items, maintenance_plan_checklist_items, work_order_attachments; quyền WORK_ORDER_REVIEW → ADMIN (issue #82, [work-order-evidence.md](work-order-evidence.md)) |
| V27 | media_files (ảnh trong Azure Blob: catalog public / private); products.image_media_id, machines.image_media_id; customer_report_photos.media_id, data cho phép NULL + CHECK data hoặc media_id, size ≤ 5 MB (issue #80, [media-storage.md](media-storage.md)) |
| V26 | kiosk_pairing_codes (một mã mở mỗi máy); kiosk_credentials.issued_via (ADMIN / PAIRING, key cũ = ADMIN), device_label, last_used_at; quyền KIOSK_PAIRING_MANAGE → ADMIN (issue #78, [kiosk-setup.md](kiosk-setup.md)) |
| V25 | chỉ mục báo cáo ix_orders_completed_at, ix_orders_machine_completed, ix_payments_paid_at; quyền DASHBOARD_READ → ADMIN, STAFF, REPORT_SALES_READ, REPORT_EXPORT → ADMIN; không có bảng mới (issue #76, [reports.md](reports.md)) |
| V24 | machines.report_token (backfill ngẫu nhiên, UNIQUE, CHECK); customer_reports; customer_report_photos; quyền CUSTOMER_REPORT_READ → ADMIN, STAFF, CUSTOMER_REPORT_MANAGE, MACHINE_REPORT_LINK_MANAGE → ADMIN (issue #74, [customer-reports.md](customer-reports.md)) |
| V23 | payments: refunded_at, refunded_by, refund_reason, refund_transfer_ref, refund_note (+ CHECK, unique mã chuyển khoản, chỉ mục refunded_at); orders.refunded_at (CHECK REFUNDED ⇔ refunded_at); quyền PAYMENT_REFUND, REFUND_READ → ADMIN (issue #72, [refunds.md](refunds.md)) |
| V22 | maintenance_plans; work_orders.maintenance_plan_id + scheduled_for (CHECK SCHEDULE ⇔ có kế hoạch và ngày; chỉ MAINTENANCE; unique theo lần và một việc chưa xong mỗi kế hoạch); quyền MAINTENANCE_PLAN_READ → ADMIN, STAFF, MAINTENANCE_PLAN_MANAGE → ADMIN (issue #70, [maintenance-plans.md](maintenance-plans.md)) |
| V21 | restock_lines, maintenance_commands.work_order_id, index inventory_transactions.reference_id; quyền RESTOCK_PLAN, INVENTORY_LOAD_DIRECT → ADMIN, RESTOCK_EXECUTE → ADMIN, STAFF (issue #68, [restock.md](restock.md)) |
| V20 | work_orders, work_order_alerts, work_order_events (append-only trigger), notifications.work_order_id; quyền WORK_ORDER_READ_ALL, WORK_ORDER_MANAGE → ADMIN, WORK_ORDER_READ_ASSIGNED, WORK_ORDER_EXECUTE → ADMIN, STAFF (issue #66, [work-orders.md](work-orders.md)) |
| V19 | maintenance_commands (+ một lệnh chưa xong mỗi máy), machine_slots.refill_gate_open; quyền MAINTENANCE_COMMAND_READ, MAINTENANCE_COMMAND_EXECUTE → ADMIN, STAFF, MACHINE_RESET → ADMIN (issue #64, [maintenance-commands.md](maintenance-commands.md)) |
| V18 | pricing_settings (singleton, seed bật / 50 %); orders.discount_amount + CHECK total = subtotal − discount; order_items.original_unit_price (backfill = unit_price), discount_percent, discount_reason + CHECK; dừng nếu có đơn total ≠ subtotal; index đơn có giảm giá; quyền PRICING_READ → ADMIN, STAFF, PRICING_MANAGE → ADMIN (issue #61, [near-expiry-pricing.md](near-expiry-pricing.md)) |

PostgreSQL 18 và image Flyway pin `redgate/flyway:11.20.1`.
[Tài liệu Flyway PostgreSQL](https://documentation.red-gate.com/flyway/reference/database-driver-reference/postgresql-database)
liệt kê PostgreSQL 18 là phiên bản đã kiểm chứng. Docker volume PostgreSQL 18 mount
`/var/lib/postgresql`, không dùng data path của image PostgreSQL cũ.
Đây là môi trường local riêng trong backend; infra/apps/firmware giữ nguyên.

PowerShell từ root repository, Docker Desktop đang chạy:

```powershell
# Chỉ khi chưa có .env: sao chép mẫu rồi đặt DB_PASSWORD trong file.
# Copy-Item .env.example .env
docker compose --env-file .env -f backend/db/compose.yaml up -d --wait postgres
docker compose --env-file .env -f backend/db/compose.yaml run --rm flyway migrate
docker compose --env-file .env -f backend/db/compose.yaml run --rm flyway validate
docker compose --env-file .env -f backend/db/compose.yaml run --rm flyway info
```

Dùng `--env-file .env` để Compose đọc cấu hình ở root repository; nếu chạy ở thư mục khác,
truyền `--env-file` với đường dẫn tuyệt đối tới file này. `.env` đã được Git ignore;
chỉ commit `.env.example`. Các biến: DB_HOST (địa chỉ bind trên máy host), DB_PORT, DB_NAME,
DB_USER, DB_PASSWORD. Giá trị mặc định kết nối DBeaver là host `127.0.0.1`, port `5433`,
database/user `fruit_machine`, password là DB_PASSWORD trong `.env`.

Biến môi trường PowerShell có ưu tiên cao hơn `.env`; nếu đã đặt `$env:DB_PASSWORD` trước đây,
xóa biến cũ bằng `Remove-Item Env:DB_PASSWORD -ErrorAction SilentlyContinue` để dùng file.
Tương tự với các biến DB_HOST/DB_PORT/DB_NAME/DB_USER nếu cần.
[Quy tắc interpolation của Docker Compose](https://docs.docker.com/compose/how-tos/environment-variables/variable-interpolation/).
DB_HOST chỉ phục vụ bind/kết nối từ DBeaver; Flyway luôn kết nối service `postgres:5432`.
Không đổi DB_HOST thành địa chỉ public nếu chỉ dùng local.

Nếu volume đã tồn tại, giữ DB_NAME/DB_USER/DB_PASSWORD khớp lần khởi tạo: sửa `.env`
không tự đổi tài khoản/mật khẩu trong PostgreSQL đã có dữ liệu.
Password không commit vào source. Local user là owner phục vụ
dev/migration; production tách migration owner và runtime user quyền tối thiểu.
Flyway clean bị vô hiệu hóa. Dừng container bằng `docker compose --env-file .env -f backend/db/compose.yaml stop`;
volume giữ dữ liệu. Không reset/xóa volume database đang dùng để sửa checksum.

Migration mới dùng V17 trở đi; không sửa migration đã áp dụng, không dùng repair che lỗi.
Flyway chạy trước ứng dụng. Sau này Maven/Spring Boot dùng flyway-core và module
flyway-database-postgresql với phiên bản tương thích. Module JPA hiện có pom Java 21,
Spring Boot 3.5.14 và Flyway 11.20.1 cùng phiên bản đã kiểm chứng bằng Docker.

## 5. Development-only seed

```powershell
docker compose --env-file .env -f backend/db/compose.yaml exec -T postgres sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -v ON_ERROR_STOP=1 -f /db/dev/seed.sql'
```

Script ngoài classpath migrations, chạy thủ công sau Flyway, không tự chạy production.
Tạo máy DEV-MACHINE-01 (ACTIVE, cột A/B capacity 10) và DEV-MACHINE-02 (MAINTENANCE, cột B có đầu cột hết hạn),
các sản phẩm mẫu, lô hàng và tồn kho. Chạy lại không nhân đôi hay ghi đè dữ liệu đã sửa.
Không tạo account, plaintext password hoặc hash giả.

## 6. Kiểm chứng

```powershell
docker compose --env-file .env -f backend/db/compose.yaml exec -T postgres sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -v ON_ERROR_STOP=1 -f /db/verify/constraints.sql'
docker compose --env-file .env -f backend/db/compose.yaml exec -T postgres sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -v ON_ERROR_STOP=1 -f /db/verify/inspect.sql'
# Chạy migrate lần nữa phải báo schema up to date.
docker compose --env-file .env -f backend/db/compose.yaml run --rm flyway migrate
```

`constraints.sql` tạo fixture trong transaction rồi ROLLBACK: kiểm 9 migration, roles,
CHECK money/NaN/threshold/expiry/status, FK, uniqueness, quantity > 1 allocation,
release/reallocation, snapshot giá, payment retries/namespace provider, webhook không order,
command sai máy/slot, retry FAILED, chặn nhả trùng, chặn UPDATE/DELETE/TRUNCATE history,
và FK RESTRICT bảo toàn lịch sử. Sensor sequence có thể tăng dù rollback; ID gap bình thường.
Đây không phải kiểm thử workflow hết hạn, MQTT hay payment thực tế.

`inspect.sql` xem version, Flyway history, bảng/index, roles, tồn kho theo máy/slot,
saleable/expired/expiring stock, latest sensor và diagnostics cho allocation/command.
Sau migration V1–V12 có **20 bảng nghiệp vụ + flyway_schema_history** (V10 thêm kiosk_credentials). Truy vấn nhanh:

```sql
SELECT * FROM flyway_schema_history ORDER BY installed_rank;
SELECT table_name FROM information_schema.tables
WHERE table_schema = 'public' AND table_type = 'BASE TABLE' ORDER BY table_name;
SELECT conrelid::regclass AS table_name, conname, pg_get_constraintdef(oid)
FROM pg_constraint WHERE connamespace = 'public'::regnamespace
ORDER BY table_name, conname;
SELECT count(*) FROM machines WHERE code = 'DEV-MACHINE-01'; -- 1
SELECT count(*) FROM products WHERE sku LIKE 'DEV-%'; -- 2
SELECT count(*) FROM machine_slots s JOIN machines m ON m.id = s.machine_id
WHERE m.code = 'DEV-MACHINE-01'; -- 3
```

Ví dụ range per-machine (thay UUID và khoảng thời gian thực):

```sql
EXPLAIN (ANALYZE, BUFFERS)
SELECT * FROM sensor_readings
WHERE machine_id = '20000000-0000-0000-0000-000000000001'
  AND recorded_at >= CURRENT_TIMESTAMP - INTERVAL '1 hour'
  AND recorded_at < CURRENT_TIMESTAMP
ORDER BY recorded_at DESC LIMIT 100;
```

Trên bảng nhỏ PostgreSQL có thể chọn sequential scan; không ép index để tạo kết quả đẹp.

### Kết quả kiểm chứng của branch

Đã chạy bằng Flyway Community 11.20.1 trên PostgreSQL 18.6 Docker:

- Database trống: V1–V8 áp dụng thành công, 19 bảng nghiệp vụ và flyway_schema_history.
- `validate`: 8 checksum hợp lệ; `migrate` lần hai: schema version 8, không migration mới.
- `constraints.sql`: PASS, dữ liệu fixture ROLLBACK.
- Seed lần đầu: 1 máy, 3 slot, 2 sản phẩm; lần hai INSERT 0, không nhân đôi dữ liệu.
- `inspect.sql`: chạy thành công; 2 roles, 20 bảng tổng cộng, 74 indexes kể cả PK/UNIQUE.
- Database/volume kiểm chứng chỉ chứa fixture development và được dọn sau kiểm thử;
  lần chạy local tiếp theo tạo database mới với mật khẩu do người chạy chọn.

## 7. Hợp đồng bắt buộc cho Spring Boot/JPA sau này

- UUID, BigDecimal cho NUMERIC, Instant/OffsetDateTime cho TIMESTAMPTZ, JSONB mapping.
  Sensor ID identity, user_roles composite key. Hibernate ddl-auto=validate; Flyway quản lý DDL,
  không update/create. Không cascade REMOVE/orphanRemoval lịch sử orders/payments/allocations/
  inventory/commands/audit.
- Chuẩn hóa email lowercase/trim trước insert; DB không validation email hoàn chỉnh.
  Chỉ lưu hash mật khẩu từ thuật toán do auth triển khai sau này.
- Tự ghi updated_at. Giá/lines đã chốt, batch product/expiry, SUCCESS commands và DISPENSED
  allocations phải bất biến trong service. Không đổi máy sở hữu slot. Inventory đã có command
  không chuyển slot (composite FK cố ý ngăn); chuyển hàng trước đó tạo history trong transaction.
- Load khóa slot, đếm hàng chiếm chỗ AVAILABLE/RESERVED/EXPIRED/DISPENSE_FAILED, kiểm capacity,
  trạng thái máy/slot và batch quantity. Batch quantity là số sản xuất ban đầu, không tồn kho;
  không tạo nhiều bowls hơn quantity.
- Reserve khóa order/order_items kiểm số lượng/giá; khóa inventory SELECT FOR UPDATE (có thể
  SKIP LOCKED), kiểm sản phẩm/máy/status/expires_at. CURRENT_TIMESTAMP cố định từ đầu transaction;
  transaction dài cần clock_timestamp() khi quyết định thời điểm thực. Kiểm lại hết hạn trước
  dispense; ưu tiên FEFO.
- Ghi item status, allocation, timestamps và inventory_transactions cùng transaction.
  Hủy/timeout payment giải phóng RESERVED bằng RELEASED, không xóa lịch sử. Tô DISPENSED không
  quay lại AVAILABLE/RELEASED chỉ vì hoàn tiền.
- Xác nhận provider/chữ ký/amount khớp total order, khóa order và deduplicate theo provider
  transaction. Lưu mọi webhook; xử lý payment muộn, thu trùng, reconciliation và hoàn tiền.
  Không đánh dấu paid từ callback chưa xác minh.
- Mỗi command có live allocation của order; chỉ gửi sau payment hợp lệ. Gửi lại cùng
  command_code cần idempotency ở thiết bị/protocol. Partial UNIQUE chặn active và SUCCESS;
  TIMEOUT không chứng minh tô chưa rơi, cần đối soát trước retry mới. Không đổi SUCCESS về FAILED
  để vượt unique. DB không bảo đảm exactly-once ở phần cứng.
- Service quản lý state transitions, timestamps theo state, order totals, capacity, expiry và
  retention sensor/webhook. AVAILABLE chưa đủ chứng minh chưa hết hạn. Không dùng sensor clock
  của thiết bị để quyết định hết hạn bán hàng.
- Audit actor nullable cho system; entity_type/entity_id rõ ràng. Không lưu password/token/secret
  vào audit/webhook; policy redaction và quyền đọc xác định trước tích hợp. Vô hiệu hóa qua status.
  Runtime role không có UPDATE/DELETE/TRUNCATE history.

## 8. Inventory history upgrade V9 — Issue #22

Kiểm tra V3/V6/V7 thực tế trước coding: inventory_transactions có tám cột, mỗi dòng
gắn một inventory_item_id; không có quantity/batch_id/reason/status snapshot. V9 thêm
reason VARCHAR(500), status_before/status_after VARCHAR(24), nullable cho dòng cũ;
CHECK lý do không trắng và vocabulary inventory. Không backfill dữ liệu không biết.
Trigger append-only và MATCH FULL FK vẫn nguyên; không sửa V1–V8. N hộp nạp tạo N
dòng LOAD chung reference_id, REMOVE ghi actor/lý do/trạng thái và giữ vị trí cuối.

InventoryHistoryMigrationTest tạo DB ở V8 với lịch sử cũ, nâng V9, kiểm dữ liệu cũ
không đổi và UPDATE/DELETE/TRUNCATE vẫn bị chặn. Fresh-db integration tests áp dụng
9 migrations rồi Flyway validate/Hibernate validate. Kết quả V1–V8 ở mục 6 là bằng
chứng lịch sử ban đầu, không phải version hiện tại. Chi tiết API: inventory-management.md.
