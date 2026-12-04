# Bằng chứng hoàn thành và duyệt work order (issue #82)

Hoàn thành work order giờ **kiểm chứng được**: Staff chụp ảnh (có ảnh máy tại chỗ), tick checklist rồi **gửi duyệt**; Admin xem ảnh,
checklist và hoạt động của máy rồi **duyệt** (DONE) hoặc **trả lại** kèm lý do. Ảnh nằm trong Azure Blob Storage, container `private`
([media-storage.md](media-storage.md)), chỉ đọc được qua URL ký 5 phút.

Không làm: GPS / geofence, quét QR, nhận diện khuôn mặt, video, PDF, đo thời gian từng mục, duyệt nhiều cấp.

## Luồng

```text
Staff: bắt đầu → ảnh máy (AT_MACHINE) → ảnh BEFORE → làm việc, tick checklist → ảnh AFTER → gửi duyệt (resultNote)
Backend: kiểm tra quy tắc bằng chứng → PENDING_REVIEW → báo người duyệt (WORK_ORDER_REVIEW)
Admin: GET /review → duyệt → DONE (đóng cảnh báo, health check nạp hàng, lịch bảo trì tính hạn kế tiếp, báo người làm)
                   → trả lại (lý do) → IN_PROGRESS, lần làm mới bắt đầu lại (cần ảnh AT_MACHINE mới), báo người làm
```

```text
OPEN → ASSIGNED → IN_PROGRESS ──gửi duyệt──> PENDING_REVIEW ──duyệt──> DONE
                       ↑                          │
                       └──────── trả lại ─────────┘          hủy được từ mọi trạng thái chưa xong (kể cả PENDING_REVIEW)
```

- Admin tự làm work order của chính mình (người được giao có `WORK_ORDER_REVIEW`): gửi duyệt là **DONE ngay**, sự kiện `APPROVED` ghi
  `selfApproved: true`. Quy tắc bằng chứng vẫn áp dụng.
- Admin gửi duyệt thay cho Staff: vẫn vào PENDING_REVIEW.
- PENDING_REVIEW được tính là **chưa xong** ở mọi nơi: chặn kích hoạt lại máy (409 `WORK_ORDER_IN_PROGRESS`), một work order chưa xong mỗi
  lịch bảo trì (409 `PLAN_HAS_OPEN_WORK_ORDER`), cảnh báo vẫn được work order xử lý (409 `ALERT_ALREADY_HANDLED`), dashboard
  (`assignedToMe`, `pendingReview`). Không còn nhận ảnh, tick checklist hay dòng nạp hàng.
- Quá hạn: PENDING_REVIEW **không** quá hạn với Staff. Chờ duyệt quá 24 giờ → nhắc người duyệt **một lần** (sự kiện `REVIEW_REMINDER`,
  cùng job với quá hạn, 5 phút một lần).

## Quy tắc khi gửi duyệt

`POST /api/v1/work-orders/{id}/complete` (endpoint cũ, giờ là gửi duyệt). Thiếu gì → 409 `EVIDENCE_INCOMPLETE`, message liệt kê **mọi**
mục thiếu, `fieldErrors` có từng mã:

| Quy tắc | Mã |
| --- | --- |
| ≥ 1 ảnh `AT_MACHINE` do **người được giao** tải lên **sau `started_at`** của lần làm hiện tại | `AT_MACHINE_PHOTO_REQUIRED` |
| số ảnh BEFORE tối thiểu theo loại (RESTOCK 0, MAINTENANCE 1, INCIDENT 0) | `BEFORE_PHOTO_REQUIRED` |
| số ảnh AFTER tối thiểu theo loại (1 cho mọi loại) | `AFTER_PHOTO_REQUIRED` |
| mọi mục checklist `required` đã tick | `CHECKLIST_INCOMPLETE` |
| mọi mục `photoRequired` có ảnh `CHECKLIST` | `CHECKLIST_PHOTO_REQUIRED` |
| các kiểm tra cũ: resultNote, lệnh bảo trì chưa xong, lý do chênh lệch nạp hàng, cửa nạp | như trước |

Ảnh đã xóa (soft delete) không được tính. Ảnh AT_MACHINE phải thấy **mặt trước máy có nhãn mã máy / màn hình**: backend chỉ kiểm được
*khi nào* và *ai* tải lên; nội dung do Admin đánh giá khi duyệt.

### Dấu hiệu cho người duyệt (không bao giờ chặn)

| Flag | Khi nào |
| --- | --- |
| `CAPTURE_TIME_MISSING` | ảnh không có giờ chụp EXIF (ảnh chụp màn hình, ảnh đã sửa) |
| `CAPTURE_TIME_MISMATCH` | giờ chụp EXIF lệch giờ tải lên quá 30 phút |
| `DUPLICATE_PHOTO` | cùng ảnh (sha256 của ảnh đã lưu) đã gắn vào work order khác → `duplicateOf` nêu ảnh và mã work order đó |

Giờ chụp được đọc **trước** khi xóa EXIF (pipeline của #80) và lưu ở `media_files.captured_at`.

## API

| Method | Endpoint | Quyền | Ghi chú |
| --- | --- | --- | --- |
| `POST` | `/api/v1/work-orders/{id}/attachments` | `WORK_ORDER_EXECUTE`, người được giao (hoặc Admin) | multipart: `file`, `phase` (AT_MACHINE / BEFORE / AFTER / CHECKLIST), `checklistItemId` (chỉ với CHECKLIST), `caption` (≤ 300); work order IN_PROGRESS |
| `GET` | `/api/v1/work-orders/{id}/attachments` | `WORK_ORDER_READ_ASSIGNED` (việc của mình) / READ_ALL | ảnh chưa xóa, cũ trước; `url`, `thumbnailUrl` ký 5 phút (gọi lại để lấy URL mới); `flags` |
| `DELETE` | `/api/v1/work-orders/{id}/attachments/{attachmentId}` | `WORK_ORDER_EXECUTE`, **chỉ người tải lên** (khác: 403) | IN_PROGRESS; soft delete — dòng và ảnh giữ lại để audit; xóa lần nữa: 204 |
| `PUT` | `/api/v1/work-orders/{id}/checklist` | `WORK_ORDER_MANAGE` | thay toàn bộ checklist (0..30 mục) khi OPEN / ASSIGNED; cần `version` |
| `POST` | `/api/v1/work-orders/{id}/checklist/{itemId}/check` | `WORK_ORDER_EXECUTE` | `{"checked": true/false, "note": "…"}`; IN_PROGRESS; bỏ tick được tới khi gửi duyệt |
| `POST` | `/api/v1/work-orders/{id}/complete` | `WORK_ORDER_EXECUTE` | gửi duyệt (xem trên) |
| `POST` | `/api/v1/work-orders/{id}/approve` | `WORK_ORDER_REVIEW` (ADMIN) | `{"version": n, "note": "…"}`; PENDING_REVIEW → DONE |
| `POST` | `/api/v1/work-orders/{id}/reject` | `WORK_ORDER_REVIEW` | `{"version": n, "reason": "…"}` (bắt buộc); PENDING_REVIEW → IN_PROGRESS |
| `GET` | `/api/v1/work-orders/{id}/review` | `WORK_ORDER_REVIEW` | màn hình duyệt (bên dưới) |
| `PUT` | `/api/v1/maintenance-plans/{id}/checklist` | `MAINTENANCE_PLAN_MANAGE` | mẫu checklist của lịch bảo trì (0..30 mục); audit `MAINTENANCE_PLAN_CHECKLIST_UPDATED` |
| `GET` | `/api/v1/work-orders?status=PENDING_REVIEW` | `WORK_ORDER_READ_ALL` | danh sách chờ duyệt (bộ lọc cũ) |

Lỗi chung: 409 `WORK_ORDER_NOT_IN_PROGRESS` (ảnh / tick khi không IN_PROGRESS), 409 `EVIDENCE_LIMIT_REACHED` (tối đa 15 ảnh chưa xóa
mỗi work order), 429 (quá 30 lần tải lên mỗi phút mỗi người, header `Retry-After`), 413, 503 `MEDIA_STORAGE_UNAVAILABLE`, 400 (ảnh
không phải JPEG/PNG, quá 10 MB / 25 MP, phase sai). Work order của người khác với Staff: 404. Duyệt / trả lại với `version` cũ: 409
`STALE_VERSION`.

Ảnh lưu ở `work-orders/{workOrderId}/{mediaId}.jpg` (+ `-thumb`), container `private`, `Cache-Control: private, no-store`.

### Response work order thay đổi

`WorkOrderResponse` có thêm `submittedAt`, `submittedBy`, `reviewedAt`, `reviewedBy`, `reviewNote` (ghi chú duyệt hoặc lý do trả lại gần
nhất), `rejectionCount`, `checklist` (mục, đã tick chưa, ai / khi nào, ghi chú, `photoCount`). `status` có thêm `PENDING_REVIEW`.
`completedBy` là **người gửi duyệt**; người duyệt ở `reviewedBy`. Lịch sử có thêm `ATTACHMENT_ADDED`, `ATTACHMENT_REMOVED`,
`CHECKLIST_CHECKED`, `CHECKLIST_UNCHECKED`, `SUBMITTED`, `APPROVED`, `REJECTED`, `REVIEW_REMINDER` (work order cũ vẫn có `COMPLETED`).

### Màn hình duyệt — `GET /review`

- `workOrder`: work order đầy đủ (resultNote, cảnh báo liên kết theo trạng thái hiện tại, tóm tắt nạp hàng, checklist);
- `checklist`: từng mục kèm ảnh CHECKLIST của mục;
- `attachments`: ảnh theo nhóm `atMachine`, `before`, `after`, `checklist` (URL ký + flags);
- `missingEvidence`: quy tắc chưa đạt lúc này (rỗng khi gửi duyệt sẽ qua);
- `machineActivity`: lệnh bảo trì (kể cả mở / đóng cửa nạp) và sự kiện máy từ lần bắt đầu đầu tiên tới lần gửi duyệt cuối (tối đa 200 dòng
  mỗi loại);
- `previousRejections`: các lần trả lại (người duyệt, lý do, thời điểm).

## Checklist

- Lịch bảo trì có **mẫu checklist** (`PUT /maintenance-plans/{id}/checklist`); mỗi work order lịch tạo ra (tự động hoặc `generate-now`) nhận
  **bản sao**. Đổi mẫu sau đó không ảnh hưởng work order đã tạo.
- Work order bất kỳ: Admin đặt checklist khi OPEN / ASSIGNED. RESTOCK mặc định không có checklist (các dòng nạp là checklist của nó).
- Mục có `required` (mặc định true) và `photoRequired` (mặc định false).

## Thông báo

| Sự kiện | Người nhận |
| --- | --- |
| gửi duyệt | mọi user ACTIVE có `WORK_ORDER_REVIEW`, trừ người gửi |
| duyệt | người tạo và người được giao, trừ người duyệt |
| trả lại | người được giao (kèm lý do) |
| chờ duyệt > 24 giờ | người duyệt, một lần mỗi lần gửi |

## Cấu hình

| Biến | Mặc định | Ý nghĩa |
| --- | --- | --- |
| `WO_EVIDENCE_AT_MACHINE_MIN` | `1` | số ảnh AT_MACHINE tối thiểu |
| `WO_EVIDENCE_BEFORE_MIN_RESTOCK` / `_MAINTENANCE` / `_INCIDENT` | `0` / `1` / `0` | ảnh BEFORE tối thiểu |
| `WO_EVIDENCE_AFTER_MIN_RESTOCK` / `_MAINTENANCE` / `_INCIDENT` | `1` / `1` / `1` | ảnh AFTER tối thiểu |
| `WO_EVIDENCE_MAX` | `15` | ảnh chưa xóa tối đa mỗi work order |
| `WO_EVIDENCE_UPLOADS_PER_MINUTE` | `30` | lần tải lên mỗi phút mỗi người |
| `WO_EVIDENCE_CAPTURE_TOLERANCE` | `PT30M` | độ lệch giờ chụp / giờ tải lên trước khi gắn flag |
| `WO_REVIEW_REMINDER_AFTER` | `PT24H` | chờ duyệt bao lâu thì nhắc |

## Database (V28)

- `work_orders`: status thêm `PENDING_REVIEW` (CHECK started / status, index một-work-order-chưa-xong-mỗi-lịch và index hạn tính cả nó);
  `submitted_at/by`, `reviewed_at/by`, `review_note`, `rejection_count`, `review_reminded_at` (ngoài spec: ghi lần nhắc duy nhất).
  PENDING_REVIEW cần `submitted_at` và `result_note`.
- `work_order_events`: thêm loại sự kiện và trạng thái mới (bảng vẫn chỉ thêm).
- `work_order_checklist_items`, `maintenance_plan_checklist_items` (CASCADE theo lịch), `work_order_attachments` (một media một attachment;
  ảnh CHECKLIST trỏ tới mục **của cùng work order** bằng khóa ngoại kép (`checklist_item_id`, `work_order_id`) — chặt hơn spec).
- Permission `WORK_ORDER_REVIEW` → ADMIN.

Code: `workorder/evidence/` (`EvidenceService`, `EvidenceRules`, `ChecklistService`, `WorkOrderReviewService`,
`WorkOrderEvidenceController`); duyệt / trả lại trong `WorkOrderService`.

## Việc cho frontend

- App Staff: chụp ảnh bằng camera (`<input type="file" accept="image/*" capture="environment">`), chọn phase, checklist, nút
  **"Gửi duyệt"**, hiển thị lỗi `EVIDENCE_INCOMPLETE` theo `fieldErrors`, lý do trả lại (`reviewNote`).
- Web Admin: danh sách `status=PENDING_REVIEW`, màn hình duyệt (`GET /review`), nút Duyệt / Trả lại (gửi `version`).
- Trạng thái `PENDING_REVIEW` mới trong mọi bộ lọc / nhãn work order.

## Kiểm thử

`WorkOrderEvidenceIntegrationTest` (ảnh, giới hạn, checklist, quy tắc gửi duyệt, duyệt / trả lại, Admin tự duyệt, flags, lịch bảo trì,
nhắc duyệt, màn hình duyệt), `WorkOrderEvidenceAzuriteIntegrationTest` (ảnh thật trong Azurite, chỉ đọc qua URL ký). Các suite work order /
nạp hàng / lịch bảo trì cũ chạy với số ảnh tối thiểu 0 (profile test) và thêm bước duyệt.
