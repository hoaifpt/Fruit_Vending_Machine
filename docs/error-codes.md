# Mã lỗi ổn định — Issue #147

Mọi phản hồi lỗi của backend (handler MVC, Spring Security 401/403, rate limiter 429, webhook) có cùng một dạng:

```json
{
  "timestamp": "2026-12-15T15:10:00Z",
  "status": 400,
  "error": "Bad Request",
  "code": "EXCEEDS_FREE_SPACE",
  "message": "EXCEEDS_FREE_SPACE: plannedQuantity 5 exceeds the free space 3 of slot A (capacity 8, 5 bowl(s) staying); …",
  "params": { "free": 3, "capacity": 8, "staying": 5, "slotCode": "A" },
  "path": "/api/v1/work-orders/…/restock-lines",
  "fieldErrors": [
    { "field": "plannedQuantity", "code": "EXCEEDS_FREE_SPACE", "params": { "free": 3, "capacity": 8, "staying": 5, "slotCode": "A" },
      "message": "plannedQuantity 5 exceeds the free space 3 …" }
  ]
}
```

- `code`: luôn có. Danh sách đầy đủ và mô tả: `components.schemas.ErrorCode` trong `api-contract/api.yaml` (`x-enum-descriptions`).
- `params`: giá trị để dựng câu (bỏ khi rỗng). Không bao giờ chứa bí mật, token, email người khác hay tên ràng buộc DB.
- `fieldErrors`: danh sách (bỏ khi rỗng), mỗi phần tử có `field`, `code`, `params?`, `message`.
- `message`: tiếng Anh cho log / dev, có thể đổi chữ; frontend **không** so khớp chữ nữa.

## Mã đến từ đâu

1. Exception có mã rõ ràng (`ErrorCode`) và params.
2. Nếu không: tiền tố `CODE:` của message (giữ nguyên trong message) — mọi 409 cũ có mã ngay.
3. Nếu không: mặc định theo status — 400 `BAD_REQUEST`, 401 `UNAUTHORIZED`, 403 `FORBIDDEN`, 404 `NOT_FOUND`, 405 `METHOD_NOT_ALLOWED`,
   409 `CONFLICT`, 410 `GONE`, 413 `PAYLOAD_TOO_LARGE`, 415 `UNSUPPORTED_MEDIA_TYPE`, 429 `TOO_MANY_REQUESTS`, 500 `INTERNAL_ERROR`,
   502 `PAYMENT_PROVIDER_ERROR`, 503 `STORAGE_UNAVAILABLE`.

## Lỗi kiểm tra dữ liệu (400)

Mã cấp trên `VALIDATION_FAILED`; mỗi trường:

| Nguồn | Mã trường | params |
|---|---|---|
| `@NotNull`, `@NotBlank`, `@NotEmpty`, thiếu query / multipart part | `REQUIRED` | – |
| `@Size` quá dài / quá ngắn | `TOO_LONG` / `TOO_SHORT` | `max` / `min` |
| `@Min`, `@DecimalMin` / `@Max`, `@DecimalMax` | `MIN` / `MAX` | `min` / `max` |
| `@Positive`, `@PositiveOrZero` | `POSITIVE` | – |
| `@Email` / `@Pattern` / `@Digits` | `EMAIL` / `PATTERN` / `DECIMAL_PLACES` | – / – / `integer`, `fraction` |
| UUID sai (path, query, body) | `INVALID_ID` | – |
| enum / số sai | `INVALID_VALUE` | `allowed` cho enum |
| mật khẩu sai chính sách | `PASSWORD_POLICY` | `minLength`, `maxBytes` |

Trường JSON lạ: mã cấp trên và mã trường `UNKNOWN_FIELD` (`params.field`). Body hỏng / thiếu: `MALFORMED_BODY`.
Trùng giá trị duy nhất (sku, batchCode, email, mã máy, mã ngăn): 409 `DUPLICATE` với `params.field` (hoặc `fieldErrors` khi bắt ở DB).

## Thay đổi phá vỡ (breaking)

- `fieldErrors` đổi từ object `{field: message}` sang danh sách.
- Chi tiết của 409 (ví dụ `KIOSK_ORDER_IN_PROGRESS` → `orderId`, `status`; `REMOVAL_RESULT_REQUIRED` → `taskId`; `GATES_OPEN`,
  `COLUMN_OPEN`, `HEAD_NOT_READY`, `EVIDENCE_INCOMPLETE` → mô tả từng vấn đề) nay nằm trong `params`, không còn trong `fieldErrors`.
- Issue #170: `EVIDENCE_INCOMPLETE` còn có `fieldErrors` dạng item: `{field: "checklist", code: CHECKLIST_INCOMPLETE | CHECKLIST_PHOTO_REQUIRED,
  params: {items: [nhãn…]}}`, cho mọi phiếu có checklist (mọi nguồn, mọi loại). `TASKS_INCOMPLETE` có `params.tasks`
  `[{taskId, slotCode, type, remaining}]`.
- Mã là hợp đồng: đổi tên / bỏ một mã là breaking change và phải ghi trong issue.
