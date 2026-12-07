# Máy ảo: đi hết các luồng khi chưa có phần cứng

`scripts/virtual_machine.py` đóng vai ESP32: nói MQTT đúng như [api-contract/mqtt-contract.md](../api-contract/mqtt-contract.md),
nên backend không phân biệt được với máy thật. Thanh toán dùng provider `MOCK` (webhook có chữ ký, không gọi payOS).
Không sửa backend; khi có phần cứng chỉ cần tắt máy ảo và nạp firmware (checklist: [machine-onboarding.md](machine-onboarding.md)).

```text
web quản trị / kiosk / script ──HTTP──> backend ──MQTT commands──> máy ảo
                                          ^                          |
                                          └──MQTT status, heartbeat, telemetry, events──┘
payment_test_data.py mock-pay ──webhook MOCK có chữ ký──> backend
```

Máy ảo gửi: `status ONLINE` khi kết nối và Last Will `OFFLINE`, heartbeat mỗi 30 s, telemetry nhiệt độ / độ ẩm, kết quả các lệnh
`DISPENSE`, `MAINTENANCE_*` và `RESET`, các sự kiện `FAULT`, `FAULT_CLEARED`, `BOOT`, `BOWL_SENSOR_TRIGGERED`. Chỉ dùng thư viện
chuẩn của Python 3.9+, không cần `pip install`.

## 1. Chuẩn bị (một lần)

1. **Docker Desktop đang chạy** và broker đã bật: `docker compose -f infra/docker-compose.yml up -d`
   (container `fruit-vending-mosquitto`, cổng 1883).
2. **Tài khoản broker** cho backend (nếu chưa có): `./infra/mosquitto/add-user.ps1 backend`.
3. **`.env` ở gốc repo** (không commit), ngoài các biến database / JWT / admin như thường lệ:

   ```text
   MQTT_ENABLED=true
   MQTT_USERNAME=backend
   MQTT_PASSWORD=<mật khẩu backend vừa tạo>
   PAYMENT_PROVIDER=MOCK
   PAYMENT_MOCK_WEBHOOK_SECRET=<chuỗi ngẫu nhiên bất kỳ>
   PUBLIC_REPORT_BASE_URL=http://localhost:5173/report
   KIOSK_PAIRING_SECRET=<chuỗi ngẫu nhiên bất kỳ>
   API_DOCS_ENABLED=true
   ```

4. **Chạy backend** (PostgreSQL local đang chạy): `cd backend` rồi `mvn spring-boot:run`. Swagger: http://localhost:8080/swagger-ui/index.html.
5. **Web** (tùy chọn, để bấm như người dùng thật): `cd apps/web`, `npm install`, `npm run dev` → http://localhost:5173.

## 2. Tạo máy và bật máy ảo

```bash
python scripts/payment_test_data.py seed
```

Lệnh trên tạo một máy ACTIVE (mã `TEST-xxxxxx`), hai khay A / B có hàng và một kiosk key, rồi in mã máy. Tạo tài khoản broker
cho đúng mã đó và bật máy ảo:

```bash
./infra/mosquitto/add-user.ps1 TEST-xxxxxx
```

```bash
python scripts/virtual_machine.py --code TEST-xxxxxx --cycle 3
```

Máy ảo hỏi mật khẩu broker vừa đặt (hoặc đọc `FVM_MQTT_PASSWORD`; không in, không lưu). Trên web quản trị, máy chuyển **ONLINE**,
có "Lần cuối thấy máy", firmware `0.3.0-sim` và nhiệt độ mới nhất. Gõ `help` trong console máy ảo để xem lệnh.

### Trên staging (TLS)

Broker staging chỉ nhận TLS ở `mqtt.<staging-domain>:8883` (contract §8.1). Máy ảo chạy trên laptop:

1. Tạo máy trên backend staging (web quản trị, hoặc `python scripts/payment_test_data.py seed --base-url https://<api-staging>`) để có mã máy.
2. Trên server staging, trong thư mục repo đã deploy: `./infra/mosquitto/add-user.sh <mãMáy>` (đặt mật khẩu riêng cho máy ảo; script tự
   khởi động lại broker, backend tự kết nối lại sau vài giây). Xem [infra/mosquitto/README.md](../infra/mosquitto/README.md).
3. Trên laptop:

```bash
python scripts/virtual_machine.py --code <mãMáy> --host mqtt.<staging-domain> --tls
```

- Cổng mặc định 8883 khi có `--tls`; TLS 1.2 trở lên, **kiểm tra chứng chỉ và tên miền** (luôn dùng tên `mqtt.<staging-domain>`,
  không dùng IP). Let's Encrypt được kho tin cậy của hệ điều hành tin sẵn; CA riêng thì thêm `--ca-file <ca.pem>`.
- Có thể đặt sẵn `FVM_MQTT_HOST`, `FVM_MQTT_TLS=true`, `FVM_MQTT_CA_FILE` thay cho tham số.
- Thanh toán trên staging: nếu backend dùng `PAYMENT_PROVIDER=MOCK` thì `mock-pay` (gửi tới URL đã lưu khi `seed --base-url …`) cần
  đúng `PAYMENT_MOCK_WEBHOOK_SECRET` của staging; nếu dùng payOS thì quét QR và chuyển khoản thật (số tiền nhỏ).

### Lệnh console

| Lệnh | Tác dụng |
| --- | --- |
| `status` | xem trạng thái giả lập |
| `mode ok` / `abort [LÝ_DO]` / `reject [LÝ_DO]` / `multi` / `silent` / `accept-only` | hành vi cho **mọi** lệnh nhả tiếp theo |
| `next <mode> [LÝ_DO]` | như trên, chỉ cho **lần nhả kế tiếp** |
| `mmode ok` / `abort` / `reject` / `silent` | hành vi cho lệnh bảo trì |
| `cycle <giây>` | thời gian một chu kỳ nhả (máy thật ≈ 7,3 s) |
| `temp <°C>`, `telemetry` | đổi nhiệt độ / gửi ngay một lần đo (chỉ nhiệt độ, issue #87) |
| `sensor off` / `sensor on` | cảm biến hỏng (`FAULT TEMP_SENSOR_ERROR`, ngừng telemetry) / hoạt động lại |
| `fault <MÃ>` | sự kiện `FAULT`; `CONTROLLER_FAULT` còn làm máy từ chối mọi lệnh cho tới khi `RESET` |
| `boot [LÝ_DO]` | sự kiện `BOOT` (`WATCHDOG`, `PANIC`, `BROWNOUT` tạo cảnh báo), uptime đếm lại |
| `quiet` / `loud` | ngừng / tiếp tục heartbeat |
| `offline` / `online` | mất kết nối đột ngột (broker phát Last Will `OFFLINE`) / kết nối lại |
| `quit` | ngắt kết nối bình thường (không có Last Will) và thoát |

Lý do và mã lỗi lấy theo contract §6: lý do hủy `NO_BOWL_DETECTED`, `MANUAL_STOP`, `INTERRUPTED_BY_REBOOT`; lý do từ chối `BUSY`,
`CONTROLLER_FAULT`, `INVALID_COLUMN`, `INVALID_COMMAND_ID`, `UNSUPPORTED_SCHEMA`; mã `FAULT` `SERVO_INIT_FAILED`,
`GATE_POSITION_UNKNOWN`, `CONTROLLER_FAULT`, `IR_SENSOR_STUCK`, `IR_SENSOR_DISCONNECTED`, `UNEXPECTED_BOWL_DETECTED`,
`TEMP_SENSOR_ERROR`.

## 3. Các luồng

Mỗi luồng ghi: bạn làm gì → máy ảo làm gì → kiểm tra ở đâu. "Web quản trị" là http://localhost:5173 (hoặc Swagger nếu chưa có màn hình).

### 3.1 Mua hàng thành công (WF-01)

1. Đặt hàng: `python scripts/payment_test_data.py order` (hoặc trang `/buy` với kiosk key / mã ghép, mục 3.9).
2. Thanh toán: `python scripts/payment_test_data.py mock-pay` (webhook MOCK có chữ ký → đơn **PAID**).
3. Backend gửi `DISPENSE` cột A; máy ảo in `<- command DISPENSE …`, trả `DISPENSE_ACCEPTED` (đơn **DISPENSING**) rồi sau `cycle` giây
   `DISPENSE_COMPLETED` (đơn **COMPLETED**, tô **SOLD**).
4. Kiểm tra: `python scripts/payment_test_data.py status`, chi tiết đơn trên web, lịch sử sự kiện của máy, tồn kho của khay giảm 1.

Mỗi máy chỉ giữ một đơn chờ thanh toán (#78): muốn đặt tiếp thì thanh toán, hủy (`cancel`) hoặc chờ đơn hết hạn.

### 3.2 Nhả lỗi → hoàn tiền → khách phản ánh (WF-02, #72, #74)

1. Trong máy ảo: `next abort NO_BOWL_DETECTED`.
2. Đặt và trả tiền như 3.1 → máy ảo trả `DISPENSE_ABORTED` → đơn **DISPENSE_FAILED**, tô **DISPENSE_FAILED** (khóa khay), máy chuyển
   **MAINTENANCE**, cảnh báo **DISPENSE_FAILED**.
3. Khách phản ánh: lấy link QR `GET /api/v1/kiosk/incident-report-link?orderCode=…` (kiosk key) hoặc mở
   `/report/{reportToken}?order=…` trên web, gửi loại "Đã thanh toán nhưng không nhận được hàng" → work order INCIDENT + thông báo Admin.
4. Admin mở "Cần hoàn tiền" (`GET /api/v1/refunds/candidates`): đơn xuất hiện (DISPENSE_FAILED, kèm phản ánh) → ghi nhận hoàn tiền
   `POST /api/v1/payments/{paymentId}/refund` → payment và đơn **REFUNDED**, phản ánh tự **RESOLVED / REFUNDED**.
5. Gỡ tô kẹt (3.5) rồi Admin kích hoạt lại máy.

Biến thể: `next reject CONTROLLER_FAULT` (từ chối an toàn: tô trả về AVAILABLE, máy MAINTENANCE), `next silent` hoặc
`next accept-only` (backend gửi lại mỗi 5 s rồi hết giờ sau 60 s: `RESULT_TIMEOUT`), `next multi` (rơi 2 tô: đơn COMPLETED,
máy MAINTENANCE, cảnh báo `MULTIPLE_BOWLS_DETECTED`), `next reject BUSY` (backend giữ lệnh và gửi lại).

### 3.3 Trả tiền trễ / trả trùng (#72)

- Trễ: `order`, rồi `cancel`, rồi `mock-pay` → payment SUCCESS trên đơn CANCELLED → ứng viên hoàn tiền `LATE_PAYMENT`.
- Trùng: sau một đơn đã trả, `mock-pay --order <id>` lần nữa với `--transaction` khác → `DUPLICATE_PAYMENT`.

### 3.4 Máy mất kết nối, nhiệt độ, cảm biến (#53, #58)

| Bạn gõ trong máy ảo | Kết quả trên backend |
| --- | --- |
| `offline` | Last Will → connectivity **OFFLINE** ngay; cảnh báo `MACHINE_OFFLINE` ở lần kiểm tra sức khỏe kế tiếp (mỗi 60 s) |
| `online` | máy **ONLINE** lại, cảnh báo offline tự đóng |
| `quiet` + `sensor off` | không còn tin nào → **WARNING** sau 60 s, **OFFLINE** sau 180 s |
| `temp 12` | telemetry ngoài khoảng 2–8 °C; sau thời gian ân hạn (`ALERT_ENVIRONMENT_GRACE`, mặc định 5 phút) → cảnh báo **HIGH_TEMPERATURE** (CRITICAL); `temp 4.5` → tự đóng |
| `fault SERVO_INIT_FAILED` | cảnh báo HARDWARE_FAULT, máy MAINTENANCE |
| `boot WATCHDOG` | cảnh báo `REBOOT_WATCHDOG` |

Mẹo: để không phải chờ 5 phút, chạy backend với `ALERT_ENVIRONMENT_GRACE=PT30S`.

### 3.5 Bảo trì máy và lệnh bảo trì (#64)

1. Máy phải **MAINTENANCE** và online (sau 3.2 thì đã như vậy, hoặc Admin chuyển trạng thái).
2. STAFF / ADMIN gửi `POST /api/v1/machines/{machineId}/slots/{slotId}/maintenance-commands` với `REMOVE_ITEM` (gỡ tô kẹt),
   `EMPTY_COLUMN`, `CLOSE_COLUMN`, `OPEN_REFILL`, `CLOSE_REFILL` (chỉ Staff được giao work order IN_PROGRESS, #89).
3. Máy ảo trả `…_ACCEPTED` rồi `…_COMPLETED` → tồn kho đổi đúng một lần (tô kẹt thành REMOVED).
4. Thử lỗi: `mmode abort` hoặc `mmode silent` → lệnh **NEEDS_RECONCILIATION**, Staff đối soát
   (`POST /api/v1/maintenance-commands/{id}/reconcile`).
   Xả cột hai bước (#91): `EMPTY_COLUMN` → máy ảo để cột **mở** (mọi lệnh khác bị từ chối `COLUMN_OPEN`); `bowls A 6` giả lập
   số tô cảm biến đếm; `CLOSE_COLUMN` → máy ảo đóng cột, trả `bowlCount` → backend bỏ mọi tô của cột khỏi tồn kho. `boot` gửi
   `openColumns` của các cột đang mở.
5. Lỗi bộ điều khiển: `fault CONTROLLER_FAULT` (máy từ chối mọi lệnh với `CONTROLLER_FAULT`) → Admin
   `POST /api/v1/machines/{machineId}/reset` → máy ảo trả `RESET_ACCEPTED` và `FAULT_CLEARED` → cảnh báo CONTROLLER_FAULT tự đóng;
   máy vẫn MAINTENANCE cho tới khi Admin kích hoạt.

### 3.6 Work order, nạp hàng, kế hoạch bảo trì (#66, #68, #70)

- Từ một cảnh báo ở 3.4: tạo work order (`POST /api/v1/alerts/{alertId}/work-orders`), giao Staff, Staff bắt đầu / hoàn thành.
- Nạp hàng: khi khay còn ≤ 2 tô sẽ có cảnh báo LOW_STOCK; `GET /api/v1/machines/{id}/restock-suggestions` → tạo work order RESTOCK →
  Staff nạp (`…/restock-lines/{lineId}/loads`); có thể dùng `OPEN_REFILL` / `CLOSE_REFILL` ở 3.5 trước khi nạp.
- Kế hoạch bảo trì: tạo kế hoạch cho máy, `generate-now` → work order MAINTENANCE.

### 3.7 Dashboard và báo cáo (#76)

Sau vài lượt 3.1 và 3.2: `GET /api/v1/dashboard/overview` (máy, connectivity, nhiệt độ, tô bán được, cảnh báo, công việc; ADMIN thấy
thêm doanh số hôm nay và tiền chờ hoàn) và `GET /api/v1/reports/sales/summary?from=…&to=…`, xuất CSV / PDF.

### 3.8 Giảm giá cận hạn (#61)

Nạp một lô sắp hết hạn trong ngày, bật giảm giá (`PUT /api/v1/pricing/near-expiry-discount`), mua như 3.1: đơn có `discountAmount`.

### 3.9 Ghép kiosk bằng mã (#78)

1. Admin: `POST /api/v1/machines/{machineId}/kiosk-pairing-codes` → mã `XXXX-XXXX` (10 phút).
2. Trang `/buy` (khi frontend có màn hình cài đặt) hoặc `POST /api/v1/public/kiosk-pairings` `{ "code": "…" }` → key mới; key cũ hết hiệu lực.
3. Kiosk dùng key mới; tải lại trang thì tiếp tục đơn bằng `GET /api/v1/kiosk/orders/current`.

## 4. Lưu ý

- Mã máy trong `--code` phải khớp mã đã đăng ký trên backend và tên tài khoản broker (ACL chỉ cho máy đọc lệnh / ghi tin của chính nó).
- Máy ảo không in và không lưu mật khẩu broker. Đừng commit `.env` hay `infra/mosquitto/passwd`.
- Mỗi máy ảo là một tiến trình: muốn hai máy thì `seed` hai lần và chạy hai cửa sổ.
- `scripts/simulate-machine.ps1` (cũ, chỉ giả lập nhả hàng) vẫn dùng được; máy ảo này thay thế nó cho mọi luồng.
