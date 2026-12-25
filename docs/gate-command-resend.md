# Sửa lỗi chờ lâu khi đóng/mở ngăn

- **Ngày:** 25/12/2026
- **Nhánh:** `fix/resend-accepted-gate-command`, commit `fa8f306`
- **Phạm vi:** chỉ backend

## 1. Hiện tượng

Sau khi đóng hoặc mở một ngăn, có lúc bấm tiếp được ngay, có lúc mọi nút của máy bị khóa rất lâu.

## 2. Nguyên nhân

Mỗi máy chỉ chạy một lệnh một lúc. Các nút bị khóa cho tới khi backend nhận được tin "đã xong" (`COMPLETED`) của lệnh đang chạy.

Firmware gửi tin theo kiểu không cần xác nhận (MQTT QoS 0), nên tin có thể mất khi mạng chập chờn. Nếu máy đã báo "đã nhận" (`ACCEPTED`) rồi tin
"đã xong" bị mất, backend không hỏi lại mà giữ khóa đủ 90 giây, sau đó chuyển lệnh sang "Cần đối soát" (`NEEDS_RECONCILIATION`).

Backend đã có cơ chế gửi lại mỗi 5 giây, nhưng sau `ACCEPTED` chỉ áp dụng từ bước thứ hai (`stepIndex > 0`). `stepIndex` đếm từ 0:

- Lệnh một cổng, ví dụ "Mở ngăn trên", chỉ có bước 0 nên không bao giờ được gửi lại.
- Lệnh hai cổng, ví dụ "Mở tất cả", không được gửi lại ở bước đầu.

Nguyên nhân này được xác định từ code, chưa đối chiếu với log của máy thật.

## 3. Thay đổi trong code

File: `backend/src/main/java/com/fruitmachine/backend/maintenance/service/MaintenanceCommandService.java`

```diff
-    private static boolean nextStepDue(MaintenanceCommand command, Instant now) {
-        return command.getStatus() == MaintenanceCommandStatus.ACCEPTED && command.getStepIndex() > 0
+    private static boolean currentStepDue(MaintenanceCommand command, Instant now) {
+        return command.getStatus() == MaintenanceCommandStatus.ACCEPTED && !command.getOperation().steps().isEmpty()
                 && (command.getStepDueAt() == null || !command.getStepDueAt().isAfter(now));
     }
```

- Mọi bước đã được máy nhận mà chưa xong đều được gửi lại, kể cả bước đầu.
- `!steps().isEmpty()` loại các lệnh không có bước đóng/mở cổng (`RESET` và lệnh cũ `REMOVE_ITEM`).
- Hàm đổi tên từ `nextStepDue` thành `currentStepDue`; hai chỗ gọi hàm được đổi theo.

## 4. Trước và sau

Ví dụ "Mở ngăn trên", máy vẫn còn kết nối:

| Diễn biến | Trước | Sau |
|---|---|---|
| Backend gửi lệnh, máy báo "đã nhận" | Như nhau | Như nhau |
| Máy mở cổng xong, tin "đã xong" bị mất | Như nhau | Như nhau |
| Sau 5 giây | Không làm gì | Gửi lại cùng mã lệnh |
| Máy nhận lại mã cũ | Không xảy ra | Trả lời lại kết quả đã nhớ, servo không quay |
| Các nút mở khóa | Sau 90 giây, lệnh "Cần đối soát" | Sau khoảng 5–6 giây, lệnh "Đã xong" |

Gửi lại là an toàn vì firmware nhớ 16 lệnh gần nhất. Nhận lại một mã đang chạy, máy trả lời `ACCEPTED`; nhận lại một mã đã xong, máy trả lời kết
quả cũ.

## 5. Không thay đổi

- Firmware, web, database (không có migration), API và hợp đồng MQTT.
- Thời gian servo quay (0,6 giây mỗi cổng) và quy tắc mỗi máy một lệnh một lúc.
- Các mốc thời gian: gửi lại 5 giây, chờ máy nhận 30 giây, chờ máy xong 90 giây.
- Lệnh bán hàng (`DISPENSE`), vốn có quy tắc riêng.

## 6. Trường hợp vẫn phải chờ

| Tình huống | Thời gian |
|---|---|
| Máy không nhận được lệnh | 30 giây, rồi lệnh "Thất bại" |
| Máy mất Wi-Fi sau khi nhận lệnh | Tới khi máy nối lại và trả lời; quá 90 giây thì lệnh "Cần đối soát" |

## 7. Kiểm thử

- Test mới `aLostResultOfTheFirstStepIsAskedForAgain` trong `MaintenanceCommandIntegrationTest`, chạy cho `OPEN_UPPER` và `OPEN_ALL`:
  - trước 5 giây không gửi lại; sau 5 giây gửi lại đúng mã cũ, một lần;
  - máy trả lời "đã nhận" lần nữa thì trạng thái không đổi;
  - máy báo "đã xong" thì lệnh hoàn tất và không gửi lại nữa.
- Toàn bộ bộ test: 1296 test, 1295 đạt, 1 lỗi. Test lỗi là `AzuriteMediaStorageTest` (link ảnh hết hạn), không liên quan tới lệnh ngăn. Chạy riêng
  hai lần thì một lần đạt, một lần lỗi, do đồng hồ Docker trên máy chạy test giật lùi khoảng 2,5 giây.
- **Chưa kiểm tra** trên staging và trên máy thật.

### Cách thử trên máy thật

1. Merge vào `dev` và chờ staging deploy.
2. Check-in một phiếu, đóng/mở ngăn liên tục khoảng 20–30 lần.
3. Nếu có lần chờ lâu, xem dòng "Đang chờ máy":
   - **"Đã gửi":** lệnh chưa được máy nhận, kiểm tra Wi-Fi của máy.
   - **"Máy đang làm":** máy đã nhận nhưng backend chưa nhận được kết quả.

## 8. Các file trong commit

| File | Nội dung |
|---|---|
| `MaintenanceCommandService.java` | Bản sửa |
| `MaintenanceCommandIntegrationTest.java` | Test mới |
| `docs/machine-maintenance.md` | Quy tắc gửi lại |
| `backend/.ai/CURRENT_TASK.md`, `backend/.ai/HANDOFF.md` | Ghi chú bàn giao |
