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

- `OPEN_LOWER`, `CLOSE_LOWER`, `OPEN_ALL`, `CLOSE_ALL`, `FEED_ONE` cần firmware từ **0.5.0**, thấp hơn: `409 FIRMWARE_UNSUPPORTED`.
- `reason` bỏ trống thì lấy theo công việc. `OTHER` phải có `note`. `loads` cần quyền `RESTOCK_EXECUTE`.
- `batchId` bỏ trống: lô còn bán được, hết hạn sớm nhất và còn tô; lô đó không đủ số thì `409 BATCH_REQUIRED`.
- Cửa dưới của một cột đang mở thì không mở hay thả tô ở cột khác (chung cảm biến). Đóng cửa không bao giờ bị từ chối vì công việc.
- `REMOVE_ITEM` đã bỏ: `400 OPERATION_RETIRED`. Gỡ tô để sửa tồn kho mà không động tới cửa: `POST /api/v1/inventory/{id}/remove`.

## Vị trí bán trống (`headReady`)

Đóng cửa dưới sau khi lấy tô thì vị trí bán trống, cột còn tô cũng không bán được (`headReady = false`) cho tới khi **Thả một tô** hoặc nạp hàng rồi đóng cửa
trên. Check-out trả `409` với `fieldErrors.GATES_OPEN` (cửa đang mở) và / hoặc `fieldErrors.HEAD_NOT_READY` (cột có vị trí bán trống). Khi còn cửa mở,
cả máy không bán, không nhả hàng, không kích hoạt lại được.

## Công việc theo cột

| Loại | Nút được dùng | Tự xong khi |
|---|---|---|
| `REFILL` | cửa trên, thả một tô | các dòng restock của cột đã nạp đủ |
| `REMOVE` (`reasonHint`: `EXPIRED`, `DAMAGED`, `BATCH_BLOCKED`, hoặc để trống = cả cột) | cả hai cửa, cửa dưới, thả một tô | hết tô theo gợi ý; để trống: cột rỗng và đóng |
| `CLEAR_JAM` | cửa dưới, thả một tô | hết tô kẹt và vị trí bán có tô |

Dòng restock của phiếu RESTOCK cho phép cửa trên mà không cần công việc. Các loại cũ (`REMOVE_EXPIRED`, `REMOVE_JAMMED`, `REMOVE_DAMAGED`, `EMPTY_COLUMN`,
`GATE_SERVICE`) chỉ còn trong lịch sử; tạo mới: `400 TASK_TYPE_RETIRED`.

## Không chắc kết quả, khởi động lại

- Lệnh bị `ABORTED`, quá giờ, hoặc lúc xong không ghi được (đơn đã hoàn tiền, lô vừa bị khóa): `NEEDS_RECONCILIATION`. Đối soát `DONE` = máy đã mở / đã đóng
  (lúc này mới ghi tồn kho), `NOT_DONE` = cửa vẫn như trước.
- `BOOT.openGates`: backend lấy trạng thái cửa theo máy, cả mở lẫn đóng. Firmware cũ gửi `openColumns`: chỉ đánh dấu mở.
- Cửa mở quá 15 phút: nhắc một lần người làm và người quản lý, có nêu cửa nào đang mở.
