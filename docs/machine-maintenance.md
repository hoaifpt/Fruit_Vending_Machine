# Bảo trì cột của máy (issue #118)

Hợp đồng MQTT: [api-contract/mqtt-contract.md](../api-contract/mqtt-contract.md) (1.10.1, §3.2). REST: `api-contract/api.yaml`, nhóm *Maintenance Commands*.

Mỗi cột có **sáu nút** (mở / đóng cửa dưới, cửa trên, cả hai) và nút **Thả một tô** (`FEED_ONE`). Mở cửa không đổi tồn kho. Khi đóng cửa, người
làm nhập mình đã lấy ra, nạp vào hay giao cho khách; máy xác nhận xong (`COMPLETED`, hoặc đối soát `DONE`) thì backend ghi đúng số đó. Cảm biến chỉ
để so: lệch thì `countMismatch = true`, không chặn.

`POST /api/v1/machines/{machineId}/slots/{slotId}/maintenance-commands`, header `Idempotency-Key`, body có `operation`, `workOrderId`, `taskId` (tùy chọn) và:

| operation | Gửi thêm | Điều kiện | Tồn kho khi xong |
|---|---|---|---|
| `OPEN_LOWER`, `OPEN_UPPER`, `OPEN_ALL` | | cửa cần mở đang đóng | không đổi |
| `CLOSE_LOWER` | `removedCount` 0..1, `reason`; **hoặc** `handedToCustomer: {orderId}` | luôn được | tô kẹt trước, không có thì tô đầu: `REMOVED`; giao khách: `SOLD`, đơn `COMPLETED` |
| `CLOSE_UPPER` | `loads: [{lineId, batchId?, quantity, acknowledgeExpiryInversion?}]` | luôn được | nạp `LOAD` theo dòng restock |
| `CLOSE_ALL` | `removedCount` 0..tồn, `reason` | luôn được | lấy từ tô đầu: `REMOVED` |
| `FEED_ONE` | | hai cửa đóng, còn tô | không đổi; vị trí bán có tô |

- Mọi thao tác cửa (cả `OPEN_UPPER`, `CLOSE_UPPER`) cần firmware từ **0.5.0**, thấp hơn: `409 FIRMWARE_UNSUPPORTED`.
- Issue #174: mỗi servo có lệnh MQTT riêng: servo cửa dưới `MAINTENANCE_OPEN_LOWER` / `MAINTENANCE_CLOSE_LOWER`, servo cửa trên
  `MAINTENANCE_OPEN_UPPER` / `MAINTENANCE_CLOSE_UPPER`. Mỗi thao tác là một chuỗi bước gửi lần lượt (mã `MC-…-1`, `MC-…-2`), bước sau chỉ gửi
  khi máy báo bước trước `COMPLETED`: `OPEN_ALL` = OPEN_LOWER rồi OPEN_UPPER, hai cửa mở tới khi `CLOSE_ALL`; `CLOSE_ALL` = CLOSE_UPPER rồi
  CLOSE_LOWER; `FEED_ONE` = OPEN_UPPER, chờ `feed-hold` 0,7 s (`MAINT_CMD_FEED_HOLD`), CLOSE_UPPER. Kho chỉ đổi khi bước cuối `COMPLETED`
  (contract MQTT 1.12.0 §3.2).
- Mất tin trên đường: bước đang chờ, kể cả bước đầu mà máy đã `ACCEPTED`, được gửi lại cùng mã mỗi 5 s (`MAINT_CMD_RESEND`) cho tới khi máy báo
  `COMPLETED`; máy chỉ trả lời lại kết quả đã nhớ, servo không quay thêm. Sau 90 s vẫn không có kết quả thì lệnh chuyển `NEEDS_RECONCILIATION`.
- `reason` bỏ trống thì lấy theo công việc. `OTHER` phải có `note`. `loads` cần quyền `RESTOCK_EXECUTE`.
- `batchId` bỏ trống: lô còn bán được, hết hạn sớm nhất và còn tô; lô đó không đủ số thì `409 BATCH_REQUIRED`.
- Issue #168 (SENSOR-1): mỗi cột có công tắc rơi riêng, chỉ dùng để xác nhận bán. Nhiều cửa dưới có thể mở cùng lúc; số hộp khi bảo trì
  do người làm nhập, không so với cảm biến. Đóng cửa không bao giờ bị từ chối vì công việc.
- `REMOVE_ITEM` đã bỏ: `400 OPERATION_RETIRED`. Gỡ tô để sửa tồn kho mà không động tới cửa: `POST /api/v1/inventory/{id}/remove`.

## Chỉ người được giao mới làm (issue #132)

Mọi thao tác thực hiện công việc (check-in / check-out, ảnh, tick checklist, task, nạp hàng, điều khiển cột, đối soát khi công việc đang
IN_PROGRESS, gỡ tô bằng tay) chỉ dành cho người được giao. Admin muốn làm tiếp thì tự giao lại cho mình (`POST /work-orders/{id}/assign`,
công việc IN_PROGRESS giữ nguyên trạng thái) rồi làm như Staff. Người thấy được công việc nhưng không được giao nhận 403 `NOT_ASSIGNEE`;
người không thấy nhận 404. Ghi chú, giao việc, huỷ, sửa và sửa checklist trước check-in vẫn là việc quản lý của Admin.

## Sáu nút trên mọi ngăn có việc (issue #168, GATE-6)

Ngăn có task OPEN dùng được cả sáu nút (Mở / Đóng ngăn dưới, ngăn trên, tất cả) bất kể loại việc; quy tắc X7 (hộp kẹt chỉ dùng cửa dưới) bỏ,
`JAM_LOWER_GATE_ONLY` không còn trả về. `allowedOperations` không còn `FEED_ONE` (API vẫn nhận).

Quy trình mọi phiếu: Check-in → nút điều khiển cột → kết quả → check-out.

- Hộp kẹt: Đóng ngăn dưới với `removedCount: 1` (bỏ hộp: hộp và phân bổ của đơn REMOVED, đơn vẫn chờ hoàn tiền) hoặc `removedCount: 0` (đặt lại: hộp AVAILABLE ở vị
  trí bán, phân bổ của đơn RELEASED, giao dịch RETURN `JAM_CLEARED`, đơn vẫn DISPENSE_FAILED chờ hoàn tiền). Task tự xong. Issue #172: cũng dùng
  được với Đóng tất cả (`removedCount: 0` đặt lại; `1` + `DISPENSE_FAILED` bỏ hộp kẹt trước), kể cả khi ngăn có việc khác cần nhập kết quả.
- Hộp hư: Mở tất cả → lấy hết ra → để hộp tốt lại → Đóng tất cả → kết quả = số hộp hư (không so số mong đợi, không cần ghi chú).
- Loại việc theo loại phiếu: RESTOCK `REMOVE_EXPIRED`, `EMPTY_COLUMN`, `REFILL`; MAINTENANCE `GATE_SERVICE`, `EMPTY_COLUMN`; INCIDENT
  `REMOVE_JAMMED`, `REMOVE_DAMAGED`. Sai → 400 `TASK_TYPE_NOT_ALLOWED`. Khoá lô tạo phiếu INCIDENT.

## Vị trí bán trống (`headReady`)

Issue #168 (FLOW-4a): hộp ra qua cửa dưới khi cửa trên vẫn đóng (Đóng ngăn dưới bỏ hộp kẹt, hoặc kết quả > 0 mà lần đóng cuối là Đóng ngăn dưới)
thì vị trí bán trống (`headReady = false`). Đóng ngăn trên hoặc Đóng tất cả khi cả hai cửa đã đóng và cột còn hộp: chồng hộp xuống cửa dưới,
`headReady = true`; không cần nút Thả một tô. Check-out còn trống: 409 `HEAD_NOT_READY` (`params.slotCodes`). Check-out trả `409` với `fieldErrors.GATES_OPEN` (cửa đang mở) và / hoặc `fieldErrors.HEAD_NOT_READY` (cột có vị trí bán trống). Khi còn cửa mở,
cả máy không bán, không nhả hàng, không kích hoạt lại được.

## Công việc theo cột (issue #125)

Đóng cửa chỉ đóng cửa, không đổi tồn kho. Số tô lấy ra được nhập **một lần** cho mỗi công việc, sau khi đóng hết cửa của ngăn:
`POST /api/v1/work-orders/{id}/tasks/{taskId}/result` `{count, note?}`. Mọi nút điều khiển dùng được trên ngăn có công việc đang mở hoặc dòng nạp hàng.

| Loại | Các bước | Xong khi |
|---|---|---|
| `REMOVE_EXPIRED` | nút điều khiển → kết quả | chỉ qua kết quả (tô hết hạn được lấy trước) |
| `REMOVE_DAMAGED` | kiểm tra (`…/inspection` `{count, note}`) → nút điều khiển → kết quả | chỉ qua kết quả |
| `REMOVE_DAMAGED` + `reasonHint: BATCH_BLOCKED` | nút điều khiển → kết quả (không cần kiểm tra) | chỉ qua kết quả (tô của lô bị khóa trước) |
| `EMPTY_COLUMN` | nút điều khiển → kết quả | chỉ qua kết quả |
| `REMOVE_JAMMED` | đóng cửa dưới kèm giao khách hoặc bỏ tô | tự xong khi hết tô kẹt và vị trí bán có tô |
| `GATE_SERVICE` | nút điều khiển | `/done` khi đã đóng hết cửa |
| `REFILL` / dòng nạp hàng | nút điều khiển, nạp hàng | tự xong khi nạp đủ, hoặc `/done` |

Kết quả khác `expectedCount` thì phải có `note`. Gửi số tô kèm lệnh đóng trên ngăn có công việc cần kết quả: `409 USE_TASK_RESULT`.
`REMOVE` và `CLEAR_JAM` (issue #118) không dùng nữa: `400 TASK_TYPE_RETIRED`.

## Không chắc kết quả, khởi động lại

- Lệnh bị `ABORTED`, quá giờ, hoặc lúc xong không ghi được (đơn đã hoàn tiền, lô vừa bị khóa): `NEEDS_RECONCILIATION`. Đối soát `DONE` = máy đã mở / đã đóng
  (lúc này mới ghi tồn kho), `NOT_DONE` = cửa vẫn như trước.
- `BOOT.openGates`: backend lấy trạng thái cửa theo máy, cả mở lẫn đóng. Firmware cũ gửi `openColumns`: chỉ đánh dấu mở.
- Cửa mở quá 15 phút: nhắc một lần người làm và người quản lý, có nêu cửa nào đang mở.
