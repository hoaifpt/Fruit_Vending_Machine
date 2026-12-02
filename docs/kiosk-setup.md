# Ghép kiosk và bảo vệ kiosk key (issue #78)

Trang `/buy` không còn cần key nhúng sẵn trong bản build (`VITE_KIOSK_API_KEY`): biến `VITE_*` được biên dịch vào JavaScript công
khai, ai cũng đọc được (F12 / tải bundle), mỗi máy phải build riêng và đổi key phải build lại. Mô hình mới:

```text
một bản build công khai cho mọi kiosk
lần đầu mở /buy → màn hình cài đặt ẩn → nhập MÃ GHÉP ngắn dùng một lần
→ backend cấp key của máy cho thiết bị đó → lưu trong localStorage của tablet → gửi X-Kiosk-Key như hiện nay
```

Phần màn hình cài đặt, localStorage, cử chỉ ẩn / PIN và việc bỏ `VITE_KIOSK_API_KEY` thuộc frontend (task riêng). Key cũ do Admin cấp
(kể cả key đang nằm trong `VITE_KIOSK_API_KEY`) vẫn hoạt động cho tới khi bị thu hồi hoặc máy được ghép lại.

## Quy trình ghép

1. Admin (portal) chọn máy → **Ghép kiosk**: `POST /api/v1/machines/{machineId}/kiosk-pairing-codes` (`KIOSK_PAIRING_MANAGE`, ADMIN)
   → mã ví dụ `K7QF-2M9A`, hết hạn sau 10 phút, dùng một lần. Mã chỉ hiển thị **một lần**.
2. Kỹ thuật viên nhập mã trên màn hình cài đặt của tablet → `POST /api/v1/public/kiosk-pairings`
   `{ "code": "K7QF-2M9A", "deviceLabel": "Tablet Thư viện" }`.
3. Backend (một transaction, khóa máy rồi khóa dòng mã): kiểm tra mã → thu hồi key ACTIVE hiện tại của máy (người thu hồi = người tạo mã)
   → cấp key mới (`issuedVia = PAIRING`, `deviceLabel`) → đánh dấu mã đã dùng → audit `KIOSK_PAIRED` → trả `201`:

```json
{ "kioskKey": "fvk_ab12cd34ef56_…", "credentialId": "…",
  "machine": { "id": "…", "code": "FV-01", "name": "FreshVend – Thư viện", "status": "ACTIVE" } }
```

4. Tablet lưu `kioskKey` và dùng `X-Kiosk-Key`; kiểm tra lại bằng `GET /api/v1/kiosk/me` (có `credentialId`, `deviceLabel`, `issuedVia`).

### Mã ghép

| Quy tắc | Giá trị |
| --- | --- |
| Định dạng | 8 ký tự Crockford base32 từ `SecureRandom` (≈ 40 bit), hiển thị `XXXX-XXXX` |
| Chuẩn hóa khi nhập | chữ hoa, bỏ khoảng trắng / gạch, `O` → `0`, `I` / `L` → `1` |
| Hạn | `KIOSK_PAIRING_TTL` (mặc định `PT10M`, tối đa `PT30M`) |
| Lưu trữ | chỉ `code_hash = HMAC-SHA256(mã chuẩn hóa, KIOSK_PAIRING_SECRET)`; không bao giờ lưu, log hay audit mã gốc |
| Một mã mở mỗi máy | tạo mã mới hủy mã đang mở (mã đã hết hạn được hệ thống đóng với `cancelled_at = expires_at`) |
| Máy INACTIVE | tạo mã → 409 `MACHINE_INACTIVE`; ghép → 400 như mã sai |

`GET …/kiosk-pairing-codes` xem lịch sử (OPEN / USED / CANCELLED / EXPIRED, không có mã); `POST …/{id}/cancel` hủy mã đang mở
(409 `PAIRING_CODE_CLOSED` nếu đã dùng / hủy). Audit `KIOSK_PAIRING_CODE_CREATED` / `CANCELLED` (máy, hạn; không có mã).

### Bảo vệ endpoint công khai

- `SecurityConfig` chỉ mở đúng `POST /api/v1/public/kiosk-pairings` (và form phản ánh `/api/v1/public/report-forms/**` của #74); đường dẫn
  khác dưới `/api/v1/public` vẫn cần đăng nhập.
- Mã không tồn tại / đã dùng / đã hủy / hết hạn, máy INACTIVE, mã sai định dạng → cùng một `400 INVALID_PAIRING_CODE`.
- 5 lần thử / phút / địa chỉ; khi đã có 30 lần thất bại trong 10 phút (toàn hệ thống) mọi lần thử đều `429` + `Retry-After` — dò vét
  mã 40 bit trong 10 phút là không khả thi. Đếm trước khi đọc body.
- Hai lần ghép đồng thời với một mã: chỉ một thành công (khóa dòng).
- Field lạ → 400; `deviceLabel` tùy chọn (≤ 64 ký tự). Log chỉ có một dòng WARN mỗi phút về số lần thất bại, không bao giờ có mã hay key;
  audit `KIOSK_PAIRED` lưu HMAC của địa chỉ (`ipHash`), không lưu địa chỉ gốc.

## Endpoint tự phục vụ của kiosk (`ROLE_KIOSK`)

| Method | Endpoint | Mục đích |
| --- | --- | --- |
| `GET` | `/api/v1/kiosk/me` | máy + `credentialId`, `deviceLabel`, `issuedVia` (màn hình cài đặt kiểm tra key đã lưu) |
| `GET` | `/api/v1/kiosk/orders/current` | đơn mở của máy (PENDING_PAYMENT, PAID, DISPENSING) kèm payment hiện tại, hoặc `204` — kiosk tải lại / bị treo vẫn tiếp tục được đơn |
| `POST` | `/api/v1/kiosk/unpair` | tự thu hồi key của mình (tablet chuyển chỗ / reset); request sau → 401 |

## Giới hạn khi key bị lộ

| Biện pháp | Chi tiết |
| --- | --- |
| Một đơn mở mỗi máy | `ORDER_MAX_OPEN_PER_MACHINE` (mặc định 1): tạo đơn khi máy đã có đơn PENDING_PAYMENT chưa hết hạn → 409 `KIOSK_ORDER_IN_PROGRESS`, `fieldErrors` có `orderId`, `status`; kiosk tiếp tục (`orders/current`) hoặc hủy đơn đó. Dòng máy được khóa độc quyền khi tạo đơn nên hai yêu cầu đồng thời chỉ tạo một đơn. PAID / DISPENSING không tính. |
| Giới hạn theo key | `POST /kiosk/orders` 10 / phút, `POST /kiosk/orders/{id}/payments` 10, `POST /kiosk/orders/{id}/cancel` 20, mọi request khác 120 (kiosk poll 2–3 s) → `429` + `Retry-After`; mỗi key tối đa một WARN / phút (chỉ có prefix, không có key) |
| Lần dùng cuối | `last_used_at` cập nhật tối đa 1 lần / phút / key, chạy nền sau request, lỗi không bao giờ làm hỏng request; danh sách key (`GET /machines/{id}/kiosk-credentials`) có `issuedVia`, `deviceLabel`, `lastUsedAt` |

Hai thiết bị dùng chung một key không được phát hiện ở issue này; Admin xem `lastUsedAt` và có thể ghép lại / thu hồi bất cứ lúc nào.

## Xoay vòng, thu hồi, khi key bị lộ

- **Đổi tablet / xoay key định kỳ**: tạo mã ghép mới và ghép tablet → key cũ bị thu hồi ngay.
- **Tablet bị lấy mất / reset**: Admin thu hồi key (`POST /machines/{id}/kiosk-credentials/{credentialId}/revoke`) hoặc kiosk tự gọi `unpair`.
- **Key bị lộ** (thấy trong log trình duyệt, ảnh chụp, bundle cũ): ghép lại máy ngay (thu hồi key cũ), kiểm tra `lastUsedAt` và các đơn
  PENDING_PAYMENT / audit của máy; thiệt hại tối đa là một đơn giữ chỗ trong thời gian giữ hàng (mặc định 5 phút) cho tới khi thu hồi.
- `KIOSK_PAIRING_SECRET` phải được đặt ở staging / production (`.env` không commit); thiếu thì mỗi lần khởi động dùng secret ngẫu nhiên
  và mã đang mở mất hiệu lực sau khi khởi động lại.
- Endpoint cấp key của Admin (`POST /machines/{id}/kiosk-credentials`, `issuedVia = ADMIN`) vẫn giữ làm phương án dự phòng.

## Database (V26)

`kiosk_pairing_codes` (hash HMAC hex, hạn > lúc tạo, `used_at` ⇔ `used_credential_id`, không vừa dùng vừa hủy, partial UNIQUE một mã mở
mỗi máy), `kiosk_credentials.issued_via` (ADMIN / PAIRING, key cũ = ADMIN), `device_label`, `last_used_at`; quyền `KIOSK_PAIRING_MANAGE`
→ ADMIN (có thể cấp cho STAFF qua API vai trò nếu muốn nhân viên tại chỗ tự ghép). Chi tiết: [database-migration.md](database-migration.md).

## Kiểm thử

`KioskPairingIntegrationTest` (schema, tạo / liệt kê / hủy mã + audit, quyền, ghép + key cũ 401, chuẩn hóa, mã sai đều 400 như nhau,
ghép đồng thời, giới hạn theo địa chỉ và toàn cục, không lộ key / mã trong log, đường dẫn public khác cần đăng nhập, `orders/current`,
`unpair`, một đơn mở mỗi máy + đồng thời, giới hạn theo key, `last_used_at`), `KioskLastUsedRecorderTest` (lỗi cập nhật không ném ra
ngoài, giới hạn 1 lần / phút).
