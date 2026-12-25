# Fruit Vending Machine

Hệ thống máy bán trái cây tự động, gồm kiosk tại máy, bộ điều khiển phần cứng ESP32 và hệ thống quản trị tập trung.

> **Trạng thái hiện tại:** backend đã có Flyway, JPA mappings, common foundation, User/Role persistence, JWT login/stateless authentication, Initial Admin Bootstrap, nền ADMIN/STAFF method authorization, Swagger/OpenAPI và health check. Đã có User Management API dành cho ADMIN, Product Management, Machine Management và Machine Slot Management API (ADMIN đọc/ghi, STAFF chỉ đọc); đã có Product Batch Management (ADMIN/STAFF tạo và đọc lô bất biến). Đã có refresh token và đổi mật khẩu (issue #141). Các nghiệp vụ mua hàng/payment/dispense dưới đây là thiết kế mục tiêu, chưa được triển khai đầy đủ; các phần còn lại có thể vẫn là placeholder.

Hướng dẫn chạy backend, cấu hình `JWT_SECRET`, Swagger và login: [JWT authentication](docs/jwt-authentication.md).
Hợp đồng API cho frontend: [api-contract/api.yaml](api-contract/api.yaml).
Database chưa có ADMIN cần cấu hình lần đầu: [Initial Admin Bootstrap](docs/initial-admin-bootstrap.md).
Quyền ADMIN/STAFF, `@PreAuthorize` và lỗi 401/403: [Authorization](docs/admin-staff-authorization.md).
API tạo STAFF, phân trang/lọc, cập nhật hồ sơ và trạng thái: [User Management](docs/user-management.md).
API danh mục sản phẩm, SKU, giá và ACTIVE/INACTIVE: [Product Management](docs/product-management.md).

API lô sản phẩm, thời gian sản xuất/hết hạn và người tạo: [Product Batch Management](docs/product-batch-management.md).
API danh tính, cấu hình môi trường và trạng thái quản trị máy: [Machine Management](docs/machine-management.md).
API vị trí slot, sức chứa và trạng thái slot theo máy: [Machine Slot Management](docs/machine-slot-management.md).

## Tổng quan kiến trúc

```text
Người dùng
    │ chạm màn hình / quét QR
    ▼
Kiosk (web /buy) ── REST ──> Backend ── MQTT ──> ESP32 ──> Servo, cảm biến
    │ REST / kênh trạng thái backend
    └──────────────────> Backend (Spring Boot)
                               │
                               ├── PostgreSQL
                               ├── MQTT: lệnh nhả hàng, sự kiện, trạng thái máy (docs/mqtt-dispense.md)
                               ├── Cổng thanh toán QR
                               └── Web quản trị (React)
```

### Luồng mua hàng

1. Khách chọn sản phẩm trên **kiosk**.
2. Kiosk gọi `POST /api/v1/orders`; backend kiểm tra/giữ hàng và tạo Order = PENDING_PAYMENT.
3. Backend tạo QR payment; kiosk hiển thị QR.
4. Khách thanh toán; provider gửi webhook về backend.
5. Backend verify payment và chuyển Order = PAID.
6. Backend tạo DispenseCommand (mã `D-…`) trong cùng transaction và gửi lệnh qua MQTT
   `vending/<mãMáy>/commands` sau khi commit.
7. ESP32 nhận lệnh, báo `DISPENSE_ACCEPTED`; backend chuyển Order = DISPENSING.
8. ESP32 điều khiển servo và báo `DISPENSE_COMPLETED` hoặc `DISPENSE_ABORTED` qua `vending/<mãMáy>/events`.
9. Backend kiểm tra máy/lệnh/trạng thái, xử lý idempotent: command SUCCESS, allocation DISPENSED, item SOLD,
   Order COMPLETED; thất bại hoặc hết giờ thì Order/item DISPENSE_FAILED để nhân viên xử lý.
10. Kiosk poll trạng thái đơn và hiển thị "Máy đang nhả hàng", "Mời lấy trái cây" hoặc báo lỗi kèm mã đơn.

Kiosk và ESP32 không bao giờ tự đánh dấu PAID. Lệnh chưa có phản hồi được gửi lại cùng mã; firmware không nhả
hai lần cho một mã. Chi tiết topic, envelope và cách chạy local: [docs/mqtt-dispense.md](docs/mqtt-dispense.md).

Backend là nguồn dữ liệu chính. Kiosk không duy trì hàng đợi đồng bộ giao dịch khi mất điện/mất mạng.

## Cấu trúc repository

```text
.
├─ apps/
│  ├─ kiosk/              # Electron + React: giao diện và điều phối tại máy
│  └─ web/                # React: dashboard quản trị
├─ backend/               # Java + Spring Boot: API, nghiệp vụ, payment, MQTT
├─ firmware/              # ESP-IDF + C++: chương trình cho ESP32
├─ packages/
│  ├─ contracts/          # TypeScript types/DTO dùng chung cho các ứng dụng web
│  ├─ protocol/           # Giao thức Serial và MQTT, hằng số/mã dùng chung
│  └─ config/             # Cấu hình dùng chung: lint, TypeScript, build
├─ api-contract/
│  └─ api.yaml            # Hợp đồng API REST (OpenAPI) giữa frontend và backend
├─ infra/
│  ├─ docker-compose.yml  # Môi trường local: PostgreSQL, Mosquitto, backend
│  ├─ db/                 # Cấu hình/dữ liệu khởi tạo database nếu cần
│  └─ mosquitto/          # Cấu hình MQTT broker
├─ docs/                  # Tài liệu kiến trúc, giao thức, phần cứng
├─ scripts/
│  ├─ virtual_machine.py      # Máy ảo đóng vai ESP32 qua MQTT cho mọi luồng (`--help`, lệnh `help` trong console)
│  ├─ payment_test_data.py    # Tạo dữ liệu, đặt hàng, thanh toán MOCK
│  └─ simulate-controller.ts  # Giả lập ESP32 phục vụ phát triển kiosk
├─ .github/workflows/     # CI/CD với GitHub Actions (khi được bổ sung)
└─ README.md
```

## Phân công theo khu vực

| Nhóm | Nơi làm việc chính | Trách nhiệm |
| --- | --- | --- |
| Kiosk | `apps/kiosk` | UI cảm ứng, hiển thị QR, gọi backend, giao tiếp Serial với ESP32 |
| Web quản trị | `apps/web` | Quản lý máy, sản phẩm, tồn kho, giao dịch và cảnh báo |
| Backend | `backend` | Spring Boot API, PostgreSQL, xác thực, webhook thanh toán, MQTT |
| Firmware | `firmware` | Motor, cảm biến rơi hàng, nhiệt độ, cơ chế an toàn và Serial protocol |
| Hạ tầng | `infra` | Docker Compose, PostgreSQL, Mosquitto và cấu hình môi trường |
| Phân tích/tích hợp | `api-contract`, `packages/protocol`, `docs` | Chuẩn hoá API, giao thức và tài liệu kỹ thuật |

## Các nguyên tắc tích hợp

- Không lưu API key hoặc secret thanh toán trong kiosk hay repository. Dùng biến môi trường và GitHub Secrets.
- Mọi thay đổi API REST phải cập nhật `api-contract/api.yaml` trước hoặc cùng lúc với backend/frontend.
- Mọi lệnh Serial giữa kiosk và ESP32 phải được mô tả trong `packages/protocol` và tài liệu tương ứng.
- ESP32 chỉ xử lý các việc thời gian thực: điều khiển motor, đọc cảm biến, nhiệt độ và bảo vệ an toàn. Không đưa logic thanh toán xuống firmware.
- Trạng thái Order do backend quản lý: `PENDING_PAYMENT`, `PAID`, `DISPENSING`, `COMPLETED` và các trạng thái lỗi/hủy/hoàn tiền theo Flyway. `SUCCESS` là trạng thái của Payment/DispenseCommand, không phải Order.

## Công nghệ dự kiến

| Thành phần | Công nghệ |
| --- | --- |
| Kiosk | Electron, React, TypeScript |
| Admin web | React, TypeScript |
| Backend | Java 21, Spring Boot 3, Spring Data JPA |
| Database | PostgreSQL, Flyway |
| Messaging | MQTT, Mosquitto |
| Firmware | ESP-IDF, C++ |
| Local development | Docker Compose |
| CI/CD | GitHub Actions |

## Frontend web — `apps/web`

Ứng dụng web (React 19, TypeScript, Vite) gồm trang giới thiệu, đăng nhập, khu quản trị admin/staff và
màn hình mua hàng kiosk. Hiện toàn bộ dùng dữ liệu mẫu trên trình duyệt; chưa kết nối backend, cổng
thanh toán hay phần cứng. Không có tài khoản đăng nhập demo.

```powershell
cd apps/web
npm ci
npm run dev
```

| Đường dẫn | Nội dung |
| --- | --- |
| `/` | Giới thiệu hệ thống và liên hệ hợp tác đặt máy |
| `/login` | Đăng nhập (cần cấu hình `VITE_AUTH_LOGIN_URL`) |
| `/admin`, `/admin/machines`, `/admin/products`, `/admin/inventory`, `/admin/transactions`, `/admin/tasks`, `/admin/staff` | Dashboard quản trị |
| `/staff?staff=s1` | Luồng công việc nhân viên mẫu |
| `/buy` | Kiosk: tối đa 2 sản phẩm/trang, tự chuyển sau 30 giây, QR minh họa hết hạn sau 90 giây, mỗi đơn 1 hộp |

Lệnh: `npm run dev | build | preview | lint | test` (44 test). Biến môi trường: `VITE_AUTH_LOGIN_URL`,
`VITE_PARTNERSHIP_EMAIL`, `VITE_PARTNERSHIP_PHONE`. Chi tiết: [apps/web/README.md](apps/web/README.md),
[auth](apps/web/docs/auth-integration.md), [landing](apps/web/docs/landing-page.md),
[admin](apps/web/docs/admin-implementation.md), [kiosk/thanh toán](apps/web/docs/purchase-flow.md).
Khi nối backend, dùng [api-contract/api.yaml](api-contract/api.yaml) và [JWT authentication](docs/jwt-authentication.md).

## Bắt đầu đóng góp

1. Đọc phần thư mục liên quan đến nhóm của bạn và các tài liệu trong `docs/`.
2. Thống nhất API trước khi frontend/backend triển khai tính năng mới.
3. Tạo branch từ `dev` mới nhất: tính năng dùng `feature/<issue-number>-<description>`, issue báo lỗi (ví dụ nhãn `[BUG]`) dùng `fix/<issue-number>-<description>`, tài liệu dùng `docs/`. Ví dụ: `feature/6-jwt-authentication` hoặc `fix/27-duplicate-payment-webhook`. Phần mô tả dùng chữ thường kebab-case.
4. Không commit file môi trường, mật khẩu, token hay khóa của cổng thanh toán.

Các hướng dẫn chạy, biến môi trường và quy ước code sẽ được bổ sung khi từng module bắt đầu được triển khai.

## Inventory Management — Issue #22

Backend hỗ trợ nạp/lấy từng hộp, tra cứu và thống kê tồn kho, lịch sử append-only cho
ADMIN/STAFF. Kiểm tra schema thực tế trước triển khai cho thấy lịch sử chưa có lý do
và trạng thái trước/sau; V9 bổ sung ba cột nullable, giữ nguyên V1–V8 và dữ liệu cũ.
Xem [API, quy tắc tồn kho và cách kiểm thử Swagger](docs/inventory-management.md).

## Core integration tests — Issue #24

Chạy `mvn clean verify` trong module backend/ với Java21, Maven và Docker. Tests dùng
PostgreSQL18 Testcontainers riêng, kiểm toàn bộ M1 management, Flyway/JPA/JWT/RBAC và
atomicity/concurrency của inventory. [Hướng dẫn testing/CI](docs/core-integration-testing.md)
mô tả hạ tầng dùng chung, isolation, reports và GitHub Actions backend workflow.

## Staging: MQTT qua TLS — Issue #59

Trên staging broker chỉ nhận MQTT qua TLS 1.2+ ở cổng 8883 (`mqtt.<staging-domain>`, chứng chỉ Let's Encrypt); 1883 không mở ra ngoài.
Cách dựng broker, cấp/gia hạn chứng chỉ, firewall và tài khoản máy: [infra/mosquitto/README.md](infra/mosquitto/README.md).
Quy tắc kết nối cho backend và ESP32: [api-contract/mqtt-contract.md](api-contract/mqtt-contract.md) §8.1.

Biến môi trường của backend trên staging (giá trị bí mật chỉ nằm trong `.env`, không commit):

```text
SPRING_PROFILES_ACTIVE=prod,staging
MQTT_ENABLED=true
MQTT_BROKER_URL=ssl://mqtt.<staging-domain>:8883
MQTT_REQUIRE_TLS=true
MQTT_USERNAME=backend
MQTT_PASSWORD=<secret>
MQTT_TRUSTSTORE_PATH=          # chỉ khi dùng CA riêng (PKCS12)
MQTT_TRUSTSTORE_PASSWORD=
```

Local vẫn dùng `tcp://127.0.0.1:1883` không TLS (`docker compose -f infra/docker-compose.yml up -d`).

## Giảm giá hàng sắp hết hạn — Issue #61

Bát thuộc lô hết hạn trong ngày (giờ Việt Nam) được bán giảm giá theo setting Admin (mặc định 50 %), giá chốt khi tạo đơn.
Mọi "ngày kinh doanh" (mã đơn, giảm giá) dùng `BUSINESS_ZONE` (mặc định `Asia/Ho_Chi_Minh`).
Xem [docs/near-expiry-pricing.md](docs/near-expiry-pricing.md).

## Lệnh bảo trì từ xa — Issue #64

Khi máy ở MAINTENANCE, Staff/Admin bỏ hộp đầu cột, xả cột, mở/đóng cổng nạp qua portal; Admin gửi RESET. Tồn kho chỉ đổi khi máy
báo COMPLETED (hoặc Staff đối soát DONE). Xem [docs/maintenance-commands.md](docs/maintenance-commands.md).

## Work order — Issue #66

Việc nạp hàng, bảo trì, sự cố tại máy: Admin tạo/giao (hoặc tạo từ cảnh báo, hoặc tự làm), Staff nhận việc, check-in kèm ảnh (máy dừng bán) và check-out kèm ảnh (xong, máy bán lại),
cảnh báo liên kết được đóng, lịch sử đầy đủ và thông báo trên portal. Xem [docs/work-orders.md](docs/work-orders.md).

## Nạp hàng — Issue #68

Admin xem gợi ý nạp từng cột và lập work order RESTOCK có dòng; Staff xả tô cũ bằng lệnh bảo trì, nạp tô theo dòng (giữ đúng FIFO và
hạn dùng) rồi hoàn thành với đối soát planned/loaded; cảnh báo tồn kho đóng ngay. Nạp trực tiếp chỉ còn cho ADMIN.
Xem [docs/restock.md](docs/restock.md).

## Check-in / check-out và hồ sơ công việc — Issue #82, #109

Không còn bước Admin duyệt. Staff nhận hoặc từ chối việc (có lý do), check-in và check-out đều bắt buộc có ảnh chụp tại máy; check-out xong là
DONE, cảnh báo liên kết được đóng và máy bán lại nếu không còn ai đang làm. Checklist chỉ bắt buộc với việc sinh từ lịch bảo trì. Admin xem lại
bằng `GET /api/v1/work-orders/{id}/work-log`: giờ giấc, ảnh (URL ký, Azure private, kèm cờ cảnh báo), lệnh máy, số tô nạp / gỡ, ghi chú.

## Lịch bảo trì định kỳ — Issue #70

Admin lập kế hoạch bảo trì theo máy (mỗi N ngày, báo trước, giờ hạn, người nhận); hệ thống tự tạo work order MAINTENANCE khi tới hạn
và tính hạn kế tiếp khi hoàn thành. Mọi ngày theo giờ Việt Nam. Xem [docs/maintenance-plans.md](docs/maintenance-plans.md).

## Lô theo dòng nạp, tồn kho theo lô, lịch theo ngày/tuần/tháng/năm — Issue #128

- Dòng nạp hàng nhận `batchId` (POST / PATCH; PATCH `null` bỏ chọn). Màn hình dòng hiện lô cần nạp: lô Admin đã chọn (`batchChosen: true`)
  hoặc lô FEFO mặc định. Staff nạp qua `POST …/restock-lines/{lineId}/loads`, không cần gửi `batchId`; gửi lô khác lô đã chọn → 409 `BATCH_NOT_LINE_BATCH`.
- `GET /api/v1/inventory/batch-stock` (phân trang, lọc `stock`, sắp xếp `sort`) và `/batch-stock/summary`: khai báo, đã nạp, trong máy, đã bán, đã gỡ, còn lại theo lô.
- Kế hoạch bảo trì có `repeatUnit` DAILY / WEEKLY / MONTHLY / YEARLY (MONTHLY 31/01 → 28/02); không có thì vẫn mỗi `intervalDays` ngày.

## Ngăn phải xả trước khi nạp — Issue #130

- Ngăn cần xả (tô hết hạn, lỗi nhả, hết hạn trong ngày, lô bị khoá bán, tô đầu chặn cột — gợi ý `EMPTY_THEN_LOAD`) luôn có task xả trong
  work order RESTOCK: hệ thống thêm task `EMPTY_COLUMN` ("Xả ngăn trước khi nạp") khi thêm dòng nạp và lại lúc check-in nếu ngăn chưa có.
- Ngăn cần xả được lập tới đủ sức chứa; ngăn khác chỉ tới chỗ trống (sức chứa trừ số tô đang có), quá thì 400 `fieldErrors.plannedQuantity`.
- Nạp khi task xả còn OPEN → 409 `REMOVAL_RESULT_REQUIRED` kèm `fieldErrors.taskId`: Staff ghi số tô đã lấy ra (`/result`) rồi nạp.
- Dòng nạp có `slotStock` (`physical`, `capacity`, `freeSpace`) và `removalTask` (`taskId`, `type`, `status`, `expectedCount`).

## Chỉ người được giao mới làm công việc — Issue #132

- Admin không còn làm thay Staff: check-in / check-out, ảnh, tick checklist, task, nạp hàng, điều khiển cột, đối soát, gỡ tô bằng tay chỉ
  dành cho người được giao. Admin thấy công việc nhưng không được giao → 403 `NOT_ASSIGNEE`; người không thấy → 404.
- Muốn làm tiếp: Admin tự giao lại cho mình (`POST /work-orders/{id}/assign`, IN_PROGRESS giữ nguyên). Ghi chú, giao, huỷ, sửa, checklist
  trước check-in vẫn là của Admin. Thay cho quy tắc #104 (BR-29) "quản lý được làm thay".

## Quy tắc X5, X6a, X6c, X7 — Issue #134

- **X5:** huỷ phiếu sinh từ lịch bảo trì không dời ngày của lịch; lịch ghi `lastGenerationNote = OCCURRENCE_CANCELLED` và báo Admin một lần.
  Lịch chạy tự động không tạo lại; Admin bấm "Tạo phiếu ngay" (`POST /maintenance-plans/{id}/generate-now`) hoặc sửa ngày. Migration V46.
- **X6a:** cảnh báo làm máy dừng tạo phiếu **INCIDENT** (nguồn ALERT), không còn MAINTENANCE; máy đã có phiếu ALERT chưa xong (INCIDENT hoặc MAINTENANCE cũ) thì gắn vào phiếu đó.
- **X6c:** "Đã hoàn tiền" chỉ do ghi nhận hoàn tiền: `resolve` với `REFUNDED` → 400; đơn lỗi nhả hàng đã thanh toán chưa hoàn → `FIXED` / `NO_ACTION_NEEDED` → 409 `REFUND_REQUIRED`.
- **X7:** ngăn chỉ có việc rút hộp kẹt không mở cửa trên (409 `JAM_LOWER_GATE_ONLY`).

## Staff chỉ xem tồn kho và đơn của máy mình đang làm — Issue #136 (X4)

- Staff (không có `WORK_ORDER_READ_ALL`) chỉ đọc tồn kho của các máy có công việc giao cho mình đang ASSIGNED / ACCEPTED / IN_PROGRESS: máy khác
  → 404, danh sách không ghi `machineId` chỉ còn các máy đó. Tồn kho theo lô (`/inventory/batch-stock`) không đổi.
- Đơn hàng: Staff chỉ liệt kê `GET /orders?machineId=…&status=DISPENSE_FAILED` của máy trong phạm vi (khác → 403 `ORDER_SCOPE_RESTRICTED`) và xem
  chi tiết đơn kẹt của máy đó hoặc đơn mình đã giao tay (khác → 404). Migration V47: STAFF bỏ quyền `INVENTORY_WRITE`.

## Nhật ký thao tác đầy đủ hơn — Issue #137 (X6d)

- Thêm vào `audit_logs` (màn "Nhật ký thao tác"): tạo / sửa / đổi trạng thái sản phẩm, tạo lô, vòng đời phiếu công việc (tạo, sửa, giao, bỏ giao,
  nhận, từ chối, check-in, check-out, huỷ, gắn / gỡ cảnh báo), task theo cột, dòng nạp hàng, xác nhận / xử lý cảnh báo bằng tay.
- Mỗi thao tác một dòng, cùng transaction với thay đổi: người làm (null = hệ thống), mã thao tác, đối tượng, ảnh chụp trước / sau ngắn (không URL,
  không thông tin ngân hàng, chữ dài cắt 200 ký tự), IP. Danh sách mã: schema `AuditAction` / `AuditEntityType` trong `api.yaml`.
- Từ 25/12/2026 ghi thêm: đăng ký / sửa / đổi trạng thái máy (`MACHINE_CREATED`, `MACHINE_UPDATED`, `MACHINE_STATUS_CHANGED`), thêm / sửa / đổi trạng
  thái ngăn (`MACHINE_SLOT_*`, đối tượng là máy, ngăn ở `newValue.slotCode`), tạo / sửa / khoá tài khoản (`USER_CREATED`, `USER_UPDATED`,
  `USER_STATUS_CHANGED`; không ghi email, số điện thoại, mật khẩu, chỉ có `phoneChanged`). Sửa mà không đổi gì thì không có dòng nào.

## Mỗi tài khoản chỉ có một phiên đăng nhập — Issue #200, #202

- Đăng nhập ở nơi mới (Admin hay Staff) → mọi phiên cũ của tài khoản đó kết thúc ngay: request kế tiếp và refresh trả 401 `SESSION_REPLACED`, kết nối realtime đóng
  4401 lý do `SESSION_REPLACED`. Phiếu đang làm giữ nguyên, làm tiếp ở nơi mới; kiosk không ảnh hưởng.
- Đăng xuất thì access token của phiên đó cũng bị từ chối ngay. Script đăng nhập bằng tài khoản Admin (ví dụ `scripts/payment_test_data.py`) sẽ đăng xuất
  trình duyệt đang dùng tài khoản đó: nên dùng tài khoản Admin riêng cho script.

## Refresh token và đổi mật khẩu — Issue #141

- Đăng nhập trả access token 15 phút và refresh token (phiên 7 ngày kể từ lúc đăng nhập). `POST /api/v1/auth/refresh` đổi lấy cặp mới (refresh token
  dùng một lần; dùng lại token cũ → kết thúc cả phiên), `POST /api/v1/auth/logout` kết thúc phiên.
- `POST /api/v1/auth/change-password`: mật khẩu hiện tại, mật khẩu mới, nhập lại; đăng xuất mọi phiên khác ngay. Sai mật khẩu hiện tại 5 lần trong
  15 phút → 429. Cấu hình: `JWT_EXPIRATION_SECONDS` (900), `JWT_REFRESH_EXPIRATION_SECONDS` (604800). Xem [docs/jwt-authentication.md](docs/jwt-authentication.md).

## Refresh token gửi hai lần, audit phiên đăng nhập — Issue #155

- Refresh thành công ở server nhưng trình duyệt không nhận được câu trả lời (tải lại trang, mạng chập chờn, máy ngủ): gửi lại token cũ trong
  `JWT_REFRESH_REUSE_GRACE_SECONDS` (60 s) → nhận cặp mới, phiên không bị đăng xuất. Quá thời gian đó, hoặc phiên đã đi tiếp → vẫn kết thúc phiên.
- Audit log ghi `LOGIN`, `LOGIN_FAILED` (chỉ tài khoản có thật), `LOGOUT`, `SESSION_REVOKED` (lý do trong `new_value`); không bao giờ có token / mật khẩu.

## Quên mật khẩu — Issue #143

- `POST /api/v1/auth/forgot-password` luôn trả 202 cùng một câu, dù email có đăng ký hay không; tài khoản ACTIVE nhận email chứa link dùng một lần,
  hiệu lực 15 phút (`PASSWORD_RESET_URL?token=...`). `POST /auth/reset-password/verify` kiểm tra link, `POST /auth/reset-password` đặt mật khẩu mới:
  mọi phiên kết thúc, không tự đăng nhập, người dùng nhận email "Mật khẩu FreshVend đã được đổi" (cả khi đổi mật khẩu bình thường).
- Cấu hình mail: `MAIL_HOST`, `MAIL_PORT`, `MAIL_USERNAME`, `MAIL_PASSWORD` (bí mật), `MAIL_FROM`, `MAIL_STARTTLS`, `MAIL_SMTP_AUTH`, `PASSWORD_RESET_URL`.
  **Profile prod (cả staging) không khởi động nếu thiếu `MAIL_HOST` hoặc `PASSWORD_RESET_URL`.** Thử local: `docker compose --profile mail up mailpit`.

## Đặt lại hộp kẹt bằng Đóng tất cả, kể cả khi ngăn có việc khác — Issue #172

- Ngăn có hộp kẹt và task REMOVE_JAMMED đang mở: Đóng ngăn dưới hoặc Đóng tất cả với `removedCount: 0` đặt hộp lại để bán, `1` + reason
  `DISPENSE_FAILED` bỏ hộp kẹt (lấy hộp kẹt trước). Được phép cả khi ngăn có việc khác cần kết quả (REMOVE_DAMAGED…); số khác vẫn 409
  `USE_TASK_RESULT`. Ngăn không có hộp kẹt: Đóng tất cả với 0 chỉ đóng cửa.

## Chặn check-out cho mọi loại phiếu, kèm chi tiết — Issue #170

- Phiếu RESTOCK, MAINTENANCE, INCIDENT đều bị chặn check-out khi: còn task cột OPEN (409 `TASKS_INCOMPLETE`, `params.tasks`
  `[{taskId, slotCode, type, remaining}]`), còn cửa mở (409 `COLUMN_OPEN`), vị trí bán trống (409 `HEAD_NOT_READY`, `params.slotCodes`), mục
  checklist bắt buộc chưa tick hoặc thiếu ảnh bắt buộc (409 `EVIDENCE_INCOMPLETE`, `fieldErrors` `checklist` với code `CHECKLIST_INCOMPLETE` /
  `CHECKLIST_PHOTO_REQUIRED` và `params.items` là nhãn các mục). Checklist áp dụng cho mọi phiếu có checklist, không chỉ phiếu từ lịch bảo trì.

## Sáu nút trên mọi ngăn có việc, không chung cảm biến, quy trình bốn bước — Issue #168

- Ngăn có task OPEN dùng được cả sáu nút (Mở / Đóng ngăn dưới, ngăn trên, tất cả) bất kể loại việc; nhiều cửa dưới mở cùng lúc được
  (mỗi cột có công tắc rơi riêng, chỉ dùng cho bán). Số hộp khi bảo trì do người làm nhập; cảm biến chỉ lưu để tham khảo.
- Vị trí bán: Đóng ngăn trên / Đóng tất cả (cả hai cửa đóng, cột còn hộp) → có hộp ở vị trí bán; hộp ra qua cửa dưới khi cửa trên đóng →
  trống. Check-out còn trống: 409 `HEAD_NOT_READY` (`params.slotCodes`, "Mở rồi đóng ngăn trên…"). Không cần nút Thả một tô.
- Hộp kẹt: Đóng ngăn dưới `removedCount: 1` bỏ hộp; `removedCount: 0` đặt lại hộp để bán (đơn vẫn chờ hoàn tiền).
- Hộp hư: Mở tất cả → lấy hết → để hộp tốt lại → Đóng tất cả → kết quả = số hộp hư (không so, không cần ghi chú).
- Loại việc theo loại phiếu: RESTOCK `REMOVE_EXPIRED`/`EMPTY_COLUMN`/`REFILL`; MAINTENANCE `GATE_SERVICE`/`EMPTY_COLUMN`; INCIDENT
  `REMOVE_JAMMED`/`REMOVE_DAMAGED`; sai → 400 `TASK_TYPE_NOT_ALLOWED`. Khoá lô tạo phiếu INCIDENT.

## Kiểm tra version khi sửa — Issue #166

- Sản phẩm, lô, máy, ngăn và phản ánh trả `version`. Form sửa gửi lại `version` (tuỳ chọn): khác version hiện tại → 409 `STALE_VERSION`
  (`params.currentVersion`), không thay đổi gì; không gửi → không kiểm tra (form cũ vẫn chạy). Upload / xoá ảnh và review nhận `?version=`
  (hoặc trường form `version`).
- Máy và ngăn dùng version sửa riêng: chỉ tăng khi Admin sửa qua API; heartbeat, trạng thái cửa, đầu cột, firmware không làm form bị cũ.
  Sản phẩm, lô, phản ánh: mọi thay đổi (cả của hệ thống, ví dụ phản ánh chuyển IN_REVIEW) đều tăng version.

## Hộp bỏ đi, phản ánh bị từ chối, ảnh 10 MB — Issue #197

- Phân bổ của đơn có trạng thái `REMOVED`: hộp đã bị bỏ, không tới tay khách (`RELEASED` = hộp được bán lại). Đơn vẫn `DISPENSE_FAILED` chờ hoàn tiền.
- Từ chối phản ánh thì hủy luôn phiếu của nó nếu chưa ai check-in, không còn phản ánh mở nào khác và không có cảnh báo chưa xử lý.
- `GET /inventory/transactions` có thêm `RETURN` lý do `JAM_CLEARED` (hộp kẹt được đặt lại để bán); các `RETURN` khác vẫn ẩn.
- Giao phiếu, hoặc gắn cảnh báo vào phiếu đã có người làm: cảnh báo `OPEN` thành `ACKNOWLEDGED`.
- Ảnh phản ánh tối đa 10 MB, 25 megapixel, mã lỗi như mọi ảnh khác (`IMAGE_TOO_LARGE`, `IMAGE_TOO_MANY_PIXELS`…). Ảnh quá 10 MB ở mọi API tải ảnh
  trả 400 có `params.maxBytes`; chỉ request quá 55 MB mới là 413.

## Phản ánh, nạp hàng, hộp hết hạn, lịch bảo trì — Issue #164

- Mỗi đơn chỉ một phản ánh: gửi lần hai → 409 `REPORT_ALREADY_EXISTS` (`params.reportCode`), không lưu gì (cả ảnh). Trang phản ánh của đơn có
  `existingReportCode` để báo trước khi khách nhập. Phản ánh có phiếu (tạo hoặc gắn) chuyển ngay `IN_REVIEW` (hệ thống nhận, audit
  CUSTOMER_REPORT_REVIEWED không người). Phiếu xong / huỷ mà còn phản ánh chưa đóng: thông báo WORK_ORDER_DONE / CANCELLED của phiếu thêm
  "Phản ánh … chờ giải quyết." / "… chưa được xử lý." và gửi thêm người có CUSTOMER_REPORT_MANAGE; mở trang phản ánh khi chỉ có một.
- Lý do từ chối mới `NOT_VALID` ("Không đúng sự thật", cần ghi chú); danh sách phản ánh lọc được theo `resolution`.
- Phiếu nạp từ gợi ý dùng đúng sản phẩm gợi ý (cột trống cũng có dòng). Lô mặc định của dòng nạp: lô hết hạn sớm nhất **đủ hộp** cho phần còn
  phải nạp, không lô nào đủ thì lô hết hạn sớm nhất; lô đã chọn được giữ. Dòng nạp có `batchShort`.
- Job `InventoryExpiryJob` (mặc định 5 phút, `INVENTORY_EXPIRY_SWEEP_ENABLED` / `INVENTORY_EXPIRY_SWEEP_INTERVAL`): hộp AVAILABLE của lô đã hết
  hạn → EXPIRED kèm giao dịch EXPIRE; hộp đang giữ cho đơn chưa xong không đụng. V54 làm một lần cho dữ liệu cũ.
- Lịch bảo trì: ngày kế tiếp = lần vừa làm + một chu kỳ, không sớm hơn hôm nay; bật lại lịch quá hạn → nhảy tới ngày đúng chu kỳ đầu tiên từ
  hôm nay, không tạo phiếu quá hạn. Tạo / sửa lịch nhận `checklist` và `tasks` (lưu trước khi sinh phiếu); đặt mẫu sau thì phiếu chưa check-in và
  chưa có mục nào cũng được chép. Danh sách lịch: lịch đang bật lên trước.

## Một thông báo cho mỗi sự kiện, tiếng Việt rõ ràng, cảnh báo sắp hết hàng đúng — Issue #162

- Cảnh báo tạo / gắn vào phiếu: chỉ một thông báo ALERT có kèm phiếu (không còn "Công việc mới"). Phản ánh của khách: chỉ CUSTOMER_REPORT (kèm
  phiếu và số tiền có thể hoàn), không gửi thêm REFUND_CANDIDATE cho đơn đó. Phiếu hệ thống tạo vì lý do khác (lịch bảo trì, thu hồi lô) vẫn
  báo "Có phiếu … mới".
- Văn bản thông báo, cảnh báo, mô tả phiếu: tiếng Việt, không mã enum, "hộp" thay "tô", tiền `2.000 ₫`, giờ `HH:mm dd/MM/yyyy`
  (`notification/text/NotificationTexts`). Danh sách thông báo trả thêm workOrderCode / Type / Title / Status, assigneeName.
- LOW_STOCK đếm hộp còn bán được (AVAILABLE + RESERVED, còn hạn, không bị chặn bán) bất kể hộp đầu cột kẹt hay cửa mở; giữ chỗ không làm giảm.
- Cảnh báo có acknowledgedByName / resolvedByName; dòng audit có targetLabel (mã phiếu, mã máy, SKU · tên, mã lô, mã phản ánh, …).

## Giới hạn đăng nhập sai, Admin đặt lại mật khẩu, định dạng số điện thoại — Issue #160

- 5 lần sai mật khẩu cho một email (kể cả email không tồn tại) hoặc 20 lần từ một IP trong 15 phút → khoá tạm 15 phút (429 `TOO_MANY_ATTEMPTS`);
  không bao giờ chuyển tài khoản sang LOCKED.
- `POST /api/v1/users/{id}/reset-password`: gửi link 24 giờ qua email, hoặc đặt mật khẩu tạm (hiện một lần) phải đổi ngay khi đăng nhập
  (`mustChangePassword`, 403 `PASSWORD_CHANGE_REQUIRED`). Xem [docs/jwt-authentication.md](docs/jwt-authentication.md).
- Số điện thoại: số Việt Nam (`0…` hoặc `+84…`, 10–11 chữ số), bỏ khoảng trắng / dấu chấm / gạch ngang trước khi kiểm tra.

## Một phiếu sự cố cho mỗi vấn đề, tô hỏng không cần kiểm đếm trước, tô giữ mồ côi — Issue #158

- Phản ánh đơn hàng: gắn vào phiếu INCIDENT đang mở của máy đã xử lý ngăn đó (task OPEN trên ngăn, hoặc liên kết cảnh báo nhả lỗi của đơn), thêm task
  cần thiết (PAID_NOT_RECEIVED + tô kẹt → REMOVE_JAMMED, SPOILED_FRUIT → REMOVE_DAMAGED); nếu không có thì tạo phiếu mới có task. Cảnh báo dừng máy
  cũng gắn vào phiếu phản ánh có task trên ngăn của nó.
- REMOVE_DAMAGED: mở cửa không cần kiểm đếm trước; kết quả so với số kiểm đếm (nếu có) hoặc số cảm biến đếm được khi đóng cửa dưới.
- Xả cột (EMPTY_COLUMN, lô bị chặn) lấy luôn tô DISPENSE_FAILED và tô RESERVED của đơn đã kết thúc; bộ quét định kỳ và V52 sửa tô RESERVED mồ côi.
- Tạo phiếu từ cảnh báo không chọn loại: lỗi máy (nhiệt độ, nhả lỗi, lỗi phần cứng) → INCIDENT.

## Máy mất kết nối không nhận đơn — Issue #151

- Máy bán khi ACTIVE **và** đang kết nối (ONLINE, hoặc WARNING: trễ một heartbeat). OFFLINE (Last Will, im lặng quá 180 s) hay chưa từng
  kết nối → catalog `acceptingOrders=false`, `reason: OFFLINE`, không sản phẩm; đặt hàng → 409 `MACHINE_OFFLINE`, không giữ tô, không QR.
- MAINTENANCE / INACTIVE → `reason` tương ứng, đặt hàng → 409 `MACHINE_NOT_ACCEPTING_ORDERS`. Có heartbeat lại là bán tiếp.

## Mã lỗi ổn định — Issue #147

- Mọi lỗi có `code` ổn định (enum `ErrorCode`, liệt kê trong `api.yaml`), `params` để dựng câu, `fieldErrors` là danh sách có mã riêng.
- Chi tiết: [docs/error-codes.md](docs/error-codes.md). Breaking: `fieldErrors` thành danh sách; chi tiết 409 chuyển sang `params`.

## Xả cột do Admin thêm, nội dung cảnh báo nhiệt độ — Issue #146

- Cột có task EMPTY_COLUMN (OPEN hoặc DONE) trong phiếu nạp, dù do hệ thống hay Admin thêm, được lập dòng nạp tới đủ sức chứa; `emptyColumn: true`
  trên dòng nạp thêm task đó trong cùng bước. Quá chỗ trống → 400 `EXCEEDS_FREE_SPACE`. Không bỏ qua / xoá được task xả cột khi dòng nạp còn cần chỗ
  (409 `LINE_EXCEEDS_FREE_SPACE`).
- Cảnh báo nhiệt độ: "Máy FV-01: nhiệt độ 9,5 °C ngoài khoảng 2–8 °C lúc 13:05 15/12/2026. …"; ghi chú khi gắn vào phiếu có sẵn kèm nội dung cảnh báo.

## Hoàn tiền thủ công — Issue #72

Admin xem danh sách cần hoàn (nhả lỗi, trả trễ, trả trùng) kèm tài khoản người trả từ webhook đã xác thực, tự chuyển khoản rồi ghi nhận
mã giao dịch; payment (và order khi phù hợp) thành `REFUNDED`, có audit, danh sách và tổng hợp cho báo cáo. Xem [docs/refunds.md](docs/refunds.md).

## Tô bị kẹt: bỏ đi hoặc bán tiếp — Issue #208

Máy nhả lỗi thì Staff lấy tô kẹt ra bỏ (`CLOSE_LOWER` với `removedCount: 1`, hoặc gỡ bằng tay) hay để lại bán tiếp (`removedCount: 0`). Cả hai cách
đơn đều giữ `DISPENSE_FAILED` và chờ hoàn tiền. Không giao tay cho khách nữa (issue #116 đã bỏ): gửi `handedToCustomer` bị trả 400. Các lần giao
tay cũ vẫn đọc được ở đơn hàng, phản ánh và hồ sơ làm việc.

## Sáu nút điều khiển cột (issue #118)

Mở / đóng cửa dưới, cửa trên, cả hai, và thả một tô; khi đóng cửa thì nhập số tô đã lấy hoặc đã nạp. Cần firmware 0.5.0 (trừ cửa trên). Chi tiết:
[docs/machine-maintenance.md](docs/machine-maintenance.md). **Trước khi triển khai V41**: không được còn lệnh bảo trì đang chạy hoặc chờ đối soát, nếu không
migration dừng và backend không khởi động.

## Phản ánh sự cố của khách — Issue #74

Hai form công khai, không cần tài khoản (issue #113, #114):
- **Theo đơn** (`/report/o/{token}`, sống 7 ngày): không nhận hàng, nhận sai món, trái cây hư. Bắt buộc họ tên, SĐT, mô tả, tài khoản ngân
  hàng; sai món và trái cây hư cần thêm ảnh. Backend tự gắn đơn, máy, ngăn và lô.
- **Theo máy**: máy lỗi, màn hình lỗi, khác. Chỉ bắt buộc mô tả.

Số tài khoản và tên chủ tài khoản được mã hóa (AES-256-GCM), danh sách chỉ hiện 4 số cuối, chỉ người có `PAYMENT_REFUND` xem đủ, và bị xóa 30
ngày sau khi phản ánh đóng hoặc đơn được hoàn tiền. Từ phản ánh, Admin ghi nhận hoàn tiền, từ chối (phải có lý do) hoặc tạm ngừng bán lô: kiosk
không bán lô đó nữa và mỗi máy đang chứa nó có một phiếu xả ngăn. Hai phản ánh trái cây hư cùng lô trong 24 giờ chỉ báo Admin, không tự khóa lô.

## Dashboard và báo cáo bán hàng — Issue #76

Dashboard vận hành cho Admin (máy, cảnh báo, công việc, tồn kho, tiền; từ issue #124 Staff không xem dashboard, cảnh báo và phản ánh, và chỉ lấy tô qua công việc) và báo cáo bán hàng cho Admin (tổng quan,
chuỗi thời gian, giờ cao điểm, sản phẩm, máy) theo giờ Việt Nam; xuất CSV / PDF cùng số liệu (PDF dùng font Noto Sans, OFL). Xem
[docs/reports.md](docs/reports.md).

## Ghép kiosk — Issue #78

Một bản build `/buy` cho mọi kiosk: Admin tạo mã ghép một lần (10 phút) cho máy, kỹ thuật viên nhập trên tablet và nhận key của máy
qua endpoint công khai có giới hạn tốc độ; key cũ bị thu hồi. Key lộ chỉ giữ được một đơn mở mỗi máy và bị giới hạn tốc độ; Admin thấy
lần dùng cuối. `VITE_KIOSK_API_KEY` sẽ bị bỏ (frontend). Xem [docs/kiosk-setup.md](docs/kiosk-setup.md).

## Máy ảo khi chưa có phần cứng

`scripts/virtual_machine.py` đóng vai ESP32 (firmware 0.5.0, contract MQTT 1.12.1) để đi hết các luồng mà không cần máy thật: bán hàng,
từng cửa trên/dưới của mỗi cột, reset, lỗi phần cứng, mất mạng. Đầu file có danh sách các luồng nên thử; gõ `help` trong console để xem lệnh.
`scripts/virtual_machine_faulty.py` là cùng máy đó nhưng đặt lỗi trước (lần nhả hàng đầu bị kẹt hộp, hoặc lệnh bảo trì thất bại theo số
lần), `heal` để hết lỗi.

Lần đầu: tạo tài khoản MQTT cho máy, chép `scripts/.env.example` thành `scripts/.env` (không commit) rồi điền mã máy, broker và mật khẩu.
Sau đó chỉ cần:

```powershell
python scripts/virtual_machine.py
```

Chạy máy khác: thêm `--code TEST-AB12CD` (script hỏi mật khẩu). Không chạy hai máy, hoặc máy ảo và máy thật, cùng một mã.
Khi có máy thật: checklist lắp đặt và điều kiện firmware trong [docs/machine-onboarding.md](docs/machine-onboarding.md).

Ảnh (issue #80): sản phẩm, máy và ảnh phản ánh nằm trong Azure Blob Storage. Backend **không khởi động** nếu thiếu
`AZURE_STORAGE_CONNECTION_STRING` (đặt trong `.env`, cùng `MEDIA_PUBLIC_BASE_URL`); tạo storage account bằng
[infra/azure/setup-storage.sh](infra/azure/setup-storage.sh) ([hướng dẫn, xoay khóa](infra/azure/README.md)). Local: Azurite trong
`infra/docker-compose.yml` + `SPRING_PROFILES_ACTIVE=dev`. Thiết kế: [docs/media-storage.md](docs/media-storage.md).

## Triển khai bằng `compose.yaml` (staging)

`compose.yaml` ở gốc repo chạy `db`, `app` (backend) và `caddy` (HTTPS). Mọi bí mật nằm trong `.env` ở gốc (không commit). Ngoài
các biến cũ (`DB_PASSWORD`, `JWT_SECRET`, payOS / MOCK, MQTT…), backend nhận thêm:

| Biến | Issue | Ghi chú |
| --- | --- | --- |
| `PUBLIC_REPORT_BASE_URL` | #74 | route form phản ánh trên web, vd `https://<web-domain>/report`; trống → link QR / xoay token trả 409 |
| `PUBLIC_REPORT_ALLOWED_ORIGINS` | #74 | origin của web app (CORS cho `/api/v1/public/**`), vd `https://<web-domain>` |
| `REPORT_IP_HASH_SECRET` | #74 | **bắt buộc**, chuỗi ngẫu nhiên; trống → secret đổi mỗi lần khởi động |
| `REPORT_BANK_ENCRYPTION_KEY` | #114 | **bắt buộc**, base64 của 32 byte ngẫu nhiên; thiếu thì `docker compose` dừng và backend không khởi động. Giữ bản sao: đổi hoặc mất key thì không đọc lại được tài khoản đã lưu |
| `REPORT_TRUSTED_PROXIES` | #74 | mặc định `172.30.0.10` = địa chỉ cố định của Caddy trong network `backend`; giới hạn tốc độ tính theo IP khách thật |
| `REALTIME_ENABLED` | #183 | kênh realtime (WebSocket) `/ws/v1/realtime`, mặc định `false` = không có endpoint, web tiếp tục polling. Xem [api-contract/realtime.md](api-contract/realtime.md) |
| `REALTIME_ALLOWED_ORIGINS` | #183 | origin chính xác của web app, vd `https://<web-domain>`; bật realtime mà để trống hoặc `*` thì backend không khởi động |
| `KIOSK_PAIRING_SECRET` | #78 | **bắt buộc**, chuỗi ngẫu nhiên; trống → mã ghép mất hiệu lực khi khởi động lại |
| `REPORT_RATE_*`, `KIOSK_RATE_*`, `KIOSK_PAIRING_*`, `ORDER_MAX_OPEN_PER_MACHINE` | #74, #78 | giới hạn tốc độ / số đơn mở; mặc định như `application.yaml` |

Tạo secret ngẫu nhiên: `openssl rand -base64 32`.

Swagger trên staging: `https://<PUBLIC_DOMAIN>/swagger-ui.html` (JSON: `/v3/api-docs`); "Try it out" gọi đúng origin https. Swagger chỉ hiển thị
API, endpoint vẫn cần JWT hoặc `X-Kiosk-Key`. Ẩn lại: đặt `API_DOCS_ENABLED=false` trong `.env` của VM. `SPRING_PROFILES_ACTIVE` phải là
`prod,staging` (staging sau prod); chỉ `prod` thì không bao giờ có tài liệu.

Network `backend` có subnet cố định `172.30.0.0/24` (để Caddy có địa chỉ cố định). Lần đầu áp dụng thay đổi này trên server đang chạy
phải tạo lại network (dữ liệu nằm trong volume nên không mất):

```bash
sudo docker compose down
sudo docker compose up -d --build
```

