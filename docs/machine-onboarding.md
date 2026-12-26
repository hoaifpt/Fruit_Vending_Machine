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
§8.1). Từ firmware **0.6.0** (issue #181), mọi máy dùng **chung một bản firmware**: chỉ địa chỉ broker được build sẵn, còn Wi-Fi, mã máy và mật
khẩu MQTT được nhập tại chỗ bằng điện thoại (B4). Trước khi lắp máy đầu tiên:

- [ ] Build được bản chung `FV_BUILD=production` từ nhánh `dev` hiện tại (B3) và đã thử trên một bo mạch.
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

- Mật khẩu riêng cho từng máy, tối đa 64 ký tự, chỉ gồm chữ và số; nên dài và ngẫu nhiên vì broker mở ra Internet; script tự khởi động lại broker (máy khác và backend kết nối lại trong vài giây).
- Cảnh báo `owner is not root` là bình thường; **không** `chown root` file `passwd` (broker sẽ không đọc được).
- Kiểm tra ngay:
  `sudo docker exec -it fruit-vending-mosquitto mosquitto_pub -h 127.0.0.1 -p 1883 -u FV-01 -P '<mật khẩu>' -t vending/FV-01/status -m '{}'`
  (không in gì = đúng).
- Giao mã máy và mật khẩu cho người lắp máy qua kênh riêng, không gửi công khai. Người nạp firmware không cần biết.

### B3. Nạp firmware chung và dán nhãn

1. Trong `firmware/.env` chỉ điền broker (Wi-Fi, mã máy và các mật khẩu **để trống**, nếu không bản build sẽ dừng):

   ```text
   FV_BUILD=production
   FV_MQTT_HOST=mqtt.104-214-184-23.sslip.io
   FV_MQTT_PORT=8883
   FV_MQTT_TLS=true
   ```

2. Nạp và xem log. Bản này nạp được cho mọi máy, không cần sửa gì giữa hai máy:

   ```bash
   pio run -t upload
   ```

   ```bash
   pio device monitor -b 115200
   ```

3. [ ] Log có `Portal: FreshVend-<mã bo mạch> / <mật khẩu>` (gõ `PORTAL_INFO` để in lại) và `READY 0.6.0 UNPROVISIONED`.
4. [ ] **Chép mật khẩu đó lên nhãn dán ở mặt trong máy.** Mỗi bo mạch một mật khẩu riêng, không đổi khi xóa cấu hình.

### B4. Cài đặt tại chỗ bằng điện thoại

1. Bật máy, vào Wi-Fi `FreshVend-<mã bo mạch>` bằng mật khẩu trên nhãn. Trang cài đặt tự mở (hoặc vào `http://192.168.4.1`).
2. Chọn Wi-Fi 2.4 GHz của cửa hàng, nhập mật khẩu Wi-Fi, **mã máy** (B1) và **mật khẩu MQTT** (B2). Mục *Nâng cao* giữ nguyên.
3. Bấm **Kiểm tra**. Máy thử đăng nhập broker (MQTT) và báo kết quả, chưa lưu gì. Máy chưa có mạng thì phải vào Wi-Fi vừa chọn trước; máy đang có
   mạng thì dùng mạng đó và **không** thử Wi-Fi mới chọn.

   | Trang báo | Kiểm tra |
   | --- | --- |
   | Chưa kiểm tra được MQTT vì máy không vào được Wi-Fi | đúng tên và mật khẩu, mạng 2.4 GHz |
   | Sai mã máy hoặc mật khẩu MQTT | đúng mã máy, tài khoản đã tạo ở B2 |
   | Không tới được máy chủ MQTT | Wi-Fi có Internet, không chặn cổng 8883 và UDP 123 (giờ NTP), broker đang chạy |

4. [ ] Khi trang báo **Đăng nhập MQTT thành công**, bấm **Lưu**: máy lưu và tự khởi động lại. Nút này không tự kiểm tra: lưu sai mã máy hoặc mật khẩu MQTT
   thì máy OFFLINE, phải giữ BOOT 3 giây để sửa. Từ lần sau, Wi-Fi của máy có tên `FreshVend-<mã máy>`.

### B5. Kiểm tra kết nối trên web

- [ ] Máy **ONLINE**, "Lần cuối thấy máy" cập nhật, có phiên bản firmware.
- [ ] Có nhiệt độ / độ ẩm (nếu đã gắn cảm biến); giá trị hợp lý.
- [ ] Rút điện máy → trong khoảng 1 phút máy **OFFLINE** và có cảnh báo MACHINE_OFFLINE; cắm lại → ONLINE, cảnh báo tự đóng.

### B6. Nạp hàng cho khớp thực tế

1. Chuyển máy sang **MAINTENANCE** (Admin).
2. Với từng cột: lệnh `OPEN_UPPER` (cửa trên mở) → nạp tô → `CLOSE_UPPER` kèm `loads` ([machine-maintenance.md](machine-maintenance.md)).
3. Ghi nhận trên web: Admin tạo lô sản phẩm (hạn dùng thật; từ issue #122 Staff chỉ chọn lô có sẵn), nạp vào khay A / B (work order RESTOCK, hoặc nạp trực tiếp với quyền ADMIN).
4. [ ] Số tô trên hệ thống = số tô thật trong từng cột, đúng sản phẩm từng cột.

### B7. Kiosk (tablet)

- [ ] Mở `https://vending-machine-fe.vercel.app/buy` trên tablet.
- [ ] Ghép: Admin tạo mã ghép cho máy (`Ghép kiosk`, mã `XXXX-XXXX`, 10 phút) → nhập trên màn hình cài đặt của `/buy` (khi frontend
      có màn hình này; trước đó dùng kiosk key do Admin cấp, không nhúng vào bản build). Chi tiết: [kiosk-setup.md](kiosk-setup.md).
- [ ] Tablet hiển thị đúng sản phẩm và giá của máy.
- [ ] Issue #151: rút điện / mạng của máy → sau tối đa 3 phút (ngay lập tức khi broker gửi Last Will) catalog trả `acceptingOrders=false`,
      `reason: OFFLINE`, tablet không cho đặt hàng (đặt hàng → 409 `MACHINE_OFFLINE`, không giữ tô, không tạo QR); cắm lại → bán lại ở lần
      poll kế tiếp. Máy chưa từng kết nối cũng là OFFLINE.

### B8. Chạy thử với tiền thật

1. Chuyển máy sang **ACTIVE**.
2. [ ] Mua một tô ở khay **A** (số tiền nhỏ, payOS) → máy nhả đúng cột A, đơn **COMPLETED**, tồn kho giảm 1.
3. [ ] Mua một tô ở khay **B** → nhả đúng cột **B** (kiểm tra `columnCode`).
4. [ ] Lịch sử sự kiện của máy có `DISPENSE_ACCEPTED`, `DISPENSE_COMPLETED`.
5. [ ] (Tùy chọn) In QR "Báo sự cố" trên kiosk và gửi thử một phản ánh.

### B9. Dọn dẹp

- [ ] Tắt mọi máy ảo đang dùng cùng mã máy (hai thiết bị cùng mã sẽ đá nhau khỏi broker liên tục).
- [ ] Thu hồi kiosk key / mã ghép thử nghiệm không dùng nữa.
- [ ] Ghi lại: mã máy, vị trí, ngày lắp, phiên bản firmware, người giữ mật khẩu broker.

## C. Thay thế / gỡ máy

| Tình huống | Làm gì |
| --- | --- |
| Thay bo mạch ESP32 | nạp bản firmware chung, dán nhãn mới (B3), nhập lại mã máy và mật khẩu MQTT (B4); không cần sửa backend |
| Đổi Wi-Fi | mất Wi-Fi 3 phút thì máy tự phát `FreshVend-<mã máy>` (hoặc giữ BOOT 3 giây): vào trang và chọn Wi-Fi mới (B4) |
| Chuyển bo mạch sang máy khác | giữ BOOT 3 giây, nhập mã máy mới và mật khẩu MQTT của mã đó; hoặc giữ BOOT 10 giây để xóa cấu hình rồi làm lại B4 |
| Thay / reset tablet | Admin tạo mã ghép mới, ghép lại (key cũ bị thu hồi) |
| Lộ mật khẩu broker | `sudo ./infra/mosquitto/add-user.sh <mã>` đặt mật khẩu mới; giữ BOOT 3 giây và nhập mật khẩu mới ở trang cài đặt (B4) |
| Gỡ máy | chuyển máy sang **INACTIVE**, thu hồi kiosk key; xóa tài khoản broker bằng `mosquitto_passwd -D` (trong container, như `add-user.sh`) rồi khởi động lại broker |

## D. Sự cố thường gặp

| Hiện tượng | Nguyên nhân / cách xử lý |
| --- | --- |
| Log firmware / máy ảo: `not authorized` | sai mật khẩu hoặc chưa có tài khoản: đặt lại bằng `add-user.sh`, thử bằng `mosquitto_pub` trong container (B2) |
| Lỗi TLS / chứng chỉ (`MQTT TLS error`) | dùng **tên** `mqtt.<domain>` (không dùng IP), cổng 8883 và bật TLS ở mục Nâng cao của trang cài đặt; đồng hồ ESP32 phải đúng (NTP, cần UDP 123 ra internet) |
| Không kết nối được, không lỗi rõ ràng | cổng 8883 chưa mở trong NSG; Wi-Fi 5 GHz (ESP32 chỉ hỗ trợ 2.4 GHz) |
| Máy ONLINE nhưng không nhận lệnh nhả | máy hoặc khay không ACTIVE; backend chưa kết nối broker (A2); mã máy trên firmware khác mã trên backend |
| Nhả nhầm cột | firmware chưa đọc `columnCode` (A1) |
| Máy chuyển MAINTENANCE sau khi nhả | đọc lịch sử sự kiện: `DISPENSE_ABORTED` (kẹt / không thấy tô), rơi nhiều tô, hết giờ; xử lý theo [mqtt-dispense.md](mqtt-dispense.md) và [maintenance-commands.md](maintenance-commands.md) |
| Máy ảo và máy thật cùng mã | broker ngắt kết nối luân phiên: tắt máy ảo |
