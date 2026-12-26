# Phân tích firmware theo PCB FV-CTRL Rev-S3

Nguồn: netlist `pcb/reports/rev_s3/verified/RevS3.net.xml`, `FV-CTRL_RevS3-pins.h`, bench test `pcb/firmware/servo_s1_bench`. Chưa kiểm tra trên phần cứng thật.

## 1. Linh kiện trên PCB và ngoài PCB

| Trên PCB (hàn sẵn) | Ngoài PCB (đấu dây) |
| --- | --- |
| ESP32-S3-WROOM-1U-N8, USB-C J21 (chỉ data, cấp 12 V từ J1), RECOM R-78E5.0 (5 V), AMS1117-3.3, cầu chì F1, SS54, TVS, PTC F2/F3, tụ 2200 uF, nút BOOT/EN, LED nguồn, test point | MG996R (J5..J8), XL4015 (J2/J3, 6 V), công tắc chạm bát (J11/J12), công tắc hành trình (J10), DS18B20 (J9) |

Xác nhận từ người dùng: lắp **cả 2 cột**; hai công tắc là **công tắc chạm bát ở J11 (cột A) và J12 (cột B)**, không có công tắc hành trình J10 (các chân `LIMIT_*` để `UNSET`); MG996R là servo **quay liên tục (360 độ)**, khớp cách điều khiển theo thời gian trong `app_config.h` (xung 1400..1600 us trong bench). Thời gian mở/đóng cần hiệu chỉnh trên máy thật.

## 2. Đấu nối và lưu ý

- **J11/J12 (bát chạm):** pin1 +5V, pin3 SENSE (GPIO4/5), pin4 GND. SENSE qua R 1 k, có R 2 k xuống GND nên lúc nghỉ = LOW. Công tắc NO nối +5V -> SENSE cho ra khoảng 3.3 V khi nhấn: **active HIGH**.
- **J10 (hành trình):** chỉ có 4 chân tín hiệu (GPIO6..9), không GND, không pull-up, không lọc RC. NO nối GPIO -> GND (lấy GND ở J9 pin4), `INPUT_PULLUP`, **active LOW**. Dây dài cần lọc nhiễu bằng phần mềm (đã có).
- **J9:** pin1 3V3, pin2 DATA GPIO1 (pull-up 4.7 k có sẵn), pin4 GND -> DS18B20.
- Servo: PWM 330 ohm + pulldown 10 k. PROJECT.md (repo pcb) mô tả servo positional, nhưng servo thực là quay liên tục nên firmware giữ cách chạy theo thời gian.

## 3. Đánh giá luồng và lỗi tìm thấy

1. **Sai cực tính (lỗi chính).** Firmware cũ coi mọi input là `INPUT_PULLUP` + active LOW. Trên Rev-S3, SENSE nghỉ ở LOW nên bị hiểu là "đang chạm" ngay khi boot, bát chạm bị đếm lúc nhả (trễ), có thể báo sai `NO_BOWL_DETECTED` và vào FAULT. Đã sửa: cực tính riêng cho bát (HIGH) và hành trình (LOW).
2. **Polling 30 ms bỏ lỡ bát lướt qua cần gạt vài ms.** Đã thay bằng ngắt CHANGE có timestamp, lọc dội 5 ms, chấp nhận khi đóng >= 2 ms.
3. **Sự kiện gửi ngay.** Bát chạm là gửi `BOWL_SENSOR_TRIGGERED` ngay, kèm `seq`, `uptimeMs`; công tắc hành trình gửi `LIMIT_SWITCH_TRIGGERED` tương tự. Chỉ dùng loại event đã có trong contract 1.8.0; backend lưu lịch sử. Xử lý realtime thêm phía backend (ví dụ cảnh báo) chưa thiết kế.
4. **Bất thường:** bát chạm khi không có lệnh xuất -> `FAULT UNEXPECTED_BOWL_DETECTED` (tối đa 1 lần/phút/cột); đóng quá 2 phút -> `FAULT IR_SENSOR_STUCK`, nhả ra -> `FAULT_CLEARED`.
5. **Toàn vẹn dữ liệu:** PubSubClient chỉ publish QoS0 nên không có ack từ broker. Đã bổ sung: hàng đợi 32 sự kiện có ưu tiên (sự kiện chạm bát/hành trình bị loại cũ nhất trước, kết quả xuất hàng, FAULT, BOOT không bao giờ bị loại), đếm mọi sự kiện mất và báo `EVENTS_DROPPED`; `messageId` `<bootId>-<seq>` giúp backend lưu mỗi sự kiện một lần. Chưa có QoS1/lưu NVS qua reset: sự kiện đang chờ trong RAM mất khi mất điện.
6. **Tối ưu truyền/lưu:** chỉ gửi cạnh nhấn (không gửi nhả); khi không có lệnh xuất, tối đa 1 sự kiện/5 s/cột và gộp số lần bỏ qua vào `suppressed`; payload nhiệt độ 1 giá trị trung vị/phút; chi tiết event 200 byte thay vì 384 (hàng đợi nhỏ hơn khoảng 5 KB RAM).

## 4. Nhiệt độ

Tủ kín, quán tính nhiệt lớn, không có làm lạnh, nhiệt thay đổi theo phút. Đọc mỗi 5 s (chuyển đổi 750 ms), gửi **trung vị 5 mẫu** mỗi 60 s (đúng contract §5.3), gửi sớm khi lệch >= 1.0 C so với lần gửi trước (cách nhau tối thiểu 15 s vì backend bỏ qua mẫu cách nhau dưới 10 s). Loại 85.0 và mất cảm biến; 3 lần lỗi liên tiếp -> `FAULT TEMP_SENSOR_ERROR`.

## 5. Portal Wi-Fi cho staff

AP WPA2 `FreshVend-<mã máy>` (mật khẩu cố định `Aa12345678@`, giống nhau ở mọi máy), trang tiếng Việt quét Wi-Fi, nhập mật khẩu, thử kết nối 20 s, **chỉ lưu NVS khi kết nối thành công** rồi reboot. Mở khi chưa có Wi-Fi, mất Wi-Fi 3 phút, giữ BOOT 3 s, hoặc Serial `WIFI_PORTAL`; chỉ mở khi máy IDLE/FAULT, tự đóng sau 10 phút hoặc khi có lệnh xuất. `WIFI_RESET` xoá cấu hình đã lưu. Lưu ý: mật khẩu Wi-Fi nằm dạng thường trong NVS; portal chạy HTTP (không HTTPS) trong AP có mật khẩu.

### Dashboard và hợp nhất hai luồng cấu hình (env và UI)

Portal giờ có **dashboard** trạng thái (Wi-Fi, MQTT, trạng thái xuất hàng, nhiệt độ, công tắc bát A/B, số sự kiện chờ gửi, IP/RSSI, uptime, RAM trống, làm mới 3 s) và form nhập Wi-Fi. Hợp nhất: Wi-Fi nhập qua UI thắng `.env`, nhưng chỉ khi `.env` chưa đổi kể từ lúc lưu (NVS lưu kèm dấu vân tay FNV-1a của Wi-Fi trong `.env`); nạp firmware mới với Wi-Fi `.env` khác thì `.env` thắng lại, tránh cấu hình cũ gây bất ngờ. Nút "Dùng lại Wi-Fi mặc định" và lệnh `WIFI_RESET` đưa về `.env`. Broker, mã máy và mật khẩu luôn lấy từ `.env`. Giới hạn: dashboard chỉ có trong AP của máy (HTTP trong AP WPA2), chỉ mở khi máy IDLE/FAULT và tự đóng, nên không phải dashboard vận hành liên tục; dashboard vận hành nằm ở web app/backend.

## 6. Kiểm chứng

- Đã chạy test trên PC (`sh tests/host/run.sh`, `sh tests/host/coverage.sh`): bộ lọc công tắc, bộ báo nhiệt độ, hàng đợi sự kiện, chính sách chống tràn bát, kiểm tra Wi-Fi/escape JSON. Đều qua, độ phủ dòng 100 % và nhánh 100 % cho `src/utils`. Phần ghép phần cứng (ngắt, driver, web portal, MQTT) chưa có test tự động.
- **Chưa biên dịch cho ESP32-S3** (máy này không có PlatformIO) và **chưa chạy trên board**. Cần `pio run` và thử thật.
