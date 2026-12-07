# Lệnh bảo trì từ xa (issue #64)

Khi máy ở `MAINTENANCE` (ngừng bán, cảm biến IR rảnh), Staff/Admin điều khiển cổng của từng cột từ portal; Admin gửi `RESET` để xóa
lỗi bộ điều khiển. **Tồn kho chỉ đổi sau khi máy xác nhận đã làm** (`*_COMPLETED`) hoặc khi Staff đối soát `DONE`.

```text
Portal ── POST lệnh ──> backend: máy MAINTENANCE + online, không lệnh nào đang chạy, đầu cột hợp lệ
            ↓ maintenance_commands (PENDING), commandId MC-…
dispatcher (1 lệnh / máy) ── MQTT commands ──> ESP32
            ← ACCEPTED / REJECTED / COMPLETED / ABORTED
COMPLETED → tồn kho (REMOVE) / cờ cổng nạp; ABORTED hoặc quá giờ sau ACCEPTED → NEEDS_RECONCILIATION (Staff xác nhận)
```

Hợp đồng MQTT (payload, chu trình cổng, event): [api-contract/mqtt-contract.md](../api-contract/mqtt-contract.md) §3.2, §3.3, §4.1.

## Thao tác

| `operation` | Máy làm | Khi COMPLETED |
| --- | --- | --- |
| `REMOVE_ITEM` | mở cổng dưới ~1,2 s → đóng → mở cổng trên (hộp kế tiếp xuống) → đóng | **chỉ** hộp đầu cột lúc tạo lệnh → `REMOVED`, một lịch sử `REMOVE`; nếu đầu cột đã đổi → không bỏ gì, `NEEDS_RECONCILIATION` (`HEAD_CHANGED`) |
| `EMPTY_COLUMN` (#91) | mở cổng dưới → mở cổng trên → dừng, **cả hai giữ mở** | `columnOpen = true`; **không đổi tồn kho** |
| `CLOSE_COLUMN` (#91) | đóng cổng trên → đóng cổng dưới → dừng; báo `bowlCount` | mọi hộp `AVAILABLE`/`EXPIRED`/`DISPENSE_FAILED` của cột → `REMOVED` (lý do/ghi chú lấy từ EMPTY_COLUMN), `removedCount`, `bowlCount`; `columnOpen = false`, `refillGateOpen = false` |
| `OPEN_REFILL` | mở cổng trên và giữ mở | `refillGateOpen = true`: cột không bán, không thể đặt ACTIVE |
| `CLOSE_REFILL` | đóng cổng trên | `refillGateOpen = false` |
| `RESET` (Admin) | xóa FAULT (firmware chưa có) | không đổi gì; `FAULT_CLEARED` đóng cảnh báo CONTROLLER_FAULT; máy vẫn MAINTENANCE |

Không bao giờ: xóa hộp, giảm số lượng lô, đổi trạng thái máy/cột, đổi đơn hàng hay hoàn tiền (bỏ hộp `DISPENSE_FAILED` không động
vào đơn). LOW_STOCK / PRODUCT_EXPIRED được health check (#58) tính lại ở lần chạy sau.

## Xả cột hai bước (issue #91)

```text
Staff "Xả cột"           → EMPTY_COLUMN (reason bắt buộc): mở dưới → mở trên, giữ mở → COMPLETED → columnOpen = true (tồn kho chưa đổi)
Staff lấy hết tô, kiểm tra cột
Staff "Hoàn thành xả tô" → CLOSE_COLUMN (không gửi reason/note): đóng trên → đóng dưới → COMPLETED (+ bowlCount)
                           → mọi hộp vật lý của cột REMOVED (reference = lệnh CLOSE_COLUMN), columnOpen = false
```

- `CLOSE_COLUMN` có `parentCommandId` = EMPTY_COLUMN mà nó kết thúc; `reason`, `note` thừa hưởng từ lệnh đó (gửi kèm → 400). Nếu cột
  chỉ được BOOT báo đang mở mà không có EMPTY_COLUMN nào → `reason` bắt buộc, `parentCommandId = null`.
- Được tạo khi cột đang mở, hoặc để **đóng an toàn** sau một EMPTY_COLUMN đã ACCEPTED nhưng kết quả không chắc (ABORTED, quá giờ,
  đối soát NOT_DONE) mà chưa có CLOSE_COLUMN nào thành công; ngoài ra → 409 `COLUMN_NOT_OPEN`.
- `bowlCount` ≠ `removedCount` → `bowlCountMismatch = true` trên lệnh (hiện ở màn duyệt work order), **không chặn** (tô chồng có thể
  qua cảm biến như một).
- Trong khi **bất kỳ cột nào** của máy đang mở (dùng chung cảm biến): mọi lệnh khác (cả cột kia) → 409 `COLUMN_OPEN`; cột không bán
  (catalog, chọn đầu cột); không kích hoạt được cột hay máy (409 `COLUMN_OPEN`); nộp work order → 409 `COLUMN_OPEN`; hủy work order
  được nhưng response có `columnOpen: ["A"]` (cảnh báo); dispense không được gửi. Firmware cũng từ chối với lý do `COLUMN_OPEN`
  (lệnh bảo trì → FAILED, không gửi lại; DISPENSE → thất bại an toàn, máy MAINTENANCE).
- Không bao giờ tự đóng. Cột mở quá `COLUMN_OPEN_REMINDER_AFTER` (PT15M) → health check gửi **một** thông báo cho người được giao
  work order của EMPTY_COLUMN và người có `WORK_ORDER_MANAGE` (`machine_slots.column_open_reminded_at` đánh dấu).
- `BOOT` có `details.openColumns`: cột được liệt kê mà backend coi là đóng → mở (WARN, lịch sử máy `BACKEND_COLUMN_OPEN_AT_BOOT`);
  cột backend coi là mở mà máy báo đóng → vẫn mở (chỉ kết quả CLOSE_COLUMN mới đóng); firmware cũ không có trường → không đổi gì.

| Kết quả không chắc | Xử lý |
| --- | --- |
| EMPTY_COLUMN ABORTED / quá giờ sau ACCEPTED | `NEEDS_RECONCILIATION`, `columnOpen` giữ nguyên; DONE → cột mở; NOT_DONE → giữ nguyên; CLOSE_COLUMN vẫn được |
| CLOSE_COLUMN ABORTED / quá giờ sau ACCEPTED | `NEEDS_RECONCILIATION`, cột vẫn tính là mở; DONE → áp dụng hiệu ứng đóng (bỏ tồn kho); NOT_DONE → vẫn mở; gửi CLOSE_COLUMN lại được |
| COMPLETED trùng / muộn | áp dụng một lần (khóa hàng lệnh); EMPTY_COLUMN COMPLETED muộn sau khi cột đã đóng không mở lại cột |

## Điều kiện tạo lệnh (kiểm tra dưới khóa)

Thứ tự khóa: khóa lệnh của máy (chung với dispense) → Machine → Slot → hộp đầu cột.

| Điều kiện | Lỗi |
| --- | --- |
| Máy tồn tại, cột thuộc máy | 404 |
| Máy `MAINTENANCE` | 409 `MACHINE_NOT_IN_MAINTENANCE` |
| Không có lệnh bảo trì chưa xong / lệnh dispense đang chạy (SENT, ACKNOWLEDGED) | 409 `MACHINE_COMMAND_IN_PROGRESS` |
| Máy ONLINE (#53) | 409 `MACHINE_OFFLINE` |
| Cột không có hộp `RESERVED` | 409 `SLOT_HAS_RESERVED_ITEM` |
| `REMOVE_ITEM`: có đầu cột; đầu cột là `AVAILABLE`/`EXPIRED`/`DISPENSE_FAILED`; `inventoryItemId` (nếu gửi) = đầu cột; cổng nạp đóng | 409 `SLOT_EMPTY` / `HEAD_NOT_REMOVABLE` / `NOT_HEAD_ITEM` / `REFILL_GATE_OPEN` |
| Mọi thao tác trừ `CLOSE_COLUMN`: không cột nào của máy đang mở (#91) | 409 `COLUMN_OPEN` |
| `EMPTY_COLUMN`: cột có hộp; cổng nạp đóng | 409 `SLOT_EMPTY` / `REFILL_GATE_OPEN` |
| `CLOSE_COLUMN`: cột đang mở, hoặc EMPTY_COLUMN gần nhất đã ACCEPTED mà kết quả không chắc (#91) | 409 `COLUMN_NOT_OPEN` |
| `OPEN_REFILL`: cổng nạp đang đóng | 409 `REFILL_GATE_OPEN` |
| `CLOSE_REFILL`: luôn được (để khôi phục) | — |

Thông báo 409 bắt đầu bằng mã (`MACHINE_OFFLINE: …`). `reason` bắt buộc cho `REMOVE_ITEM` và `EMPTY_COLUMN` (`EXPIRED`, `DAMAGED`,
`DISPENSE_FAILED`, `RESTOCK`, `INSPECTION`, `OTHER` + `note`); `CLOSE_COLUMN` thừa hưởng từ EMPTY_COLUMN; không dùng cho thao tác khác.

Header `Idempotency-Key` bắt buộc (8–64 ký tự `[A-Za-z0-9_-]`): cùng key + cùng body → 200 với lệnh cũ; cùng key, body khác → 409
`IDEMPOTENCY_KEY_REUSED`.

Dispense cũng chờ khi máy có lệnh bảo trì chưa xong, nên hai loại lệnh không bao giờ chạy chồng nhau.

## Vòng đời

```text
PENDING ──gửi──> SENT ──ACCEPTED──> ACCEPTED ──COMPLETED──> COMPLETED
   │               │                   └─ ABORTED / quá 90 s ──> NEEDS_RECONCILIATION ──đối soát──> RECONCILED
   │               ├─ REJECTED BUSY / trạng thái bận ──> vẫn SENT, gửi lại cùng mã mỗi 5 s
   │               ├─ REJECTED CONTROLLER_FAULT / state FAULT ──> FAILED
   │               ├─ REJECTED INVALID_* / UNSUPPORTED_SCHEMA ──> FAILED + log ERROR (lỗi backend)
   │               └─ không ACCEPTED trong 30 s từ lúc tạo ──> FAILED (ACCEPT_TIMEOUT)
   └─ máy offline / broker mất kết nối ──> vẫn PENDING cho tới ACCEPT_TIMEOUT
```

- `RESET`: `RESET_ACCEPTED` → `COMPLETED` ngay (RESET không có COMPLETED).
- ACCEPTED sau khi đã FAILED vì ACCEPT_TIMEOUT → `NEEDS_RECONCILIATION` (máy có thể đang chạy).
- COMPLETED muộn (sau FAILED / NEEDS_RECONCILIATION) → áp dụng một lần, `COMPLETED`.
- COMPLETED lặp lại, event sai loại lệnh (ví dụ `EMPTY_COLUMN_COMPLETED` cho lệnh REMOVE_ITEM), mã lạ, máy khác → bỏ qua (vẫn
  ghi lịch sử máy #56).
- REJECTED `COLUMN_OPEN` (#91) → FAILED (`COLUMN_OPEN`), không gửi lại, log WARN.
- Cấu hình: `MAINT_CMD_RESEND` (PT5S), `MAINT_CMD_ACCEPT_TIMEOUT` (PT30S), `MAINT_CMD_COMPLETE_TIMEOUT` (PT90S),
  `COLUMN_OPEN_REMINDER_AFTER` (PT15M, #91); dispatcher 1 s.

## Đối soát

`POST /api/v1/maintenance-commands/{id}/reconcile` `{ "outcome": "DONE" | "NOT_DONE", "note": "…" }` — chỉ cho lệnh
`NEEDS_RECONCILIATION` (không áp dụng cho RESET).

- `DONE`: áp dụng hiệu ứng như COMPLETED (cùng kiểm tra; 409 `EFFECT_NOT_POSSIBLE` nếu đầu cột không còn là hộp mục tiêu).
- `NOT_DONE`: không đổi tồn kho.
- Cả hai: `RECONCILED`, người/giờ đối soát, một dòng `audit_logs` `MAINTENANCE_COMMAND_RECONCILED`; lần thứ hai → 409 `NOT_RECONCILABLE`.

## API

| Method | Endpoint | Quyền |
| --- | --- | --- |
| `POST` | `/api/v1/machines/{machineId}/slots/{slotId}/maintenance-commands` | `MAINTENANCE_COMMAND_EXECUTE` (chỉ STAFF, kèm work order, #89) |
| `POST` | `/api/v1/machines/{machineId}/reset` | `MACHINE_RESET` (ADMIN) |
| `GET` | `/api/v1/maintenance-commands` (machineId, slotId, operation, status, from, to; mới nhất trước) | `MAINTENANCE_COMMAND_READ` (ADMIN, STAFF) |
| `GET` | `/api/v1/maintenance-commands/{id}` | `MAINTENANCE_COMMAND_READ` |
| `POST` | `/api/v1/maintenance-commands/{id}/reconcile` | `MAINTENANCE_COMMAND_EXECUTE` (chỉ STAFF, #89) |

Response 201 trả lệnh ở `PENDING`; lệnh được gửi ngay sau commit (theo dõi `status` qua GET). Response của slot có thêm
`refillGateOpen` và `columnOpen` (#91); response của lệnh có thêm `parentCommandId`, `bowlCount`, `bowlCountMismatch` (#91). Swagger tag `Maintenance Commands`, hợp đồng `api-contract/api.yaml`.

## Database (V19, V31)

`maintenance_commands` (một lệnh chưa xong mỗi máy bằng partial unique index), `machine_slots.refill_gate_open`, quyền
`MAINTENANCE_COMMAND_READ`, `MAINTENANCE_COMMAND_EXECUTE`, `MACHINE_RESET`. V31 (#91): `machine_slots.column_open`,
`column_opened_at`, `column_open_reminded_at`; `maintenance_commands.parent_command_id`, `bowl_count`; operation thêm `CLOSE_COLUMN`. Chi tiết: [database-migration.md](database-migration.md).

## Kiểm thử

`MaintenanceCommandIntegrationTest` (transport ghi lại lệnh, clock điều khiển được, PostgreSQL thật: schema, điều kiện tạo,
idempotency, quyền, vòng đời, hết giờ, hiệu ứng, dispense chờ, đối soát, RESET) và `MaintenanceCommandDocumentationTest`.

## Chỉ Staff, theo work order được giao (issue #89)

Thao tác vật lý trên cột (REMOVE_ITEM, EMPTY_COLUMN, CLOSE_COLUMN, OPEN_REFILL, CLOSE_REFILL, rút hộp bằng tay `POST /api/v1/inventory/{id}/remove`,
đối soát) là việc của Staff: chỉ **người được giao** một work order **IN_PROGRESS** của chính máy đó mới làm được. Admin lập và giao
work order nhưng không thao tác cột qua bất kỳ đường nào (V30 bỏ `MAINTENANCE_COMMAND_EXECUTE` khỏi ADMIN; API quản lý quyền từ chối
cấp `MAINTENANCE_COMMAND_EXECUTE` / `INVENTORY_REMOVE_EXECUTE` cho role ADMIN → 400 `ADMIN_CANNOT_OPERATE_MACHINE`). RESET vẫn là của
Admin (`MACHINE_RESET`); đọc lệnh (`MAINTENANCE_COMMAND_READ`) không đổi.

| Kiểm tra (`ColumnOperationGuard`) | Lỗi |
| --- | --- |
| người gọi có quyền của đường đó | 403 |
| có `workOrderId` | 400 `WORK_ORDER_REQUIRED` |
| work order tồn tại và người gọi **là người được giao** (không có ngoại lệ `WORK_ORDER_MANAGE`) | 404 |
| work order cùng máy | 409 `WORK_ORDER_OTHER_MACHINE` |
| work order `IN_PROGRESS` | 409 `WORK_ORDER_NOT_IN_PROGRESS` |

Sau đó là các kiểm tra cũ (máy MAINTENANCE, online, slot, tô đầu cột, cửa nạp, một lệnh chưa xong mỗi máy, idempotency). Lệnh lưu
`work_order_id`; cùng `Idempotency-Key` với `workOrderId` khác → 409 `IDEMPOTENCY_KEY_REUSED`.

Đối soát: lệnh gắn work order chỉ do người được giao work order đó đối soát, khi work order IN_PROGRESS hoặc PENDING_REVIEW (người
khác → 404, trạng thái khác → 409 `WORK_ORDER_NOT_IN_PROGRESS`). Lệnh cũ không có work order, hoặc work order đã DONE / CANCELLED (lệnh
chưa xong vẫn chạy tiếp khi work order bị hủy): bất kỳ ai có `MAINTENANCE_COMMAND_EXECUTE`. Dùng khi xả tô cũ trong lúc nạp hàng;
số tô đã bỏ hiện trong `GET /api/v1/work-orders/{id}/restock` ([restock.md](restock.md)).

## Theo task của work order (issue #93)

Từ #93 mọi lệnh cột (trừ `CLOSE_COLUMN` khi cột đang mở và `CLOSE_REFILL`) phải thuộc một task OPEN của work order trên đúng cột
(409 `OPERATION_NOT_IN_TASKS`); `reason` được suy ra từ task (gửi khác → 400 `REASON_MISMATCH`; `REMOVE_DAMAGED` cần `note`),
`taskId` tùy chọn khi nhiều task phù hợp; response có `taskId`. Work order có trước #93 giữ luật cũ. Chi tiết:
[work-orders.md](work-orders.md#việc-theo-cột-issue-93).

