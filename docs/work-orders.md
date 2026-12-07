# Work order (issue #66)

Một mô hình chung cho mọi việc Staff làm tại máy: **RESTOCK** (nạp hàng), **MAINTENANCE** (bảo trì), **INCIDENT** (sự cố). Work order
do Admin, hệ thống (cảnh báo, lịch bảo trì) hoặc khách báo lỗi tạo ra, được giao cho Staff, thực hiện và đóng với kết quả.

```text
Admin (hoặc cảnh báo / lịch / khách) tạo WO-20261113-K7QF
        ↓ giao việc → Staff nhận thông báo, thấy trong "Việc của tôi"
        ↓ bắt đầu   → máy MAINTENANCE (kiosk ngừng bán)
Staff làm việc tại máy (lệnh bảo trì #64, nạp hàng 4.4)
        ↓ hoàn thành với kết quả → cảnh báo liên kết được đóng
Admin kiểm tra máy → kích hoạt lại (API trạng thái máy có sẵn)
```

Phần riêng của từng loại sẽ gắn sau: 4.4 dòng nạp hàng (qua `WorkOrderCompletionCheck`), 4.5 lịch bảo trì và 5.2 báo lỗi của khách
(qua `WorkOrderService.createBySystem`, nguồn `SCHEDULE` / `CUSTOMER_REPORT`).

## Vòng đời

```text
OPEN ──giao──> ASSIGNED ──bắt đầu──> IN_PROGRESS ──gửi duyệt──> PENDING_REVIEW ──duyệt──> DONE
  ↑  ←─bỏ giao──┘                        │   ↑ ←────── trả lại ──────┘
  │                                      │ (giao lại: vẫn IN_PROGRESS)
  └───────────── hủy (có lý do) từ mọi trạng thái chưa xong ──> CANCELLED
```

Issue #82: "hoàn thành" là **gửi duyệt** kèm ảnh và checklist; Admin duyệt (DONE) hoặc trả lại. Chi tiết:
[work-order-evidence.md](work-order-evidence.md).

| Hành động | Từ | Sang | Ai | Ghi chú |
| --- | --- | --- | --- | --- |
| tạo | — | OPEN / ASSIGNED | `WORK_ORDER_MANAGE`, hệ thống | nguồn MANUAL qua API; có người nhận thì ASSIGNED và báo cho họ |
| giao / giao lại | OPEN, ASSIGNED, IN_PROGRESS | ASSIGNED (IN_PROGRESS giữ nguyên) | MANAGE | người nhận phải ACTIVE và có `WORK_ORDER_EXECUTE` (không thì 400) |
| bỏ giao | ASSIGNED | OPEN | MANAGE | |
| bắt đầu | ASSIGNED | IN_PROGRESS | người được giao hoặc Admin | dừng máy (bên dưới); bắt đầu lại → 200 không đổi |
| ghi chú | chưa xong | — | người được giao hoặc Admin | |
| gửi duyệt (`/complete`) | IN_PROGRESS | PENDING_REVIEW (Admin tự làm: DONE) | người được giao hoặc Admin | `resultNote` bắt buộc; không còn lệnh bảo trì chưa xong; đủ bằng chứng (#82) |
| duyệt | PENDING_REVIEW | DONE | `WORK_ORDER_REVIEW` | đóng cảnh báo liên kết, health check nạp hàng, hạn bảo trì kế tiếp |
| trả lại | PENDING_REVIEW | IN_PROGRESS | `WORK_ORDER_REVIEW` | lý do bắt buộc; cần ảnh tại máy mới |
| hủy | chưa xong | CANCELLED | MANAGE | `reason` bắt buộc; trạng thái máy không đổi |
| sửa (title, description, priority, dueAt) | chưa xong | — | MANAGE | đổi `dueAt` thì thông báo quá hạn được bật lại |

- Chuyển trạng thái khác → 409 `INVALID_WORK_ORDER_TRANSITION`; DONE và CANCELLED là cuối.
- Sửa, giao, bỏ giao, hủy cần `version` (lấy từ lần đọc gần nhất); cũ → 409 `STALE_VERSION`.
- Mỗi hành động ghi đúng một dòng lịch sử `work_order_events` (người làm, trạng thái trước/sau, ghi chú, chi tiết); bảng chỉ thêm, trigger
  chặn sửa/xóa. `GET /api/v1/work-orders/{id}/events`.

## Dừng máy khi bắt đầu

`RESTOCK`, `MAINTENANCE` luôn dừng máy; `INCIDENT` chỉ khi gửi `{"stopMachine": true}` (sự cố chỉ cần hoàn tiền thì không dừng).

| Kiểm tra (khóa Machine trước WorkOrder) | Lỗi |
| --- | --- |
| máy INACTIVE | 409 `MACHINE_INACTIVE` |
| còn đơn PENDING_PAYMENT / PAID / DISPENSING (khi cần dừng máy) | 409 `MACHINE_HAS_ACTIVE_ORDERS` — chờ tối đa 5 phút giữ chỗ |
| còn lệnh dispense chưa xong (khi cần dừng máy) | 409 `MACHINE_COMMAND_IN_PROGRESS` |

Máy ACTIVE → MAINTENANCE (đã MAINTENANCE thì giữ nguyên), ghi audit `MACHINE_MAINTENANCE_AUTO` và lịch sử máy với lý do
`WORK_ORDER WO-…`. Admin kích hoạt lại máy (API trạng thái máy) bị từ chối khi máy còn work order IN_PROGRESS hoặc PENDING_REVIEW: 409
`WORK_ORDER_IN_PROGRESS`.

## Thao tác cột (issue #89)

Rút tô, xả cột, mở / đóng cửa nạp, rút hộp bằng tay và đối soát lệnh chỉ làm được bởi **Staff là người được giao** work order
**IN_PROGRESS** của chính máy đó ([maintenance-commands.md](maintenance-commands.md#chỉ-staff-theo-work-order-được-giao-issue-89)). Work
order RESTOCK / MAINTENANCE / INCIDENT vẫn giao được cho Admin, nhưng Admin không thao tác cột được: response work order có
`canOperateMachine` (`false` khi người được giao không có `MAINTENANCE_COMMAND_EXECUTE`, `null` khi chưa giao) để FE cảnh báo khi giao.

## Cảnh báo

- **Tự động** (cảnh báo làm máy dừng bán): khi một cảnh báo mới khiến máy vào `MAINTENANCE` — nhả hàng thất bại không rõ kết quả
  (hộp `DISPENSE_FAILED`, ví dụ tô không rơi `NO_BOWL_DETECTED`) hoặc bị từ chối `CONTROLLER_FAULT`, nhiều tô rơi, lỗi phần cứng
  `SERVO_INIT_FAILED` / `GATE_POSITION_UNKNOWN` / `CONTROLLER_FAULT` / `IR_SENSOR_*`, nhiệt độ vượt ngưỡng — hệ thống mở ngay một work order
  MAINTENANCE nguồn ALERT (created_by NULL, chưa giao, ưu tiên theo mức cảnh báo, thông báo cho người có `WORK_ORDER_MANAGE`) và liên kết
  cảnh báo; cảnh báo vẫn OPEN. Nếu máy đã có work order MAINTENANCE nguồn ALERT đang OPEN / ASSIGNED / IN_PROGRESS thì cảnh báo mới được
  gắn vào đó (ghi chú hệ thống, nâng ưu tiên nếu cao hơn) thay vì tạo phiếu thứ hai; phiếu đang PENDING_REVIEW không nhận thêm. Các cảnh
  báo khác (hết hàng, sắp hết hạn, mất kết nối, cảm biến nhiệt độ, lỗi nhả hàng đã trả hộp…) vẫn do Admin tạo phiếu.
- `POST /api/v1/alerts/{alertId}/work-orders` (`WORK_ORDER_MANAGE`, body tùy chọn): nguồn ALERT, máy của cảnh báo, liên kết cảnh báo;
  cảnh báo OPEN → ACKNOWLEDGED. Mặc định: LOW_STOCK / PRODUCT_* → RESTOCK, còn lại MAINTENANCE; tiêu đề lấy từ cảnh báo; ưu tiên
  CRITICAL → URGENT, WARNING → HIGH, INFO → NORMAL.
- Cảnh báo đã RESOLVED → 409 `ALERT_RESOLVED`; đã có work order chưa xong xử lý → 409 `ALERT_ALREADY_HANDLED` (thông báo nêu mã WO).
- `POST /api/v1/work-orders/{id}/alerts` liên kết thêm cảnh báo cùng máy (máy khác → 400); `DELETE …/alerts/{alertId}` bỏ liên kết
  (không được khi đã DONE / CANCELLED).
- Gửi duyệt với `resolveLinkedAlerts` (mặc định true): khi được **duyệt**, cảnh báo OPEN/ACKNOWLEDGED → RESOLVED bởi người duyệt, ghi chú
  `Resolved by WO-…`. Cảnh báo theo trạng thái mà điều kiện vẫn còn sẽ mở lại ở lần health check sau (#58).
- Response cảnh báo có `workOrderId` / `workOrderCode` của work order chưa xong đang xử lý nó.

## Thông báo và quá hạn

Bảng `notifications` (#58) có thêm `work_order_id`; response thông báo có `workOrderId`. Tạo sau khi commit, lỗi không làm hỏng work order.

| Sự kiện | Người nhận |
| --- | --- |
| giao việc | người được giao |
| hệ thống tạo, chưa giao | mọi user ACTIVE có `WORK_ORDER_MANAGE` |
| duyệt / hủy | người tạo (nếu là user) và người được giao, trừ người vừa làm |
| gửi duyệt, chờ duyệt > 24 giờ (#82) | người có `WORK_ORDER_REVIEW` |
| trả lại (#82) | người được giao |
| quá hạn (job 5 phút, mỗi lần hẹn một lần) | người được giao, hoặc người quản lý nếu chưa giao; ghi sự kiện OVERDUE |

## Quyền

| Permission | ADMIN | STAFF | Dùng cho |
| --- | :-: | :-: | --- |
| `WORK_ORDER_READ_ALL` | ✓ | | `GET /api/v1/work-orders` (lọc status lặp lại, type, source, machineId, assigneeId, priority, overdue, from/to) |
| `WORK_ORDER_READ_ASSIGNED` | ✓ | ✓ | `GET /me`, `GET /{id}`, `GET /{id}/events` — không có READ_ALL thì việc của người khác là 404 |
| `WORK_ORDER_MANAGE` | ✓ | | tạo, sửa, giao, bỏ giao, hủy, liên kết cảnh báo, tạo từ cảnh báo |
| `WORK_ORDER_EXECUTE` | ✓ | ✓ | bắt đầu, ghi chú, ảnh, tick checklist, gửi duyệt (STAFF chỉ việc của mình) |
| `WORK_ORDER_REVIEW` (#82) | ✓ | | duyệt, trả lại, màn hình duyệt |

ADMIN có cả `WORK_ORDER_READ_ASSIGNED` (khác bản phác thảo của issue): mỗi endpoint chỉ cần một permission, nên "việc của tôi" và
chi tiết dùng chung một quyền cho mọi người có thể được giao việc; READ_ALL mở rộng thêm toàn bộ danh sách.

Danh sách sắp theo ưu tiên (URGENT trước), rồi hạn (không có hạn cuối cùng), rồi cũ trước; phân trang trong DB (size 1–100).

## Database (V20)

`work_orders` (CHECK: OPEN không có người nhận, ASSIGNED/IN_PROGRESS/DONE phải có; DONE cần completed_at/by và result_note;
CANCELLED cần cancelled_at và cancel_reason; mã `WO-yyyyMMdd-XXXX` theo ngày kinh doanh), `work_order_alerts`, `work_order_events`
(chỉ thêm), `notifications.work_order_id`, bốn permission. Chi tiết: [database-migration.md](database-migration.md).

## Kiểm thử

`WorkOrderIntegrationTest` (schema, vòng đời, dừng máy, cảnh báo, thông báo, quá hạn, quyền) và `WorkOrderDocumentationTest`.

## Nạp hàng (issue #68)

RESTOCK dùng các điểm mở rộng: dòng nạp gửi khi tạo (`WorkOrderCreationExtension`), không bắt đầu khi chưa có dòng (`WorkOrderStartCheck`),
hoàn thành cần planned = loaded hoặc lý do và cổng nạp đóng (`WorkOrderCompletionCheck`, request thêm `lineVariances`), chi tiết có
`restockSummary` (`WorkOrderSummaryProvider`). Xem [restock.md](restock.md).

## Bảo trì định kỳ (issue #70)

Work order nguồn `SCHEDULE` chỉ được tạo từ kế hoạch bảo trì (`createScheduled`, có `maintenancePlan` và `scheduledFor`); `createBySystem`
dùng cho `ALERT` / `CUSTOMER_REPORT`. Hoàn thành / hủy phát `WorkOrderCompletedEvent` / `WorkOrderCancelledEvent` để kế hoạch tính hạn kế.
Xem [maintenance-plans.md](maintenance-plans.md).

## Phản ánh của khách (issue #74)

Work order INCIDENT nguồn `CUSTOMER_REPORT` được tạo từ phản ánh công khai (`createBySystem`), hoặc nhận thêm phản ánh qua sự kiện NOTE
hệ thống (`recordSystemNote`, actor null). Response có `linkedReports` (mã, loại, verdict, trạng thái; không có liên hệ).
Xem [customer-reports.md](customer-reports.md).

## Việc theo cột (issue #93)

Mỗi work order liệt kê **chính xác việc nào trên cột nào** Staff được làm. Admin thêm task khi lập (hoặc trước khi nộp duyệt);
Staff thấy danh sách task kèm tiến độ và chỉ các nút sẽ thành công; mọi thao tác cột phải thuộc một task của đúng cột đó, và lý do
bỏ tô lấy từ task.

| Task | Phạm vi | Cho phép | Lý do ghi | Tự DONE khi |
| --- | --- | --- | --- | --- |
| `REMOVE_EXPIRED` | tô hết hạn (EXPIRED, hoặc AVAILABLE quá hạn lô) | `REMOVE_ITEM` khi đầu cột hết hạn; rút tay tô hết hạn | `EXPIRED` | cột không còn tô hết hạn |
| `REMOVE_JAMMED` | tô DISPENSE_FAILED | `REMOVE_ITEM` khi đầu cột DISPENSE_FAILED; rút tay | `DISPENSE_FAILED` | không còn tô DISPENSE_FAILED |
| `REMOVE_DAMAGED` | tô Staff thấy hỏng | `REMOVE_ITEM` (đầu cột bất kỳ trừ RESERVED); rút tay; **bắt buộc note** | `DAMAGED` | không tự động, Staff bấm xong |
| `EMPTY_COLUMN` | mọi tô vật lý | `EMPTY_COLUMN` + `CLOSE_COLUMN`; rút tay tô bất kỳ | `RESTOCK` (work order RESTOCK) / `INSPECTION` | cột rỗng và đã đóng |
| `GATE_SERVICE` | không đổi tồn kho | `OPEN_REFILL`, `CLOSE_REFILL` | — | Staff bấm xong khi cổng đã đóng |

- Luôn được (an toàn, không cần task): `CLOSE_COLUMN` khi cột đang mở, `CLOSE_REFILL`. Dòng nạp hàng (RESTOCK line) trên một cột cũng
  cho phép `OPEN_REFILL` / `CLOSE_REFILL` của cột đó.
- Không có task phù hợp → 409 `OPERATION_NOT_IN_TASKS` (thông báo liệt kê các task của cột). Gửi `reason` khác lý do của task → 400
  `REASON_MISMATCH`; `REMOVE_DAMAGED` thiếu note → 400 `NOTE_REQUIRED`. Khi nhiều task phù hợp có thể gửi `taskId`.
- Lệnh và lần rút tay gắn task (`maintenance_commands.task_id`; lịch sử rút tay `reference_id` = task). Tô bỏ được cộng vào
  `removedCount` của task đúng một lần; sau mọi thay đổi tồn kho / cột / cổng của một cột, task OPEN của cột đó (work order
  IN_PROGRESS) đạt điều kiện thì tự DONE (`doneBy = null`, sự kiện `TASK_DONE` không có người làm).
- Work order **đã tồn tại trước #93** (chưa xong lúc chạy V32) có `legacyColumnScope = true`: giữ luật cũ (#89), không cần task, Staff tự
  chọn lý do.

| Method | Endpoint | Quyền / luật |
| --- | --- | --- |
| `GET` | `/api/v1/work-orders/{id}/tasks` | xem work order; mỗi task có `removedCount`, `remaining`, `headStatus`, `requiresEmptyColumn`, `allowedOperations`, `blockedReason`, `commands` |
| `POST` | `/api/v1/work-orders/{id}/tasks` | `WORK_ORDER_MANAGE`; `{ slotId, type, instructions? }`; trùng (cột, loại) → 409 `TASK_DUPLICATE`; work order IN_PROGRESS → báo người được giao; `requiresEmptyColumn` cảnh báo tô hết hạn / kẹt nằm sau tô tốt |
| `PATCH` | `/api/v1/work-orders/{id}/tasks/{taskId}` | `WORK_ORDER_MANAGE`; `{ instructions, version }` |
| `DELETE` | `/api/v1/work-orders/{id}/tasks/{taskId}` | `WORK_ORDER_MANAGE`; chỉ khi chưa bỏ tô và chưa có lệnh/rút tay nào gắn (409 `TASK_IN_USE`) |
| `POST` | `/api/v1/work-orders/{id}/tasks/{taskId}/done` | người được giao, IN_PROGRESS; REMOVE_DAMAGED luôn được, GATE_SERVICE khi cổng đóng, loại khác khi đạt điều kiện (409 `TASK_CONDITION_NOT_MET`) |
| `POST` | `/api/v1/work-orders/{id}/tasks/{taskId}/skip` | người được giao; `{ reason }` (lý do chênh lệch người duyệt thấy) |
| `POST` | `/api/v1/work-orders/{id}/tasks/{taskId}/reopen` | người được giao; task SKIPPED hoặc DONE bằng tay → OPEN (tự DONE: 409 `TASK_NOT_REOPENABLE`) |
| `POST` | `/api/v1/work-orders` | thêm `"tasks": [...]` |
| `PUT` | `/api/v1/maintenance-plans/{id}/tasks` | `MAINTENANCE_PLAN_MANAGE`; task mẫu, chép vào work order sinh ra |

- Nộp duyệt cần mọi task DONE hoặc SKIPPED → 409 `TASKS_INCOMPLETE` (liệt kê task mở và số tô còn lại). Màn duyệt có danh sách task;
  `WorkOrderResponse` có `taskSummary` (open / done / skipped) và `legacyColumnScope`.
- Work order có task chỉ giao được cho người có `MAINTENANCE_COMMAND_EXECUTE` → 400 `ASSIGNEE_CANNOT_OPERATE` (giao cho Admin, tạo có
  assignee Admin, hoặc thêm task khi đang giao cho Admin). Kế hoạch có task mẫu mà người nhận mặc định không thao tác được → work order
  sinh ra không giao.
- Task mặc định: tạo từ cảnh báo `PRODUCT_EXPIRED` của cột → `REMOVE_EXPIRED` (+ `EMPTY_COLUMN` nếu `requiresEmptyColumn`);
  `DISPENSE_FAILED` → `REMOVE_JAMMED` (cả work order hệ thống tự tạo/gom cảnh báo); `HARDWARE_FAULT` và phản ánh của khách → không;
  nạp hàng từ gợi ý `EMPTY_THEN_LOAD` → `EMPTY_COLUMN`; kế hoạch bảo trì → task mẫu.
- Database V32: `work_order_tasks`, `maintenance_commands.task_id`, `work_orders.legacy_column_scope` (backfill), loại sự kiện
  `TASK_ADDED`, `TASK_REMOVED`, `TASK_DONE`, `TASK_SKIPPED`, `TASK_REOPENED`, `maintenance_plan_task_templates`.
