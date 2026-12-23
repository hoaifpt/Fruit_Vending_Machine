# Đưa máy thật vào hoạt động (checklist)

Tài liệu cho người lắp đặt / vận hành: các bước để một máy bán hàng thật (ESP32) chạy được với backend staging / production. Backend
không phân biệt máy thật và máy ảo (`scripts/virtual_machine.py`): mọi luồng đã thử với máy ảo chạy y hệt với máy thật.

Topic và bản tin MQTT: [api-contract/mqtt-contract.md](../api-contract/mqtt-contract.md).

Giá trị staging hiện tại:

| Mục | Giá trị |
| --- | --- |
| Backend | `https://104-214-184-23.sslip.io` |
| Broker MQTT | `mqtt.104-214-184-23.sslip.io:8883`, chỉ TLS (chứng chỉ Let's Encrypt, root ISRG Root X1) |
| Web | `https://vending-machine-fe.vercel.app` |
| Server | `/opt/afvm-server/Fruit_Vending_Machine` (chạy lệnh bằng `sudo`) |

## A. Điều kiện trước (làm một lần, không phải cho từng máy)

### A1. Firmware

Firmware trên nhánh `dev` đã có `columnCode`, heartbeat 30 s, telemetry nhiệt độ (DS18B20), lệnh `MAINTENANCE_*` / `RESET`, sự kiện
`FAULT` / `BOOT`, MQTT qua **TLS** (`WiFiClientSecure` + ISRG Root X1, kiểm tên miền, đồng bộ giờ NTP trước khi kết nối; contract
§8.1). Cấu hình máy (Wi-Fi, broker, mã máy, mật khẩu) được **build vào firmware** từ `firmware/.env`: nạp code là máy được onboard, không
còn trang cấu hình `FreshVend-Setup`. Trước khi lắp máy đầu tiên:

- [ ] Firmware nạp vào board là bản `dev` hiện tại (log khởi động có `Machine <mã>, Wi-Fi …`, `Clock synced over NTP` rồi
      `MQTT connected`).
- [ ] **Đối chiếu**: tin firmware gửi phải giống tin máy ảo gửi (log console của `scripts/virtual_machine.py`) và các mẫu trong
      `api-contract/mqtt/examples/`.

### A2. Server

- [ ] Broker staging đang chạy: `sudo docker ps` có `fruit-vending-mosquitto`; cổng 8883 mở trong Network Security Group của Azure,
      1883 không mở.
- [ ] Backend đã kết nối broker: `sudo docker logs fruit_vending_machine-app-1 2>&1 | grep -i mqtt` có
      `MQTT connected to ssl://mqtt.<domain>:8883`.
- [ ] `.env` có `KIOSK_PAIRING_SECRET`, `REPORT_IP_HASH_SECRET`, `PUBLIC_REPORT_BASE_URL`, `PUBLIC_REPORT_ALLOWED_ORIGINS`
      (README, mục "Triển khai bằng compose.yaml"), và từ issue #80 `AZURE_STORAGE_CONNECTION_STRING`, `MEDIA_PUBLIC_BASE_URL`
      ([infra/azure/README.md](../infra/azure/README.md); thiếu thì backend không khởi động).
- [ ] Thanh toán thật: `PAYMENT_PROVIDER=PAYOS` với khóa payOS; MOCK chỉ để thử.
- [ ] IP public của VM là **Static** (tên miền sslip.io và chứng chỉ phụ thuộc vào IP).

## B. Cho từng máy

### B1. Đăng ký máy trên backend (web quản trị, ADMIN)

- [ ] Tạo máy: tên, vị trí, khoảng nhiệt độ (mặc định 2–8 °C), **số cột** (`slotCount`, 1–26) và sức chứa mỗi cột (`slotCapacity`,
      mặc định 6). Không cần gõ mã: backend tự sinh mã máy dạng `FV-261223-K7QF` và đặt tên cột A, B, C… theo thứ tự phần cứng. Máy mới ở
      trạng thái **INACTIVE** — để nguyên trong lúc lắp.
- [ ] **Chép mã máy** vừa sinh: dùng làm tên tài khoản broker (B2) và `FV_MACHINE_CODE` khi nạp firmware (B3). Mã không đổi được nữa. Các ví
      dụ dưới đây dùng `FV-01`; hãy thay bằng mã thật.
- [ ] Phần cứng hiện có hai cột (A = servo 1 + 2, B = servo 3 + 4). Cột từ C trở đi tạo được nhưng ở trạng thái **INACTIVE** và không bán; chỉ bật
      được khi firmware báo `columnCount` đủ lớn (nếu không: 409 `COLUMN_NOT_SUPPORTED`).
- [ ] Sửa sức chứa từng cột cho đúng thực tế nếu khác nhau (không hạ được dưới số tô đang có trong cột).

### B2. Tài khoản broker cho máy (trên server)

> Broker đã bật quản lý tài khoản trên web (`infra/mosquitto/README.md`, mục 2) thì **không cần vào server**: admin gọi
> `POST /api/v1/machines/{machineId}/mqtt-account` và nhận mật khẩu một lần duy nhất. Các lệnh dưới đây chỉ dùng khi chưa bật.

```bash
cd /opt/afvm-server/Fruit_Vending_Machine
```

```bash
sudo ./infra/mosquitto/add-user.sh FV-01
```

- Mật khẩu riêng cho từng máy, chỉ gồm chữ và số; script tự khởi động lại broker (máy khác và backend kết nối lại trong vài giây).
- Cảnh báo `owner is not root` là bình thường; **không** `chown root` file `passwd` (broker sẽ không đọc được).
- Kiểm tra ngay:
  `sudo docker exec -it fruit-vending-mosquitto mosquitto_pub -h 127.0.0.1 -p 1883 -u FV-01 -P '<mật khẩu>' -t vending/FV-01/status -m '{}'`
  (không in gì = đúng).
- Giao mật khẩu cho người nạp firmware qua kênh riêng, không gửi công khai.

### B3. Nạp firmware

1. Tạo `firmware/.env` từ `firmware/.env.example` (Git bỏ qua file này) và điền cho đúng máy sẽ nạp:

   ```text
   FV_WIFI_SSID=<Wi-Fi 2.4 GHz tại nơi đặt máy>
   FV_WIFI_PASSWORD=<mật khẩu Wi-Fi>
   FV_MQTT_HOST=mqtt.104-214-184-23.sslip.io
   FV_MQTT_PORT=8883
   FV_MQTT_TLS=true
   FV_MACHINE_CODE=FV-01
   FV_MQTT_PASSWORD=<mật khẩu broker của FV-01 (B2)>
   ```

   Broker phải là **tên miền** (bản build từ chối IP khi dùng TLS). Nạp máy tiếp theo: đổi `FV_MACHINE_CODE` / `FV_MQTT_PASSWORD` trong
   `.env` (hoặc đặt biến môi trường cùng tên) rồi nạp lại. File firmware đã build (`.pio/`) có chứa mật khẩu: không chia sẻ.

2. Nạp và xem log (cần driver USB của board, ví dụ CP210x):

   ```bash
   pio run -t upload
   ```

   Lúc build phải in `Device config (.env): machine FV-01, Wi-Fi '…', MQTT mqtt.104-214-184-23.sslip.io:8883 TLS, passwords set: …`.

   ```bash
   pio device monitor -b 115200
   ```

   Phải thấy `Clock synced over NTP` rồi `MQTT connected as FV-01, listening on vending/FV-01/commands`. Lỗi `MQTT TLS error: …`:
   sai tên miền, TLS với cổng 1883, hoặc chưa có giờ NTP (mạng chặn cổng UDP 123). Không vào được Wi-Fi: máy thử lại liên tục; sửa
   `.env` (Wi-Fi 2.4 GHz, đúng mật khẩu) rồi nạp lại.

### B4. Kiểm tra kết nối trên web

- [ ] Máy **ONLINE**, "Lần cuối thấy máy" cập nhật, có phiên bản firmware.
- [ ] Có nhiệt độ / độ ẩm (nếu đã gắn cảm biến); giá trị hợp lý.
- [ ] Rút điện máy → trong khoảng 1 phút máy **OFFLINE** và có cảnh báo MACHINE_OFFLINE; cắm lại → ONLINE, cảnh báo tự đóng.

### B5. Nạp hàng cho khớp thực tế

1. Chuyển máy sang **MAINTENANCE** (Admin).
2. Với từng cột: lệnh `OPEN_UPPER` (cửa trên mở) → nạp tô → `CLOSE_UPPER` kèm `loads` ([machine-maintenance.md](machine-maintenance.md)).
3. Ghi nhận trên web: Admin tạo lô sản phẩm (hạn dùng thật; từ issue #122 Staff chỉ chọn lô có sẵn), nạp vào khay A / B (work order RESTOCK, hoặc nạp trực tiếp với quyền ADMIN).
4. [ ] Số tô trên hệ thống = số tô thật trong từng cột, đúng sản phẩm từng cột.

### B6. Kiosk (tablet)

- [ ] Mở `https://vending-machine-fe.vercel.app/buy` trên tablet.
- [ ] Ghép: Admin tạo mã ghép cho máy (`Ghép kiosk`, mã `XXXX-XXXX`, 10 phút) → nhập trên màn hình cài đặt của `/buy` (khi frontend
      có màn hình này; trước đó dùng kiosk key do Admin cấp, không nhúng vào bản build). Chi tiết: [kiosk-setup.md](kiosk-setup.md).
- [ ] Tablet hiển thị đúng sản phẩm và giá của máy.
- [ ] Issue #151: rút điện / mạng của máy → sau tối đa 3 phút (ngay lập tức khi broker gửi Last Will) catalog trả `acceptingOrders=false`,
      `reason: OFFLINE`, tablet không cho đặt hàng (đặt hàng → 409 `MACHINE_OFFLINE`, không giữ tô, không tạo QR); cắm lại → bán lại ở lần
      poll kế tiếp. Máy chưa từng kết nối cũng là OFFLINE.

### B7. Chạy thử với tiền thật

1. Chuyển máy sang **ACTIVE**.
2. [ ] Mua một tô ở khay **A** (số tiền nhỏ, payOS) → máy nhả đúng cột A, đơn **COMPLETED**, tồn kho giảm 1.
3. [ ] Mua một tô ở khay **B** → nhả đúng cột **B** (kiểm tra `columnCode`).
4. [ ] Lịch sử sự kiện của máy có `DISPENSE_ACCEPTED`, `DISPENSE_COMPLETED`.
5. [ ] (Tùy chọn) In QR "Báo sự cố" trên kiosk và gửi thử một phản ánh.

### B8. Dọn dẹp

- [ ] Tắt mọi máy ảo đang dùng cùng mã máy (hai thiết bị cùng mã sẽ đá nhau khỏi broker liên tục).
- [ ] Thu hồi kiosk key / mã ghép thử nghiệm không dùng nữa.
- [ ] Ghi lại: mã máy, vị trí, ngày lắp, phiên bản firmware, người giữ mật khẩu broker.

## C. Thay thế / gỡ máy

| Tình huống | Làm gì |
| --- | --- |
| Thay bo mạch ESP32 | nạp firmware với cùng mã máy và mật khẩu (hoặc đổi mật khẩu bằng `add-user.sh`); không cần sửa backend |
| Đổi Wi-Fi | sửa `FV_WIFI_SSID` / `FV_WIFI_PASSWORD` trong `firmware/.env`, nạp lại |
| Thay / reset tablet | Admin tạo mã ghép mới, ghép lại (key cũ bị thu hồi) |
| Lộ mật khẩu broker | `sudo ./infra/mosquitto/add-user.sh <mã>` đặt mật khẩu mới, nạp lại firmware |
| Gỡ máy | chuyển máy sang **INACTIVE**, thu hồi kiosk key; xóa tài khoản broker bằng `mosquitto_passwd -D` (trong container, như `add-user.sh`) rồi khởi động lại broker |

## D. Sự cố thường gặp

| Hiện tượng | Nguyên nhân / cách xử lý |
| --- | --- |
| Log firmware / máy ảo: `not authorized` | sai mật khẩu hoặc chưa có tài khoản: đặt lại bằng `add-user.sh`, thử bằng `mosquitto_pub` trong container (B2) |
| Lỗi TLS / chứng chỉ (`MQTT TLS error`) | dùng **tên** `mqtt.<domain>` (không dùng IP), cổng 8883 + kiểu TLS trong trang cấu hình; đồng hồ ESP32 phải đúng (NTP, cần UDP 123 ra internet) |
| Không kết nối được, không lỗi rõ ràng | cổng 8883 chưa mở trong NSG; Wi-Fi 5 GHz (ESP32 chỉ hỗ trợ 2.4 GHz) |
| Máy ONLINE nhưng không nhận lệnh nhả | máy hoặc khay không ACTIVE; backend chưa kết nối broker (A2); mã máy trên firmware khác mã trên backend |
| Nhả nhầm cột | firmware chưa đọc `columnCode` (A1) |
| Máy chuyển MAINTENANCE sau khi nhả | đọc lịch sử sự kiện: `DISPENSE_ABORTED` (kẹt / không thấy tô), rơi nhiều tô, hết giờ; xử lý theo [mqtt-dispense.md](mqtt-dispense.md) và [maintenance-commands.md](maintenance-commands.md) |
| Máy ảo và máy thật cùng mã | broker ngắt kết nối luân phiên: tắt máy ảo |
