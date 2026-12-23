# FreshVend – Kịch bản nghiệp vụ FE/BE (hiện tại và đề xuất)

Dec 11, 2026 · @ko

## Tổng quan

Tài liệu này mô tả từng luồng nghiệp vụ của FreshVend theo code hiện tại, rồi đề xuất luồng mới cho 9 ý cần đơn giản hoá, kèm chỗ phải sửa ở BE và FE. Chưa có dòng code nào được sửa; mọi thay đổi chờ bạn duyệt.

**Bản code đã đọc:** BE và docs trên `origin/dev` (commit `1b23873`, PR #94, 08/12/2026). FE trên nhánh `feature/fe-real-api-integration` (commit `c3bfca6`, 08/12/2026). Nhánh `dev` trên máy bạn đang chậm 28 commit so với `origin/dev`.

### Các actor

| Actor | Là ai | Kênh làm việc |
| --- | --- | --- |
| Khách | Người mua, không có tài khoản | Màn hình kiosk `/buy`, điện thoại (quét QR thanh toán, QR báo sự cố) |
| Staff | Nhân viên hiện trường | Portal `/admin` ("Việc của tôi", phiếu công việc), làm tại máy |
| Admin | Quản trị viên | Portal `/admin` (cảnh báo, giao việc, hoàn tiền, cấu hình) |
| Kiosk | Máy tính bảng gắn trên máy, đăng nhập bằng kiosk key | Gọi `/api/v1/kiosk/**` |
| ESP32 | Bộ điều khiển cổng, cảm biến | MQTT `vending/<mãMáy>/commands`, `events`, `telemetry` |
| payOS | Cổng thanh toán | Tạo QR, gọi webhook `/api/v1/webhooks/payments/{provider}` |
| Hệ thống (BE) | Job nền | Health check 60 s, job quá hạn, dispatcher lệnh 1 s, lịch bảo trì |

### Cách đọc

- **KB-xx** là kịch bản hiện tại, **ĐX-x** là đề xuất cho từng ý, **KM-xx** là kịch bản mới sau khi áp dụng đề xuất.
- Đường dẫn BE tính từ `backend/src/main/java/com/fruitmachine/backend/`, FE tính từ `apps/web/src/`.
- Mọi thay đổi FE phải làm ở cả `vending-machine-fe` (main) và worktree FE trong `Fruit_Vending_Machine` (`feature/fe-real-api-integration`).

## Kịch bản luồng hiện tại (theo code)

Code hiện tại chạy đúng nhưng có 6 điểm gây rối: Admin bị chặn thao tác cột, phiếu việc phải qua bước duyệt, máy phải kích hoạt lại bằng tay, ngưỡng sắp hết hàng cố định bằng biến môi trường, 5 lệnh cổng khác nhau, và FE không dùng API thông báo. Bảng cuối mục tóm tắt các điểm này.

### KB-01. Khách mua hàng thành công

1. Kiosk gọi `GET /kiosk/catalog`, hiện các ngăn còn tô bán được (tô đầu cột, chưa hết hạn).
2. Khách chọn món. Kiosk gọi `POST /kiosk/orders`: BE giữ tô đầu cột (`RESERVED`), đơn `PENDING_PAYMENT`, giữ chỗ 5 phút.
3. Kiosk gọi `POST /kiosk/orders/{id}/payments`: BE tạo link payOS, kiosk hiện QR và đồng hồ đếm ngược.
4. Khách chuyển khoản. payOS gọi webhook: BE xác minh chữ ký, payment `SUCCESS`, đơn `PAID`, tạo `DispenseCommand` trong cùng transaction.
5. Sau commit, BE publish `DISPENSE {commandId, columnCode}` qua MQTT. ESP32 báo `DISPENSE_ACCEPTED` (đơn `DISPENSING`) rồi `DISPENSE_COMPLETED` (tô `SOLD`, đơn `COMPLETED`).
6. Kiosk poll `GET /kiosk/orders/{id}` và hiện "Mời lấy trái cây".

### KB-02. Đã thanh toán nhưng máy không nhả hàng

1. ESP32 báo `DISPENSE_ABORTED` hoặc hết giờ: lệnh `FAILED`/`TIMEOUT`, tô `DISPENSE_FAILED`, đơn `DISPENSE_FAILED`, máy chuyển `MAINTENANCE` (kiosk ngừng bán).
2. BE tạo cảnh báo `DISPENSE_FAILED` và thông báo cho người có `ALERT_NOTIFY` (mặc định chỉ Admin).
3. Kiosk hiện "Máy chưa nhả được hàng" và nút QR báo sự cố. Link lấy từ `GET /kiosk/incident-report-link?orderCode=`: là token của **máy** cộng `?order=ORD-…`. Trên form, ô mã đơn chỉ được điền sẵn, khách vẫn sửa được (`pages/IncidentReportPage.tsx`).
4. Khách gửi form: BE đối chiếu đơn, tạo hoặc gắn vào work order `INCIDENT`, đưa vào danh sách "Cần hoàn tiền" nếu đơn đúng là `DISPENSE_FAILED` đã trả.
5. Admin tự chuyển khoản trả khách ngoài hệ thống, rồi ghi mã giao dịch: `POST /payments/{id}/refund`, đơn `REFUNDED`.
6. Tô kẹt vẫn nằm trong cột ở trạng thái `DISPENSE_FAILED`. Phải có phiếu việc để Staff gỡ (KB-05), sau đó Admin mới kích hoạt lại máy.

### KB-03. Ngăn sắp hết hàng

1. Health check (`alert/service/MachineHealthCheckService.java`, 60 s) đếm số tô bán được của từng ngăn `ACTIVE`.
2. Còn ≤ `ALERT_LOW_STOCK_THRESHOLD` (biến môi trường, mặc định **2**, dùng chung cho mọi ngăn) thì tạo cảnh báo `LOW_STOCK` mức WARNING. Cảnh báo không nói nên nạp bao nhiêu.
3. Admin muốn biết số cần nạp thì phải mở `GET /machines/{id}/restock-suggestions` (gợi ý = sức chứa − số tô đang có, hoặc xả rồi nạp đầy nếu có tô hết hạn).
4. Không có màn hình nào cho Admin đổi ngưỡng; muốn đổi phải sửa biến môi trường và khởi động lại BE.

### KB-04. Giao việc và làm việc tại máy (work order)

Vòng đời hiện tại: `OPEN → ASSIGNED → IN_PROGRESS → PENDING_REVIEW → DONE`, trả lại thì về `IN_PROGRESS` (`workorder/enums/WorkOrderStatus.java`).

1. Admin tạo phiếu (tay, từ cảnh báo `POST /alerts/{id}/work-orders`, từ gợi ý nạp hàng, từ lịch bảo trì, hoặc hệ thống tạo từ phản ánh của khách).
2. Admin giao: `POST /work-orders/{id}/assign`, phiếu `ASSIGNED`. Staff không có bước "nhận việc".
3. Staff bấm Bắt đầu: `POST /work-orders/{id}/start`, phiếu `IN_PROGRESS`, máy vào `MAINTENANCE` (bị chặn nếu máy còn đơn đang mở hoặc lệnh nhả đang chạy).
4. Staff làm task theo từng ngăn (#93), gửi lệnh cổng, nạp tô, chụp ảnh `AT_MACHINE`, `BEFORE`, `AFTER`, tick checklist.
5. Staff bấm Hoàn thành: `POST /work-orders/{id}/complete`, BE kiểm đủ ảnh và checklist (`workorder/evidence/service/EvidenceRules.java`), phiếu chuyển `PENDING_REVIEW`.
6. Admin mở màn duyệt (`GET /work-orders/{id}/review`), bấm Duyệt (`/approve`, phiếu `DONE`, đóng cảnh báo liên kết) hoặc Trả lại (`/reject`, Staff phải chụp lại ảnh tại máy và gửi lại). Job nhắc duyệt chạy nếu Admin để lâu.
7. Máy vẫn ở `MAINTENANCE`. Admin phải tự vào trang máy để kích hoạt lại.

### KB-05. Thao tác cổng tại máy (gỡ tô, xả cột, nạp)

Chỉ Staff được giao phiếu `IN_PROGRESS` mới gửi được lệnh (`Permissions.ADMIN_FORBIDDEN`, migration `V30`). Có 5 thao tác riêng (`maintenance/enums/MaintenanceOperation.java`):

| Thao tác | Máy làm | Tồn kho đổi khi xong |
| --- | --- | --- |
| `REMOVE_ITEM` | mở cổng dưới \~1,2 s, đóng, mở cổng trên cho tô kế tiếp xuống, đóng | tô đầu cột `REMOVED` |
| `EMPTY_COLUMN` | mở cổng dưới rồi cổng trên, giữ mở | chưa đổi, cột đánh dấu đang mở |
| `CLOSE_COLUMN` | đóng cổng trên rồi cổng dưới, báo số tô cảm biến đếm | mọi tô của cột `REMOVED` |
| `OPEN_REFILL` | mở cổng trên, giữ mở | cột không bán |
| `CLOSE_REFILL` | đóng cổng trên | cột bán lại được |

Mỗi thao tác có điều kiện riêng (lý do bắt buộc, đầu cột phải đúng trạng thái, cổng nạp phải đóng, cột phải đang mở…) và đi kèm loại task riêng (`REMOVE_EXPIRED`, `REMOVE_JAMMED`, `REMOVE_DAMAGED`, `EMPTY_COLUMN`, `GATE_SERVICE`). FE có các màn tương ứng: `admin/maintenance-commands.ts`, `admin/head-remove.ts`, `admin/inventory-remove-parts.tsx`, `admin/pages/MachineMaintenanceTab.tsx`.

### KB-06. Khách báo sự cố

1. Kiosk có nút "Báo sự cố" ở chân trang mọi màn (trừ màn ghép máy) và nút trong màn lỗi nhả hàng. Cả hai mở cùng một hộp thoại QR.
2. Chỉ khi đơn lỗi nhả hàng, link mới có `?order=`; các màn khác dùng link chung của máy.
3. Form công khai có 4 loại: `PAID_NOT_RECEIVED`, `PRODUCT_QUALITY`, `MACHINE_FAULT`, `OTHER`. Khách tự chọn loại, tự nhập hoặc sửa mã đơn.
4. BE kiểm mã đơn có thuộc máy không; sai thì vẫn trả mã phản ánh giống hệt (không lộ thông tin), nhưng Admin phải tự đối chiếu.

### KB-07. Phân quyền

1. Hai vai trò `ADMIN`, `STAFF`. Admin sửa ma trận quyền ở màn "Vai trò & quyền" (`PUT /roles/{id}/permissions`), sửa được cả vai trò ADMIN (chỉ bắt buộc giữ `PERMISSION_MANAGE`, `USER_WRITE`).
2. FE **không đọc quyền thật** từ BE: login chỉ trả JWT, chưa có `GET /auth/me`. Menu và nút được suy ra từ bảng cứng `ROLE_PERMISSIONS` trong `admin/permissions.ts`.
3. Hậu quả: Admin bỏ một quyền của STAFF thì BE chặn (403) nhưng menu vẫn hiện. Ngược lại FE còn ẩn việc hiện trường với Admin (`FIELD_WORK_PERMISSIONS`, `assignsOnly()`), nên Admin không tự làm được dù có quyền.

### KB-08. Thông báo

1. BE có bảng `notifications` (gắn `alertId` hoặc `workOrderId`) và API `/notifications/me`, `/unread-count`, `/read`.
2. FE **không gọi** API này. Chuông trên thanh trên cùng (`admin/shell/AlertBell.tsx`) chỉ là danh sách cảnh báo đang mở, bấm vào ra trang chi tiết cảnh báo hoặc trang máy.
3. Hậu quả: Staff không thấy thông báo "được giao việc" hay "bị trả lại" trong chuông; Admin bấm cảnh báo xong vẫn phải tự tìm nút tạo phiếu hay hoàn tiền.

### KB-09. Danh sách và phân trang

1. BE đã phân trang phần lớn danh sách (`page`, `size` ≤ 100). Một số API trả cả danh sách: lịch sử phiếu (`/work-orders/{id}/events`), ảnh phiếu, task phiếu, phiếu của lịch bảo trì, mã ghép kiosk.
2. FE tải nặng ở 2 chỗ. Bản đồ tồn kho (`admin/inventory-map.ts`) gọi `/inventory` cho 4 trạng thái, mỗi trạng thái tới 100 trang, cộng một lần gọi tóm tắt cho mỗi ngăn. Các ô chọn (máy, sản phẩm, lô, nhân viên) tải `size=100` mỗi lần mở form (`admin/options.ts`).

### Tóm tắt điểm gây phức tạp

| Điểm | Ở đâu trong code | Ảnh hưởng |
| --- | --- | --- |
| Admin bị cấm thao tác cột | BE `Permissions.ADMIN_FORBIDDEN`, `V30`; FE `FIELD_WORK_PERMISSIONS` | Admin có mặt tại máy vẫn phải tạo phiếu giao cho Staff |
| Menu không theo quyền thật | FE `admin/permissions.ts`, thiếu `/auth/me` | Sửa quyền xong menu sai |
| Bước duyệt phiếu | BE `PENDING_REVIEW`, `/approve`, `/reject`, `WorkOrderReviewService` | Thêm một vòng chờ Admin |
| Kích hoạt máy bằng tay | BE không tự đưa máy về `ACTIVE` sau phiếu | Máy đứng bán lâu hơn cần thiết |
| Ngưỡng sắp hết cố định | BE `HealthCheckProperties`, env `ALERT_LOW_STOCK_THRESHOLD=2` | Không chỉnh theo ngăn, không gợi ý số tô |
| 5 lệnh cổng | BE `MaintenanceOperation`, task types; FE 4 màn thao tác | Staff phải chọn đúng lệnh cho từng tình huống |
| Mã đơn khách tự nhập | BE token theo máy; FE ô mã đơn sửa được | Sai mã, Admin phải đối chiếu tay |
| Chuông chỉ là cảnh báo | FE `AlertBell.tsx` | Staff không nhận việc qua chuông, không đi thẳng tới chỗ xử lý |

## Đề xuất theo từng ý

Mỗi đề xuất ghi luồng mới, việc phải sửa ở BE và ở FE. Mọi thay đổi về schema được gom vào một migration mới (`V33__simplify_flows.sql`), không sửa các migration cũ.

### ĐX-1. Admin có toàn bộ quyền của Staff

**Luồng mới:** ADMIN là tập cha của STAFF. Admin làm được mọi việc Staff làm, kể cả bấm 4 nút cổng (ĐX-5), nạp hàng và gỡ tô. Khi Admin tự làm tại máy, hệ thống vẫn ghi lại một phiếu để giữ lịch sử: nút "Tự làm" tạo phiếu giao cho chính Admin và check-in luôn.

**BE**

- `V33`: cấp lại `MAINTENANCE_COMMAND_EXECUTE`, `INVENTORY_REMOVE_EXECUTE` cho ADMIN (bỏ phần `DELETE` của `V30`).
- `security/permission/Permissions.java`: xoá `ADMIN_FORBIDDEN`.
- `user/service/RolePermissionService.java`: xoá nhánh `ADMIN_CANNOT_OPERATE_MACHINE`.
- `workorder/service/ColumnOperationGuard.java`: người có quyền quản lý phiếu cũng được thao tác dưới phiếu `IN_PROGRESS`, không chỉ người được giao.
- `WorkOrderService.requireExecutor`: Admin được thực hiện phiếu của mình.

**FE**

- `admin/permissions.ts`: ROLE\_PERMISSIONS.ADMIN = toàn bộ; xoá `STAFF_ONLY_PERMISSIONS`, `FIELD_WORK_PERMISSIONS`, `assignsOnly()`, `screenPermissions()` trả đúng quyền được cấp.
- `admin/routes.ts`: bỏ cờ `fieldOnly` để Admin cũng thấy "Việc của tôi".
- `admin/roles.ts`: bỏ `ADMIN_FORBIDDEN` và câu báo lỗi `adminCannotOperate`.

### ĐX-2. Bỏ hẳn phân quyền, menu theo quyền thật (đã chốt)

**Luồng mới:** Không còn màn "Vai trò & quyền" và không còn chỉnh quyền. ADMIN có tất cả, STAFF có bộ quyền hiện trường cố định trong migration. Menu, nút và route đọc quyền thật do BE trả về, nên không bao giờ hiện menu mà gọi vào bị 403.

**BE**

- Xoá `user/controller/RoleController.java`, `user/controller/PermissionController.java`, `RolePermissionService.replacePermissions` và các DTO `ReplaceRolePermissionsRequest`, `RoleResponse`, `PermissionResponse` nếu không còn chỗ dùng.
- Thêm `GET /api/v1/auth/me` trả `{id, email, fullName, roles, permissions}`.
- `V33`: chốt bộ quyền ADMIN (tất cả) và STAFF (như seed `V13`–`V32`, bỏ `WORK_ORDER_REVIEW`, `PERMISSION_MANAGE`).

**FE**

- Xoá `admin/pages/RolesPage.tsx`, `admin/roles.ts`, `api/drafts/roles-permissions.d.ts` và mock liên quan.
- `admin/routes.ts`: xoá route `/admin/roles` và mục menu "Vai trò & quyền".
- `admin/useSession.ts`: sau login gọi `/auth/me`, đưa `permissions` vào `Subject.permissions`.

### ĐX-3. Giao việc: nhận việc, check-in, check-out có ảnh, không duyệt lại (đã chốt)

**Luồng mới:** Cảnh báo từ máy → Admin giao cho Staff → Staff nhận việc → check-in tại máy (bắt buộc ảnh) → làm việc → check-out (bắt buộc ảnh) → phiếu xong ngay, cảnh báo liên kết đóng, máy tự về `ACTIVE`. Không dùng GPS.

Vòng đời mới: `OPEN → ASSIGNED → ACCEPTED → IN_PROGRESS → DONE`, `CANCELLED` từ mọi trạng thái chưa xong. Bỏ `PENDING_REVIEW`.

| Bước | Ai | API mới | Điều kiện |
| --- | --- | --- | --- |
| Giao | Admin | `POST /work-orders/{id}/assign` (giữ) | phiếu `OPEN` hoặc `ASSIGNED` |
| Nhận việc | Staff được giao | `POST /work-orders/{id}/accept` | `ASSIGNED → ACCEPTED`; từ chối thì `POST /decline` kèm lý do, phiếu về `OPEN` và báo Admin |
| Check-in | Staff | `POST /work-orders/{id}/check-in` (multipart) | **thiếu ảnh → 400 `CHECK_IN_PHOTO_REQUIRED`, phiếu đứng yên**; có ảnh → `ACCEPTED → IN_PROGRESS`, máy vào `MAINTENANCE` |
| Làm việc | Staff | 6 nút ngăn (ĐX-5), nạp hàng, ghi chú | phiếu `IN_PROGRESS` |
| Check-out | Staff | `POST /work-orders/{id}/check-out` (multipart, ghi chú) | **thiếu ảnh → 400 `CHECK_OUT_PHOTO_REQUIRED`**; mọi cổng đã đóng, không còn lệnh chạy; có ảnh → `IN_PROGRESS → DONE` |

Khi check-out thành công, BE trong cùng transaction: đóng cảnh báo liên kết, chạy health check máy, cập nhật lịch bảo trì, rồi đưa máy về `ACTIVE`. Máy chỉ giữ `MAINTENANCE` nếu còn phiếu khác của cùng máy đang `IN_PROGRESS`.

**Hồ sơ làm việc** (Admin xem lại khi cần, chỉ đọc), lưu cho mỗi phiếu DONE:

| Mục | Lấy từ |
| --- | --- |
| Người làm, giờ nhận việc, giờ check-in, giờ check-out, tổng thời gian tại máy | `work_orders` + sự kiện `ACCEPTED`, `CHECKED_IN`, `CHECKED_OUT` |
| Ảnh check-in, ảnh check-out (kèm cờ EXIF thiếu, ảnh trùng như hiện nay) | `work_order_attachments` |
| Từng lần bấm nút ngăn: ngăn, nút, giờ, kết quả máy báo | `maintenance_commands` có `work_order_id` |
| Số tô nạp vào, lấy ra, giao tay theo từng ngăn; chênh lệch với số cảm biến | lịch sử tồn kho + lệnh đóng ngăn |
| Ghi chú của Staff, cảnh báo đã đóng | `work_order_events`, `work_order_alerts` |

**BE**

- `workorder/enums/WorkOrderStatus.java`: thêm `ACCEPTED`, bỏ `PENDING_REVIEW`; `WorkOrderEventType` thêm `ACCEPTED`, `DECLINED`, `CHECKED_IN`, `CHECKED_OUT`.
- `workorder/service/WorkOrderService.java`: thêm `accept`, `decline`, `checkIn` (gộp `start` + ảnh bắt buộc), `checkOut` (gộp `complete` + phần việc của `approve` + kích hoạt máy); xoá `approve`, `reject`, `remindReview`, `reviewReminderIds`.
- `workorder/controller/WorkOrderController.java`: thêm 4 endpoint mới và `GET /work-orders/{id}/work-log` (hồ sơ làm việc); xoá `/start`, `/complete`, `/approve`, `/reject`.
- `workorder/evidence/service/EvidenceRules.java`: chỉ còn 2 luật ảnh check-in, check-out. Bỏ ảnh `BEFORE`/`AFTER` tối thiểu theo loại; checklist chỉ bắt buộc với phiếu từ lịch bảo trì.
- Xoá `WorkOrderReviewService.java`, `GET /work-orders/{id}/review`, phần nhắc duyệt trong `WorkOrderOverdueJob.java`.
- `machine/service/MachineService.java`: hàm kích hoạt lại máy do hệ thống, ghi lịch sử máy `ACTIVATED_BY_WORK_ORDER`.
- `V33`: đổi check constraint trạng thái và loại sự kiện; phiếu đang `PENDING_REVIEW` chuyển thành `DONE`; `AttachmentPhase` thêm `CHECK_IN`, `CHECK_OUT` (giữ `AT_MACHINE`, `AFTER` cho dữ liệu cũ).
- Cập nhật `docs/work-orders.md`, `docs/work-order-evidence.md`, `api-contract/api.yaml`.

**FE**

- `admin/pages/MyWorkPage.tsx`, `admin/my-work.ts`: thẻ việc có 3 nút theo trạng thái: Nhận việc, Check-in, Check-out. Hai nút sau mở camera; nút gửi bị khoá đến khi có ảnh.
- `admin/pages/TicketDetailPage.tsx`, `admin/ticket-parts.tsx`, `admin/tickets.ts`: đổi nhãn trạng thái, xoá khối duyệt và trả lại, thêm tab "Hồ sơ làm việc" cho Admin.
- `admin/work-order-evidence-parts.tsx`, `admin/work-order-evidence.ts`, `admin/work-order-evidence-hooks.ts`: thay màn bằng chứng bằng 2 ô ảnh check-in, check-out.
- `api/mock/work-orders.ts`, `api/mock/work-order-evidence.ts`: cập nhật mock.

### ĐX-4. Tồn kho trên ngăn và thông báo sắp hết hàng

**Luồng mới:** Mỗi ngăn có ngưỡng cảnh báo và mức nạp mục tiêu do Admin chỉnh. Khi số tô bán được ≤ ngưỡng, Admin nhận thông báo kèm đề xuất cụ thể, ví dụ "Ngăn A2 máy FV-01 còn 2/10 tô Xoài cắt, đề xuất nạp 8 tô (lô L-1205, HSD 13/12)". Bấm vào là ra form tạo việc nạp hàng đã điền sẵn.

- Đề xuất số tô = `mức nạp mục tiêu − số tô đang có`. Nếu ngăn có tô hết hạn hoặc tô kẹt thì đề xuất "xả rồi nạp" = mục tiêu (giữ quy tắc `EMPTY_THEN_LOAD` hiện có).
- Lô đề xuất theo FEFO (lô cùng sản phẩm hết hạn sớm nhất còn đủ tô).
- Ngưỡng ưu tiên: của ngăn → của máy → mặc định toàn hệ thống (Admin chỉnh ở trang cài đặt). Chỉ dùng env khi chưa có cài đặt.

**BE**

- `V33`: `machine_slots.low_stock_threshold INT NULL`, `machine_slots.refill_target INT NULL` (≤ `capacity`); `machines.low_stock_threshold INT NULL`; bảng `inventory_settings` (một dòng, ngưỡng mặc định).
- Endpoint: `GET/PUT /api/v1/inventory-settings` (như `pricing/controller/PricingSettingsController.java`); thêm 2 trường vào `PUT /machines/{id}/slots/{slotId}`.
- `alert/service/MachineHealthCheckService.java`: đọc ngưỡng theo thứ tự trên; ghi `details = {sellable, threshold, suggestedQty, productId, batchId}` vào cảnh báo `LOW_STOCK`; `alert/service/AlertTemplates.java` sinh câu thông báo có số tô đề xuất.
- `restock/repository/RestockQueries.java`, `restock/dto/RestockSuggestionResponse.java`: dùng `refill_target`, thêm `suggestedBatchId`.
- Thêm `GET /api/v1/machines/{id}/stock-map`: một truy vấn trả mỗi ngăn số tô theo trạng thái, đầu cột, sản phẩm, trạng thái cổng (thay cho vòng lặp ở FE, xem ĐX-9).
- Gửi thông báo `LOW_STOCK` cho cả Staff đang phụ trách máy (nếu có phiếu nạp hàng mở) thay vì chỉ Admin.

**FE**

- `admin/pages/MachineDetailPage.tsx` (và `admin/machine-detail.ts`): ô "Ngưỡng cảnh báo" và "Mức nạp mục tiêu" trong form ngăn.
- Trang cài đặt mới (cạnh `admin/pricing-parts.tsx`): ngưỡng mặc định.
- `admin/pages/AlertDetailPage.tsx`, `admin/alert-parts.tsx`: hiện số tô đề xuất và nút "Tạo việc nạp hàng" mở form nạp đã điền.
- `admin/inventory-map.ts`, `admin/pages/InventoryPage.tsx`: thay `loadPresentItems` và vòng gọi tóm tắt từng ngăn bằng `GET /stock-map`; tô màu ngăn dưới ngưỡng.

### ĐX-5. Gộp thao tác cổng thành 6 nút (đã chốt)

**Luồng mới:** Mỗi ngăn có 6 nút: **Mở ngăn dưới**, **Đóng ngăn dưới**, **Mở ngăn trên**, **Đóng ngăn trên**, **Mở tất cả**, **Đóng tất cả**. Tồn kho không còn suy ra từ loại lệnh; khi bấm Đóng, FE hỏi người làm đã lấy ra, nạp vào hay giao tay bao nhiêu tô, BE ghi theo số đó và so với số cảm biến đếm.

| Việc | Bấm | Khi đóng, hệ thống hỏi | Tồn kho |
| --- | --- | --- | --- |
| Fill hàng | Mở ngăn trên → nạp tô → Đóng ngăn trên | số tô đã nạp theo từng dòng nạp (lô) | thêm tô vào ngăn (lịch sử `LOAD`) |
| Out hàng (hết hạn, hỏng, xả cột) | Mở tất cả → lấy tô → Đóng tất cả | số tô đã lấy, lý do | tô bị lấy `REMOVED` theo thứ tự từ đầu cột |
| Máy không nhả khi khách đã trả tiền | Mở ngăn dưới → lấy tô kẹt → Đóng ngăn dưới | **Giao tay cho khách** (chọn đơn lỗi của ngăn) hoặc **Bỏ đi** | Giao tay: tô `SOLD`, đơn `COMPLETED` cờ `delivered_manually`, rời "Cần hoàn tiền", phản ánh của đơn tự đóng. Bỏ đi: tô `REMOVED`, đơn chờ hoàn tiền |

Trong lúc ngăn nào còn mở, cả máy không bán (giữ quy tắc #91 vì dùng chung cảm biến) và không check-out được.

Firmware 0.4.0 đã chạy được 2 nút: Mở/Đóng ngăn trên (`MAINTENANCE_OPEN_REFILL`/`CLOSE_REFILL`). Còn 4 nút cần làm thêm ở firmware: 2 lệnh mới cho ngăn dưới, và 2 lệnh Mở/Đóng tất cả (`EMPTY_COLUMN` hai bước, `CLOSE_COLUMN`) vốn đang `FIRMWARE_PENDING` từ #91. Chi tiết ở mục "Chi tiết lệnh firmware" bên dưới.

**BE**

- `maintenance/enums/MaintenanceOperation.java`: `OPEN_LOWER`, `CLOSE_LOWER`, `OPEN_UPPER`, `CLOSE_UPPER`, `OPEN_ALL`, `CLOSE_ALL`, `RESET`; bỏ `REMOVE_ITEM`.
- `mqtt/contract/MachineCommandType.java`, `api-contract/mqtt-contract.md`: thêm `MAINTENANCE_OPEN_LOWER`, `MAINTENANCE_CLOSE_LOWER`; đổi tên hiển thị các lệnh còn lại.
- `maintenance/service/MaintenanceCommandService.java`, `MaintenanceEffectApplier.java`: điều kiện tạo lệnh rút gọn (máy `MAINTENANCE`, online, không lệnh khác đang chạy, có phiếu `IN_PROGRESS`); lệnh đóng nhận `removedCount` + `reason`, hoặc `loads[]`, hoặc `handedToCustomer: {orderId}`.
- `V33`: `machine_slots.lower_open`, `machine_slots.upper_open` thay `column_open`, `refill_gate_open`; check constraint mới của `maintenance_commands.operation`; `work_order_tasks.type` rút còn `REFILL`, `REMOVE`, `CLEAR_JAM`; `orders.delivered_manually BOOLEAN`.
- `payment/service` (danh sách cần hoàn): loại đơn `delivered_manually`.

**FE**

- Gộp `admin/maintenance-commands.ts`, `admin/maintenance-parts.tsx`, `admin/head-remove.ts`, `admin/head-remove-parts.tsx`, `admin/inventory-remove-parts.tsx` thành một bộ "Điều khiển ngăn" 6 nút + hộp thoại khi đóng.
- `admin/pages/MachineMaintenanceTab.tsx`, `admin/pages/TicketRestockPage.tsx`, `admin/work-order-tasks-parts.tsx`: dùng bộ điều khiển mới.
- `admin/order-detail.ts`, `admin/pages/OrderDetailPage.tsx`: hiện nhãn "Đã giao tay".

#### Chi tiết lệnh firmware cho 6 nút

Cả 6 lệnh dùng chung envelope (`schemaVersion` 1, `messageId`, `machineCode`), topic `vending/<mãMáy>/commands`, QoS 1, `commandId` dạng `MC-<32 hex>`, `columnCode` một chữ cái A–Z theo thứ tự phần cứng (firmware 0.5.0: chỉ `A` hoặc `B`). Không lệnh nào tự đóng cổng: servo quay liên tục không biết vị trí, nên cổng đã mở thì giữ mở cho tới khi có lệnh đóng.

| Nút | Lệnh MQTT | Chu trình vật lý | NVS sau khi xong | Firmware 0.4.0 |
| --- | --- | --- | --- | --- |
| Mở ngăn dưới | `MAINTENANCE_OPEN_LOWER` (mới) | nếu cổng trên đang đóng: khoá chặt cổng trên `LOCK_UPPER_TIME_MS` 250 ms → cổng dưới quay mở `SERVO_OPEN_TIME_MS` 600 ms → dừng, giữ mở; reset bộ đếm tô của cột | `lowerOpen[c] = true` | chưa có |
| Đóng ngăn dưới | `MAINTENANCE_CLOSE_LOWER` (mới) | cổng dưới quay đóng `SERVO_CLOSE_TIME_MS` 700 ms → dừng; luôn chạy kể cả khi NVS ghi đã đóng (đóng an toàn) | `lowerOpen[c] = false` | chưa có |
| Mở ngăn trên | `MAINTENANCE_OPEN_REFILL` | cổng trên mở, giữ mở | `upperOpen[c] = true` (mới) | có, thiếu ghi NVS |
| Đóng ngăn trên | `MAINTENANCE_CLOSE_REFILL` | cổng trên đóng | `upperOpen[c] = false` (mới) | có, thiếu ghi NVS |
| Mở tất cả | `MAINTENANCE_EMPTY_COLUMN` | cổng dưới mở → dừng → cổng trên mở → dừng, cả hai giữ mở; reset bộ đếm tô | cả hai `true` | còn chạy chu trình cũ (mở dưới 5 s rồi đóng), cần sửa |
| Đóng tất cả | `MAINTENANCE_CLOSE_COLUMN` | cổng trên đóng → dừng → cổng dưới đóng → dừng; luôn chạy (đóng an toàn) | cả hai `false` | chưa có |

Mỗi lệnh mất dưới 2 s, nằm gọn trong hạn 30 s nhận lệnh và 90 s hoàn thành của BE. Không cần hằng số thời gian mới trong `app_config.h`.

**Ví dụ lệnh và sự kiện**

```json
// backend → vending/FV-DEV-001/commands
{"schemaVersion":1,"messageId":"6f1c…","machineCode":"FV-DEV-001",
 "payload":{"type":"MAINTENANCE_OPEN_LOWER","commandId":"MC-3f9a…","columnCode":"A"}}

// máy → vending/FV-DEV-001/events
{"schemaVersion":1,"messageId":"a1b2c3d4-41","machineCode":"FV-DEV-001",
 "payload":{"type":"MAINTENANCE_OPEN_LOWER_COMPLETED",
            "details":{"commandId":"MC-3f9a…","columnCode":"A","operation":"OPEN_LOWER"}}}

{"schemaVersion":1,"messageId":"a1b2c3d4-44","machineCode":"FV-DEV-001",
 "payload":{"type":"MAINTENANCE_CLOSE_LOWER_COMPLETED",
            "details":{"commandId":"MC-77c0…","columnCode":"A","operation":"CLOSE_LOWER","bowlCount":1}}}
```

**Sự kiện trả về** (giống mọi lệnh bảo trì, hợp đồng §4.1): `<Lệnh>_ACCEPTED` khi bắt đầu, `_COMPLETED` khi xong, `_REJECTED` nếu không chạy, `_ABORTED` nếu bị dừng giữa chừng. `details` luôn có `commandId`, `columnCode`, `operation`. Lệnh đóng (`CLOSE_LOWER`, `CLOSE_COLUMN`) thêm `bowlCount` = số tô cảm biến rơi đếm được từ lúc mở; chỉ để đối chiếu, BE không chặn khi lệch. Gửi lại cùng `commandId` thì máy trả lại kết quả cũ, không quay servo lần nữa.

| Lý do | Khi nào | BE xử lý |
| --- | --- | --- |
| `REJECTED` `BUSY` | đang có lệnh khác chạy | giữ lệnh, gửi lại sau 5 s |
| `REJECTED` `CONTROLLER_FAULT` | bộ điều khiển đang FAULT | lệnh `FAILED`, Admin gửi `RESET` |
| `REJECTED` `INVALID_COLUMN` / `INVALID_COMMAND_ID` / `UNSUPPORTED_SCHEMA` | lệnh sai dạng | lệnh `FAILED`, log ERROR |
| `ABORTED` `MANUAL_STOP` / `INTERRUPTED_BY_REBOOT` | dừng giữa lúc servo quay | vị trí cổng không chắc: máy vào FAULT `GATE_POSITION_UNKNOWN`, lệnh `NEEDS_RECONCILIATION`, người làm nhìn cổng rồi chọn "Đã mở" hoặc "Đã đóng" |

**Khoá khi cổng mở** (thay quy tắc `COLUMN_OPEN` của #91): khi bất kỳ cổng nào của máy đang mở theo NVS, firmware từ chối `DISPENSE` với `COLUMN_OPEN`. 6 lệnh cổng và `RESET` vẫn chạy theo mọi thứ tự, để người làm luôn đóng được cổng. `MAINTENANCE_REMOVE_ITEM` bỏ hẳn.

**Khởi động lại:** sự kiện `BOOT` thêm `details.openGates`, ví dụ `[{"column":"A","gate":"LOWER"}]`, đọc từ NVS. Giữ `openColumns` cho BE cũ (cột có ít nhất một cổng mở). BE đồng bộ `lower_open`, `upper_open` theo danh sách này.

**Chỗ sửa trong `firmware/`**

- `src/services/MqttService.cpp` (`handleMessage`, dòng \~332–370): nhận 2 loại lệnh mới, map `operation` `OPEN_LOWER`, `CLOSE_LOWER`; bỏ `MAINTENANCE_REMOVE_ITEM`; thêm `openGates` vào `BOOT`.
- `src/application/DispenseController.h/.cpp`: thêm `startMaintenanceOpenLower`, `startMaintenanceCloseLower`; sửa `startMaintenanceEmptyColumn` sang hai bước giữ mở; thêm `startMaintenanceCloseColumn`; ghi `bowlCount` cho lệnh đóng; kiểm khoá cổng mở trước `start()`.
- `src/application/DispenseState.h`: thêm trạng thái `OPENING_MAINT_LOWER`, `CLOSING_MAINT_LOWER`, `CLOSING_ALL_UPPER`, `CLOSING_ALL_LOWER`.
- `src/services/DeviceConfig.cpp/.h`: lưu 4 cờ NVS `gA_lo`, `gA_up`, `gB_lo`, `gB_up`.
- `src/services/SerialCommandService.cpp`: lệnh test qua Serial `OPEN_LOWER A`, `CLOSE_LOWER A`, `OPEN_ALL A`, `CLOSE_ALL A`.
- `test/hw_serial_test.py`: thêm ca thử 6 nút trên máy thật.
- `api-contract/mqtt-contract.md`: bản 1.10.0 (§3, §3.2, §4.1, §4.2 `BOOT`, §6.1) và ví dụ mới trong `api-contract/mqtt/examples/`.

**Thứ tự test trên máy thật:** Mở dưới → Đóng dưới; Mở trên → Đóng trên; Mở tất cả → Đóng tất cả; Mở dưới → rút điện → cắm lại, kiểm `BOOT` báo đúng cổng đang mở và `DISPENSE` bị từ chối; gửi trùng `commandId`, kiểm servo không quay lại.

### ĐX-6. Link báo sự cố riêng cho từng đơn (đã chốt)

**Luồng mới:** Mỗi đơn có một token báo sự cố riêng, sinh khi tạo đơn, **hết hạn sau 7 ngày kể từ lúc tạo đơn**. QR trên kiosk mở `/report/o/{orderToken}`. Trang hiện sẵn máy, mã đơn, món, số tiền, giờ mua ở dạng chỉ đọc. **BE tự gắn đơn và máy**; khách không nhập mã đơn. Một đơn chỉ có một phản ánh mở; gửi lại thì gắn thêm vào phản ánh cũ. Token hết hạn trả 410 với hướng dẫn liên hệ.

**BE**

- `V33`: `orders.report_token VARCHAR(32) UNIQUE` (22 ký tự base64url ngẫu nhiên).
- `customerreport/controller/PublicReportController.java`: thêm `GET /public/order-reports/{orderToken}` và `POST /public/order-reports/{orderToken}/reports`; body không có `orderCode`; kiểm `orders.created_at + 7 ngày`.
- `machine/kiosk/controller/KioskReportLinkController.java`, `customerreport/service/CustomerReportLinks.java`: nhận `orderId`, kiểm tra đơn thuộc máy của kiosk, trả URL theo đơn.
- `customerreport/service/PublicReportService.java`, `ReportOrderVerifier.java`: bỏ đối chiếu mã đơn do khách gõ khi đi qua link đơn.

**FE**

- `pages/PurchasePage.tsx` (`IncidentPanel`): truyền `orderId` của màn hiện tại.
- `routing.ts`: thêm `/report/o/{token}`.
- `pages/IncidentReportPage.tsx`, `features/incident/incident.ts`: chế độ "theo đơn" hiện thông tin đơn chỉ đọc, bỏ ô mã đơn, màn hết hạn.
- `api/mock/customer-reports.ts`: mock 2 endpoint mới.

### ĐX-7. Hai form báo sự cố và xử lý trái cây hư (đã chốt)

**Luồng mới:**

| Form | Hiện ở | Link | Loại sự cố | Trường bắt buộc |
| --- | --- | --- | --- | --- |
| Form 1: Sự cố đơn hàng (liên quan hoàn tiền) | Màn vừa thanh toán xong (đang nhả, đã nhả, nhả lỗi), giữ thêm 2 phút sau khi nhả | Theo đơn (ĐX-6) | Đã trả tiền nhưng không nhận hàng; Nhận sai món; Trái cây hư | **Họ và tên, SĐT, Thông tin chi tiết, Tài khoản ngân hàng** (tên ngân hàng, số tài khoản, chủ tài khoản); thêm ≥ 1 ảnh với Sai món và Trái cây hư |
| Form 2: Sự cố máy | Màn chọn món | Theo máy (token máy hiện có) | Máy lỗi, Màn hình lỗi, Khác | Thông tin chi tiết; liên hệ không bắt buộc |

**Xử lý báo cáo trái cây hư** (hiện chưa có):

1. Khách gửi Form 1 loại "Trái cây hư" kèm ảnh. BE gắn đơn, máy, ngăn, sản phẩm, **lô** của tô đã bán.
2. Admin nhận thông báo, bấm vào ra chi tiết phản ánh: ảnh, thông tin đơn, lô, số phản ánh khác cùng lô.
3. Admin chọn **Xác nhận hoàn tiền** (chuyển khoản vào tài khoản khách đã khai, ghi mã giao dịch → đơn `REFUNDED`) hoặc **Từ chối** (bắt buộc lý do).
4. Khi xác nhận, Admin có thể bấm **Kiểm tra lô**: lô bị tạm ngừng bán (kiosk không bán tô của lô đó), hệ thống tạo phiếu cho Staff ra máy "Mở tất cả" lấy tô cùng lô rồi check-out.
5. Cùng một lô có ≥ 2 phản ánh hư trong 24 giờ: hệ thống tự tạm ngừng bán lô và báo Admin.

**BE**

- `customerreport/enums`: thêm `WRONG_ITEM`, `SPOILED_FRUIT` (thay `PRODUCT_QUALITY`); mỗi form chỉ nhận loại của nó (400 nếu sai).
- `V33`: `customer_reports.contact_name` bắt buộc với loại hoàn tiền; thêm `bank_name`, `bank_account_number`, `bank_account_holder` (mã hoá khi lưu, che bớt số tài khoản trong danh sách, chỉ người có `PAYMENT_REFUND` xem đủ); `product_batches.sale_blocked BOOLEAN`.
- `customerreport/dto`: form info trả `kind: ORDER | MACHINE`, danh sách loại và trường bắt buộc tương ứng; validate đủ 4 trường cho loại hoàn tiền.
- `CustomerReportAdminService`: thêm `POST /customer-reports/{id}/confirm-refund`, `POST /customer-reports/{id}/check-batch`.
- `payment/service` hoàn tiền: thêm lý do `WRONG_ITEM`, `SPOILED_FRUIT` cho đơn đã `COMPLETED` (hiện chỉ có `DISPENSE_FAILED`, `LATE_PAYMENT`).
- Catalog kiosk và chọn đầu cột: bỏ qua tô của lô `sale_blocked`.
- Sửa `docs/customer-reports.md` (hiện ghi "không thu số tài khoản ngân hàng").

**FE**

- `pages/PurchasePage.tsx`: nút "Báo sự cố" ở màn chọn món mở Form 2; trên màn `dispensing`, `paid`, `ended` hiện nút lớn "Có vấn đề với đơn hàng?" mở Form 1.
- `pages/IncidentReportPage.tsx`, `features/incident/incident.ts`: 4 trường bắt buộc và ảnh theo loại.
- `admin/pages/CustomerReportDetailPage.tsx`, `admin/customer-reports.ts`: nút Xác nhận hoàn tiền, Từ chối, Kiểm tra lô; hiện lô và phản ánh cùng lô.
- `admin/pages/RefundsPage.tsx`, `admin/refunds.ts`: hiện tài khoản ngân hàng khách khai để chuyển khoản.
- `admin/pages/BatchesPage.tsx`: nhãn "Tạm ngừng bán" và nút mở lại.

### ĐX-8. Thông báo bấm vào là tới trang xử lý

**Luồng mới:** Chuông dùng API thông báo thật cho cả Admin và Staff. Mỗi thông báo mang sẵn trang đích; bấm vào thì đánh dấu đã đọc và mở đúng trang có nút xử lý.

| Thông báo | Người nhận | Bấm vào mở |
| --- | --- | --- |
| Ngăn sắp hết hàng | Admin | Form tạo việc nạp hàng của máy, đã điền đề xuất |
| Máy lỗi, offline, nhiệt độ, không nhả | Admin | Chi tiết cảnh báo, nút "Giao việc" đặt ở đầu |
| Khách báo sự cố | Admin | Chi tiết phản ánh (nút Hoàn tiền hoặc Giao việc) |
| Cần hoàn tiền | Admin | Trang hoàn tiền, đã chọn sẵn khoản đó |
| Được giao việc | Staff | Chi tiết phiếu, nút "Nhận việc" |
| Phiếu bị huỷ hoặc đổi | Staff | Chi tiết phiếu |
| Staff từ chối việc | Admin | Chi tiết phiếu, nút "Giao lại" |
| Cổng mở quá 15 phút | Staff làm phiếu, Admin | Màn điều khiển ngăn của phiếu |

**BE**

- `V33`: `notifications.type VARCHAR(32)`, `notifications.target_type`, `notifications.target_id`; thêm loại `CUSTOMER_REPORT`, `REFUND_CANDIDATE`, `WORK_ORDER_DECLINED`.
- `notification/dto/NotificationResponse.java`: thêm `type`, `targetType`, `targetId`, `actionPath` (BE tính theo vai trò người nhận để FE chỉ việc điều hướng).
- `notification/service`: thêm `GET /notifications/me?unreadOnly=` có phân trang (đã có), và gửi thông báo khi có phản ánh mới và khi có khoản cần hoàn.

**FE**

- Thay `admin/shell/AlertBell.tsx` và `admin/alert-bell.ts` bằng chuông thông báo: poll `/notifications/me/unread-count` 30 s, mở danh sách `/notifications/me`, bấm thì gọi `/notifications/{id}/read` rồi điều hướng `actionPath`.
- `api/resources.ts`: thêm `notificationsApi`.
- `admin/routes.ts`: hỗ trợ tham số trang đích (ví dụ `/admin/refunds?paymentId=`, `/admin/tickets/new?machineId=&from=low-stock`).

### ĐX-9. Phân trang ở API

**Luồng mới:** Mọi danh sách đều phân trang và lọc ở BE theo một quy ước chung. FE không tải hết rồi lọc, và mỗi màn chỉ gọi số API cố định.

**BE**

- Quy ước: `page` (từ 0), `size` mặc định 20, tối đa 100, `sort`; response `{content, page, size, totalElements, totalPages}` (đang dùng ở `WorkOrderPageResponse`, `NotificationPageResponse`).
- Thêm phân trang cho: `GET /work-orders/{id}/events`, `GET /maintenance-plans/{id}/work-orders`, `GET /work-orders/{id}/attachments`.
- Thêm `GET /machines/{id}/stock-map` (ĐX-4) để bản đồ tồn kho chỉ cần 1 lần gọi thay vì tới 400 trang `/inventory` + 1 lần mỗi ngăn.
- Thêm API gợi ý cho ô chọn: `GET /machines/options?q=`, `/products/options?q=`, `/batches/options?productId=&q=`, `/users/options?role=STAFF&q=`, mỗi API trả tối đa 20 dòng gọn (id, mã, tên).

**FE**

- `admin/options.ts`: ô chọn dùng tìm kiếm theo `q` thay vì tải `size=100`.
- `admin/inventory-map.ts`: dùng `stock-map`.
- `admin/pages/TicketRestockPage.tsx`: bỏ vòng tải lô theo từng sản phẩm, dùng `batches/options`.

## Kịch bản mới sau khi áp dụng đề xuất

9 kịch bản dưới đây phủ mọi actor. Mỗi dòng là một bước: ai làm gì, và hệ thống (BE, kiosk, ESP32) phản hồi thế nào. Cột cuối ghi đề xuất liên quan.

### KM-01. Khách mua thành công

| # | Actor | Hành động | Hệ thống phản hồi | ĐX |
| --- | --- | --- | --- | --- |
| 1 | Khách | Chọn món trên kiosk | BE giữ tô đầu cột (bỏ qua lô tạm ngừng bán), tạo đơn kèm `report_token` hạn 7 ngày, kiosk hiện QR payOS | 6, 7 |
| 2 | Khách | Chuyển khoản | payOS gọi webhook, đơn `PAID`, BE gửi `DISPENSE` qua MQTT | — |
| 3 | ESP32 | Nhả tô, báo `DISPENSE_COMPLETED` | Đơn `COMPLETED`; kiosk hiện "Mời lấy trái cây" và nút "Có vấn đề với đơn hàng?" (Form 1) trong 2 phút | 7 |
| 4 | Hệ thống | Health check sau bán | Nếu ngăn xuống ≤ ngưỡng: sang KM-03 | 4 |

### KM-02. Đã trả tiền nhưng máy không nhả

| # | Actor | Hành động | Hệ thống phản hồi | ĐX |
| --- | --- | --- | --- | --- |
| 1 | ESP32 | Báo `DISPENSE_ABORTED` hoặc hết giờ | Đơn `DISPENSE_FAILED`, máy `MAINTENANCE`, cảnh báo `DISPENSE_FAILED`, khoản tiền vào "Cần hoàn tiền" | — |
| 2 | Kiosk | Hiện "Máy chưa nhả được hàng" + QR Form 1 của đơn | Link `/report/o/{orderToken}` | 6, 7 |
| 3 | Khách | Quét QR, thấy sẵn máy, mã đơn, số tiền; điền đủ họ tên, SĐT, thông tin chi tiết, tài khoản ngân hàng; gửi | Thiếu trường nào thì báo lỗi ngay tại trường đó. Đủ: phản ánh gắn đúng đơn và máy, gắn vào phiếu `INCIDENT` của máy | 6, 7 |
| 4 | Admin | Nhận thông báo "Khách báo không nhận hàng ORD-…", bấm vào | Mở thẳng chi tiết phản ánh có nút Giao việc và Hoàn tiền | 8 |
| 5 | Admin | Giao phiếu cho Staff | Staff nhận thông báo "Được giao việc" | 3, 8 |
| 6 | Staff | Nhận việc, tới máy, chụp ảnh check-in | Không có ảnh thì không check-in được; có ảnh: phiếu `IN_PROGRESS` | 3 |
| 7 | Staff | "Mở ngăn dưới", lấy tô kẹt, "Đóng ngăn dưới", chọn **Giao tay cho khách** (khách còn ở máy) hoặc **Bỏ đi** | Giao tay: đơn `COMPLETED` (đã giao tay), rời "Cần hoàn tiền", phản ánh tự đóng. Bỏ đi: tô `REMOVED` | 5 |
| 8 | Admin | Nếu bỏ đi: chuyển khoản vào tài khoản khách đã khai, ghi mã giao dịch | Đơn `REFUNDED` | 7 |
| 9 | Staff | Chụp ảnh check-out | Không có ảnh thì không xong được; có ảnh: phiếu `DONE`, cảnh báo đóng, máy tự về `ACTIVE`, hồ sơ làm việc được lưu | 3 |

### KM-03. Ngăn sắp hết hàng và nạp hàng

| # | Actor | Hành động | Hệ thống phản hồi | ĐX |
| --- | --- | --- | --- | --- |
| 1 | Admin | (Một lần) đặt ngưỡng 3 tô và mức nạp 10 tô cho ngăn A2 | Lưu vào `machine_slots` | 4 |
| 2 | Hệ thống | Health check thấy A2 còn 3 tô | Cảnh báo `LOW_STOCK` kèm "đề xuất nạp 7 tô, lô L-1205"; thông báo Admin | 4, 8 |
| 3 | Admin | Bấm thông báo | Mở form việc nạp hàng của máy, dòng A2 = 7 tô đã điền | 4, 8 |
| 4 | Admin | Chọn Staff, bấm Giao | Phiếu `ASSIGNED`, Staff nhận thông báo | 3 |
| 5 | Staff | Nhận việc → tới máy → chụp ảnh check-in | Máy `MAINTENANCE`, kiosk hiện "Đang bảo trì" | 3 |
| 6 | Staff | A2: "Mở ngăn trên", nạp 7 tô, "Đóng ngăn trên", xác nhận 7 tô lô L-1205 | ESP32 mở và đóng cổng trên; BE ghi 7 tô `AVAILABLE`, so với số cảm biến | 5 |
| 7 | Staff | Chụp ảnh check-out | Phiếu `DONE`, `LOW_STOCK` tự đóng, máy tự về `ACTIVE` | 3 |

### KM-04. Xả tô hết hạn rồi nạp lại

| # | Actor | Hành động | Hệ thống phản hồi | ĐX |
| --- | --- | --- | --- | --- |
| 1 | Hệ thống | Thấy ngăn có tô hết hạn | Cảnh báo `PRODUCT_EXPIRED`, đề xuất "xả rồi nạp 10 tô" | 4 |
| 2 | Admin | Bấm thông báo, giao việc | Phiếu nạp hàng có bước xả ngăn | 3, 8 |
| 3 | Staff | Nhận → check-in → "Mở tất cả" → lấy hết tô cũ → "Đóng tất cả" | Hộp thoại hỏi số tô lấy ra (lý do Hết hạn); tô cũ `REMOVED` | 5 |
| 4 | Staff | "Mở ngăn trên" → nạp tô mới → "Đóng ngăn trên" | Hộp thoại hỏi số tô nạp theo lô; BE ghi `LOAD` | 5 |
| 5 | Staff | Check-out | Phiếu `DONE`, cảnh báo đóng, máy tự về `ACTIVE` | 3 |

### KM-05. Khách báo trái cây hư

| # | Actor | Hành động | Hệ thống phản hồi | ĐX |
| --- | --- | --- | --- | --- |
| 1 | Khách | Lấy hàng xong, thấy hư; quét QR Form 1 trên kiosk (hoặc mở lại link trong 7 ngày) | Form hiện sẵn máy, mã đơn, món | 6, 7 |
| 2 | Khách | Chọn "Trái cây hư", chụp ảnh, điền đủ họ tên, SĐT, thông tin chi tiết, tài khoản ngân hàng | BE gắn đơn, máy, ngăn, lô; đếm phản ánh cùng lô | 7 |
| 3 | Admin | Bấm thông báo | Chi tiết phản ánh: ảnh, đơn, lô, phản ánh khác cùng lô | 8 |
| 4 | Admin | "Xác nhận hoàn tiền": chuyển khoản, ghi mã giao dịch; hoặc "Từ chối" kèm lý do | Đơn `REFUNDED` (lý do `SPOILED_FRUIT`) hoặc phản ánh bị từ chối | 7 |
| 5 | Admin | (Tuỳ chọn) "Kiểm tra lô" | Lô tạm ngừng bán; phiếu cho Staff lấy tô cùng lô | 7 |
| 6 | Staff | Nhận → check-in → "Mở tất cả" → lấy tô cùng lô → "Đóng tất cả" → check-out | Tô cùng lô `REMOVED` (lý do Hỏng), máy tự về `ACTIVE` | 3, 5 |

### KM-06. Khách báo máy lỗi từ màn chọn món

| # | Actor | Hành động | Hệ thống phản hồi | ĐX |
| --- | --- | --- | --- | --- |
| 1 | Khách | Bấm "Báo sự cố" ở màn chọn món, quét QR | Form 2 của máy: Máy lỗi, Màn hình lỗi, Khác | 7 |
| 2 | Khách | Mô tả, chụp ảnh (tuỳ chọn), gửi | Phản ánh mới, phiếu `INCIDENT` của máy được tạo hoặc gắn thêm | 7 |
| 3 | Admin | Bấm thông báo | Chi tiết phản ánh, giao việc hoặc từ chối (spam) | 8 |
| 4 | Staff | Nhận → check-in → sửa → check-out | Như KM-03 bước 5–7 | 3 |

### KM-07. Lỗi phần cứng hoặc máy mất kết nối

| # | Actor | Hành động | Hệ thống phản hồi | ĐX |
| --- | --- | --- | --- | --- |
| 1 | ESP32 / Hệ thống | Gửi `FAULT`, hoặc quá 180 s không có tin | Cảnh báo `HARDWARE_FAULT` / `MACHINE_OFFLINE`; lỗi nặng thì máy `MAINTENANCE` | — |
| 2 | Admin | Bấm thông báo | Chi tiết cảnh báo, nút "Giao việc" ở đầu | 8 |
| 3 | Admin | Giao việc bảo trì, hoặc gửi `RESET` nếu là `CONTROLLER_FAULT` | `RESET` thành công thì cảnh báo tự đóng | 1 |
| 4 | Staff | Nhận → check-in → sửa → check-out | Máy tự về `ACTIVE` | 3 |

### KM-08. Admin tự làm tại máy

| # | Actor | Hành động | Hệ thống phản hồi | ĐX |
| --- | --- | --- | --- | --- |
| 1 | Admin | Đang ở máy, bấm "Tự làm" trên cảnh báo | Tạo phiếu giao cho chính Admin, trạng thái `ACCEPTED` | 1, 3 |
| 2 | Admin | Chụp ảnh check-in, dùng 6 nút ngăn, chụp ảnh check-out | Giống Staff; hồ sơ làm việc ghi tên Admin | 1, 5 |

### KM-09. Admin xem lại công việc của Staff

| # | Actor | Hành động | Hệ thống phản hồi | ĐX |
| --- | --- | --- | --- | --- |
| 1 | Admin | Mở phiếu `DONE`, tab "Hồ sơ làm việc" | Người làm, giờ nhận, check-in, check-out, tổng thời gian; 2 ảnh; từng lần bấm nút ngăn; số tô nạp/lấy/giao tay theo ngăn; ghi chú | 3 |
| 2 | Admin | Thấy bất thường (ảnh trùng, lệch số cảm biến) | Ghi chú vào phiếu hoặc tạo phiếu mới; phiếu cũ không mở lại | 3 |

## Thứ tự triển khai và việc còn mở

Nên làm theo 4 đợt, mỗi đợt một PR BE và một PR FE (FE sửa ở cả 2 thư mục). Đợt 1 gỡ được nhiều vướng nhất và không cần đổi firmware.

| Đợt | Gồm | Vì sao thứ tự này |
| --- | --- | --- |
| 1 | ĐX-1, ĐX-2, ĐX-3 | Quyền và vòng đời phiếu là nền cho mọi luồng sau |
| 2 | ĐX-8, ĐX-4 | Thông báo có trang đích cần vòng đời phiếu mới; cảnh báo sắp hết dùng thông báo mới |
| 3 | ĐX-6, ĐX-7 | Chỉ đụng kiosk, form công khai và hoàn tiền, độc lập với phiếu |
| 4 | ĐX-5, ĐX-9 | ĐX-5 cần 2 lệnh firmware mới; ĐX-9 làm dần song song |

Đã chốt ngày 11/12/2026: bỏ màn phân quyền; check-in và check-out bắt buộc ảnh, không GPS, máy tự về `ACTIVE`, có hồ sơ làm việc; 6 nút ngăn, cho giao tay tô kẹt; link đơn do BE gắn, hết hạn 7 ngày; form hoàn tiền bắt buộc họ tên, SĐT, thông tin chi tiết, tài khoản ngân hàng.

Chốt thêm: thông tin tài khoản ngân hàng của khách được xoá sau 30 ngày kể từ lúc hoàn tiền hoặc từ chối (job dọn dẹp hằng ngày ở BE). Lệnh firmware cho 6 nút đã có đặc tả đầy đủ trong ĐX-5.

Tài liệu này chưa được đưa vào bộ báo cáo. Nếu đưa vào, bản mới sẽ được cập nhật lên thư mục Google Drive của dự án.
