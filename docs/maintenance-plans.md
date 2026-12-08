# Lịch bảo trì định kỳ (issue #70, WF-04)

Admin lập **kế hoạch bảo trì** cho từng máy (làm gì, mỗi N ngày, giao cho ai); khi tới hạn hệ thống tự tạo **work order MAINTENANCE**
nguồn `SCHEDULE`, báo cho đúng người, và khi việc xong thì tính hạn kế tiếp. Bảo trì đột xuất vẫn dùng work order MAINTENANCE nguồn
MANUAL / ALERT (#66) và không bao giờ ảnh hưởng tới kế hoạch.

```text
Admin: "Vệ sinh khoang lạnh FV-01, mỗi 7 ngày, giao Bình", hạn đầu 20/11, báo trước 1 ngày
19/11: hệ thống tạo WO-… MAINTENANCE (SCHEDULE), hạn 17:00 ngày 20/11 → Bình nhận thông báo
Bình: bắt đầu (máy MAINTENANCE) → hoàn thành 20/11 → hạn kế tiếp 27/11
Admin: xem bảo trì sắp tới 30 ngày; toàn bộ lịch sử nằm dưới kế hoạch
```

Mọi ngày (`nextDueDate`, `scheduledFor`, `firstDueDate`) là ngày theo giờ Việt Nam (`app.business-zone`); `dueTime` là giờ địa phương.

## Kế hoạch

| Method | Endpoint | Quyền |
| --- | --- | --- |
| `POST` | `/api/v1/maintenance-plans` | `MAINTENANCE_PLAN_MANAGE` (ADMIN) |
| `GET` | `/api/v1/maintenance-plans` (machineId, active) | `MAINTENANCE_PLAN_READ` (ADMIN, STAFF) |
| `GET` | `/api/v1/maintenance-plans/{id}` | `MAINTENANCE_PLAN_READ` |
| `PATCH` | `/api/v1/maintenance-plans/{id}` | `MAINTENANCE_PLAN_MANAGE` |
| `POST` | `/api/v1/maintenance-plans/{id}/activate`, `/deactivate` | `MAINTENANCE_PLAN_MANAGE` |
| `POST` | `/api/v1/maintenance-plans/{id}/generate-now` | `MAINTENANCE_PLAN_MANAGE` |
| `GET` | `/api/v1/maintenance-plans/{id}/work-orders` | `MAINTENANCE_PLAN_READ` |
| `GET` | `/api/v1/maintenance-plans/upcoming?days=30&machineId=` | `MAINTENANCE_PLAN_READ` |

```json
{ "machineId": "…", "title": "Vệ sinh khoang lạnh", "instructions": "Lau khay, kiểm tra gioăng…",
  "intervalDays": 7, "leadDays": 1, "dueTime": "17:00", "priority": "NORMAL",
  "defaultAssigneeId": "…", "firstDueDate": "2026-11-20" }
```

- Máy tồn tại (404) và không INACTIVE (409 `MACHINE_INACTIVE`); `intervalDays` 1–365, `leadDays` 0–30 và nhỏ hơn interval (400);
  `firstDueDate` từ hôm nay (mặc định hôm nay + interval: lịch 7 ngày thì phiếu đầu tiên có sau 7 − leadDays ngày); **người nhận mặc định
  bắt buộc** (issue #101, thiếu → 400 `DEFAULT_ASSIGNEE_REQUIRED`), ACTIVE và có `WORK_ORDER_EXECUTE`, thêm `MAINTENANCE_COMMAND_EXECUTE`
  khi kế hoạch có task (sai → 400 `DEFAULT_ASSIGNEE_NOT_VALID`; ADMIN không có quyền thao tác cột từ V30 nên không nhận được kế hoạch có task).
- `PATCH` cần `version` (cũ → 409 `STALE_VERSION`): title, instructions (`""` xóa), intervalDays, leadDays, dueTime, priority,
  defaultAssigneeId (đổi được, **không bỏ được**: `clearDefaultAssignee: true` → 400 `DEFAULT_ASSIGNEE_REQUIRED`), nextDueDate (từ hôm nay).
  Đổi interval không dời nextDueDate. Kế hoạch cũ (trước #101) không có người nhận vẫn chạy, response có `needsAssignee: true`.
- Không xóa: vô hiệu hóa (`deactivate`), lịch sử work order vẫn gắn với kế hoạch.
- Mỗi lần tạo / sửa / kích hoạt / vô hiệu hóa ghi một dòng `audit_logs` (`MAINTENANCE_PLAN_*`, old/new JSON); không đổi gì thì không ghi.
- Response: máy (mã, tên), người nhận mặc định, hạn kế tiếp, `overdue` (hạn đã qua mà không có work order chưa xong), work order chưa
  xong hiện tại (id, mã, trạng thái), lần hoàn thành gần nhất, `version`.
- `upcoming`: kế hoạch đang hoạt động có hạn trong `days` ngày tới (1–90, kể cả đã quá hạn), kèm work order chưa xong, theo ngày.
- Issue #101, response thêm:
  - `needsAssignee`: không có người nhận mặc định, hoặc người đó không còn nhận được (bị khóa, mất quyền).
  - `generationAt`: lúc phiếu tiếp theo được tạo = `nextDueDate − leadDays` lúc 00:00 giờ VN, hoặc "bây giờ" nếu lần hiện tại đã tới
    hạn mà chưa có phiếu; null khi kế hoạch tắt hoặc phiếu của lần hiện tại chưa xong.
  - `lastGenerationNote`, `lastGenerationAt`: kết quả lần thử gần nhất của một lần đã tới hạn (xem dưới).
  - `generatedWorkOrder` (chỉ ở response của tạo / sửa / kích hoạt): phiếu vừa tạo trong request (id, mã, trạng thái), null nếu không.

## Tạo ngay khi tạo / sửa / kích hoạt (issue #101)

Sau khi thay đổi kế hoạch đã commit, cùng request: nếu kế hoạch đang hoạt động và `nextDueDate − leadDays ≤ hôm nay` → chạy đúng bước
sinh phiếu của job (`generateIfDue`, transaction riêng, idempotent) và trả phiếu trong `generatedWorkOrder`. Sửa chỉ sinh khi
`nextDueDate`, `leadDays` hoặc người nhận mặc định thay đổi; kích hoạt chỉ sinh khi kế hoạch đang tắt. Job mỗi giờ giữ nguyên làm lưới
an toàn, không tạo trùng (unique kế hoạch + lần, và lần hiện tại đã có phiếu chưa xong thì job bỏ qua, không ghi gì).

## Tạo work order tự động

```yaml
app.maintenance-schedule.enabled: ${MAINTENANCE_SCHEDULE_ENABLED:true}
app.maintenance-schedule.interval: ${MAINTENANCE_SCHEDULE_INTERVAL:PT1H}   # và một lần 30 giây sau khi khởi động
```

Mỗi lần chạy: hôm nay = ngày giờ VN; với mỗi kế hoạch đang hoạt động có `nextDueDate − leadDays ≤ hôm nay` (trừ kế hoạch mà phiếu
của chính lần hiện tại còn chưa xong), máy không INACTIVE và không có work order chưa xong của kế hoạch → trong transaction riêng tạo
work order MAINTENANCE, nguồn SCHEDULE, tiêu đề / mô tả /
ưu tiên của kế hoạch, hạn = `nextDueDate` lúc `dueTime` (giờ VN), giao cho người nhận mặc định nếu họ còn ACTIVE và có
`WORK_ORDER_EXECUTE` (không thì để trống), `maintenancePlanId`, `scheduledFor = nextDueDate`.

- Không trùng: unique (kế hoạch, scheduledFor) và một work order chưa xong mỗi kế hoạch; advisory lock tránh hai lần chạy chồng nhau.
- Một kế hoạch lỗi không chặn các kế hoạch khác.
- Backend tắt nhiều ngày: chỉ một work order cho `nextDueDate` hiện tại (không dồn hàng loạt); hạn có thể đã qua → thông báo quá hạn #66.
- Thông báo theo #66: đã giao → người nhận; chưa giao → mọi người có `WORK_ORDER_MANAGE` (issue #101: kèm lý do "Lịch bảo trì chưa có
  người làm mặc định hoặc người làm mặc định không còn hợp lệ: hãy phân công").
- Issue #101, mỗi lần thử với một lần đã tới hạn ghi kết quả lên kế hoạch (`last_generation_note`, `last_generation_at`,
  `last_generation_for` = lần đó; không ghi khi chưa tới hạn, không đổi `version`):

  | Note | Nghĩa | Báo quản lý |
  | --- | --- | --- |
  | `GENERATED` | đã tạo, đã giao người nhận mặc định | — |
  | `ASSIGNEE_NOT_VALID` | đã tạo nhưng chưa giao (người nhận thiếu hoặc không còn hợp lệ) | SYSTEM_CREATED kèm lý do |
  | `MACHINE_INACTIVE` | không tạo: máy Ngừng hoạt động | PLAN_SKIPPED, một lần mỗi lần tới hạn |
  | `PLAN_HAS_OPEN_WORK_ORDER` | không tạo: phiếu của lần trước chưa xong | PLAN_SKIPPED, một lần mỗi lần tới hạn |
  | `OCCURRENCE_ALREADY_GENERATED` | không tạo: lần này đã có phiếu (đã xong / hủy) | — |

  PLAN_SKIPPED là thông báo cho mọi người có `WORK_ORDER_MANAGE`: tiêu đề "Lịch bảo trì “…” không tạo được phiếu", nội dung máy, ngày
  và việc cần làm; tạo sau commit, transaction riêng, lỗi chỉ ghi log. Lần tới hạn khác (đổi `nextDueDate`) thì báo lại một lần.
- `generate-now`: tạo ngay cho lần hiện tại bất kể leadDays; 409 `MAINTENANCE_PLAN_INACTIVE`, `PLAN_HAS_OPEN_WORK_ORDER`,
  `OCCURRENCE_ALREADY_GENERATED` hoặc `MACHINE_INACTIVE`.

## Hạn kế tiếp

Sau khi work order của kế hoạch commit (sự kiện `WorkOrderCompletedEvent` / `WorkOrderCancelledEvent`), trong transaction riêng, khóa
dòng kế hoạch, lỗi không bao giờ ảnh hưởng work order:

| Work order | Kế hoạch |
| --- | --- |
| DONE | `last_completed_at = completed_at`; hạn kế = ngày hoàn thành (giờ VN) + interval (hoàn thành muộn 25/11, mỗi 7 ngày → 02/12) |
| CANCELLED | bỏ lần này: hạn kế = `scheduledFor` + interval |

Nếu Admin đã dời hạn kế xa hơn giá trị tính được thì giữ ngày của Admin. Kế hoạch đã vô hiệu hóa vẫn được cập nhật (lịch sử nhất quán)
nhưng không sinh việc mới.

## Work order

Response work order có `maintenancePlan { id, title }` và `scheduledFor`; danh sách có filter `maintenancePlanId`. Work order SCHEDULE
không đổi được máy hay loại (API sửa vốn không cho), vẫn hủy được (→ bỏ lần đó). `createBySystem` không nhận nguồn SCHEDULE: work order
SCHEDULE chỉ đến từ kế hoạch (`createScheduled`).

## Database (V22, V33)

`maintenance_plans` (title không rỗng, interval 1–365, lead 0–30 và < interval, `due_time TIME` mặc định 17:00, `next_due_date DATE`,
`version`), `work_orders.maintenance_plan_id` + `scheduled_for` (CHECK: nguồn SCHEDULE ⇔ có cả hai; chỉ loại MAINTENANCE; unique theo lần
và một work order chưa xong mỗi kế hoạch), quyền `MAINTENANCE_PLAN_READ` (ADMIN, STAFF), `MAINTENANCE_PLAN_MANAGE` (ADMIN).
Chi tiết: [database-migration.md](database-migration.md).

## Kiểm thử

`MaintenancePlanDatesTest` (ranh giới ngày giờ VN, giờ hạn), `MaintenancePlanIntegrationTest` (schema, quản lý + audit + quyền, upcoming,
sinh việc, chạy lặp / đồng thời, nghỉ 3 tuần, kế hoạch lỗi, generate-now, hạn kế tiếp), `MaintenancePlanDocumentationTest`.

## Checklist mẫu (issue #82)

`PUT /api/v1/maintenance-plans/{id}/checklist` (`MAINTENANCE_PLAN_MANAGE`): thay toàn bộ mẫu checklist (0..30 mục: `label`, `required`
mặc định true, `photoRequired` mặc định false), audit `MAINTENANCE_PLAN_CHECKLIST_UPDATED`. Response lịch có `checklist`. Mỗi work order
lịch tạo ra nhận bản sao của mẫu; đổi mẫu sau đó không ảnh hưởng work order đã tạo. Hạn kế tiếp được tính khi work order được **duyệt**
(DONE), không phải lúc gửi duyệt; trong lúc chờ duyệt lịch không tạo work order mới. Xem [work-order-evidence.md](work-order-evidence.md).

## Task mẫu (issue #93)

`PUT /api/v1/maintenance-plans/{id}/tasks` `{ "tasks": [ { slotId, type, instructions? } ] }` (0..20, cột của máy của kế hoạch, mỗi
(cột, loại) một lần) thay toàn bộ task mẫu; response của kế hoạch có `tasks`. Mỗi work order sinh ra từ đó chép các task này (người tạo:
hệ thống); nếu người nhận mặc định không có `MAINTENANCE_COMMAND_EXECUTE` thì work order sinh ra không giao. Audit
`MAINTENANCE_PLAN_TASKS_UPDATED`. Bảng `maintenance_plan_task_templates` (V32).

