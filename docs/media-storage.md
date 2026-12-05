# Ảnh trong Azure Blob Storage (issue #80)

Mọi ảnh (sản phẩm, máy, phản ánh của khách, ảnh bằng chứng work order #82) đi qua **một** dịch vụ của backend và nằm trong Azure
Blob Storage, không còn là URL gõ tay hay BYTEA trong PostgreSQL. Tạo tài nguyên Azure, cấu hình staging, xoay khóa:
[infra/azure/README.md](../infra/azure/README.md).

```text
Admin ──PUT multipart──> Backend ── kiểm tra, xoay, bỏ EXIF, thu nhỏ, mã hóa lại ──> Azure Blob
                            │                                                     ├─ catalog  (public, cache 1 năm)
                            └── media_files (PostgreSQL)                          └─ private  (chỉ qua URL ký 5 phút)
Kiosk /buy, web ──<img src=imageUrl>──> catalog
Web quản trị ──GET .../photos/{id} (kiểm tra quyền) ──302──> URL ký ──> private
```

## Hai container

| Container | Ảnh | Đọc | Cache-Control |
| --- | --- | --- | --- |
| `catalog` | `PRODUCT_IMAGE`, `MACHINE_IMAGE` | ẩn danh, URL cố định | `public, max-age=31536000, immutable` |
| `private` | `CUSTOMER_REPORT_PHOTO`, `WORK_ORDER_EVIDENCE` (#82, [work-order-evidence.md](work-order-evidence.md)) | URL ký chỉ-đọc, sống `MEDIA_SIGNED_URL_TTL` (5 phút) | `private, no-store` |

Tên blob bất biến: `{thư mục}/{id chủ}/{id ảnh}.jpg` và `…-thumb.jpg` (thư mục `products`, `machines`, `customer-reports`,
`work-orders`). Upload mới = tên mới, nên cache 1 năm an toàn; không bao giờ ghi đè (upload có `If-None-Match: *`).

## Quy trình xử lý (chung cho mọi loại)

1. Kích thước: ≤ 10 MB (giới hạn multipart; ảnh phản ánh công khai vẫn ≤ 2 MB mỗi ảnh) và ≤ 25 megapixel — kiểm tra **trước** khi giải mã.
2. Loại theo magic bytes: JPEG hoặc PNG (iOS Safari đổi HEIC sang JPEG khi upload); tên file và Content-Type khai báo bị bỏ qua. Khác → 400.
3. Đọc EXIF Orientation và DateTimeOriginal (→ `captured_at`, chỉ để tham khảo; múi giờ lấy từ OffsetTimeOriginal, thiếu thì múi giờ
   kinh doanh), rồi xoay ảnh cho đúng chiều.
4. Thu nhỏ: cạnh dài ≤ 1600 px; thumbnail cạnh dài 400 px. Ảnh nhỏ hơn không bị phóng to.
5. Mã hóa lại (JPEG chất lượng 0.85; PNG giữ PNG, giữ độ trong suốt) → ảnh lưu không còn EXIF / GPS / ICC / text chunk.
6. SHA-256 của bytes đã lưu (`media_files.sha256`).
7. Upload ảnh + thumbnail kèm Content-Type và Cache-Control, rồi ghi dòng `media_files` **trong cùng transaction** với thay đổi nghiệp vụ.
   Transaction rollback → blob vừa upload bị xóa (hook after-rollback). Storage lỗi → **503** `MEDIA_STORAGE_UNAVAILABLE`, không có dòng
   nào được ghi.

Code: `media/service/ImageProcessor` (bước 1–6), `media/service/MediaService` (bước 7), `media/storage/AzureBlobMediaStorage`.

## API

| Method | Endpoint | Quyền |
| --- | --- | --- |
| `PUT` | `/api/v1/products/{id}/image` (multipart, part `file`) | `PRODUCT_WRITE` (ADMIN) |
| `DELETE` | `/api/v1/products/{id}/image` | `PRODUCT_WRITE` (ADMIN) |
| `PUT` | `/api/v1/machines/{id}/image` (multipart, part `file`) | `MACHINE_WRITE` (ADMIN) |
| `DELETE` | `/api/v1/machines/{id}/image` | `MACHINE_WRITE` (ADMIN) |

- `PUT` thay ảnh: ảnh mới được lưu, ảnh cũ **soft delete** (blob còn 7 ngày rồi job dọn xóa). Trả về sản phẩm / máy với URL mới.
- `DELETE` gỡ ảnh đã upload (soft delete). Không có ảnh → không đổi gì (idempotent).
- Ghi `audit_logs`: `PRODUCT_IMAGE_UPDATED` / `PRODUCT_IMAGE_REMOVED`, `MACHINE_IMAGE_UPDATED` / `MACHINE_IMAGE_REMOVED` (id ảnh, tên blob,
  kích thước, sha256; không có URL).
- Lỗi: 400 (`fieldErrors.file`), 403 (STAFF), 404, 413 (request quá giới hạn), 503 `MEDIA_STORAGE_UNAVAILABLE` (thử lại sau, header
  `Retry-After`).

Thử bằng curl (token ADMIN):

```bash
curl -X PUT -H "Authorization: Bearer $TOKEN" -F "file=@mango.jpg" https://<backend>/api/v1/products/<id>/image
```

### Phản hồi thay đổi

| Phản hồi | Trường |
| --- | --- |
| Sản phẩm (`/products`), catalog kiosk (`/kiosk/catalog`) | `imageUrl` = URL ảnh đã upload, nếu không có thì `imageUrl` cũ (URL gõ tay), nếu không có thì `null`; `thumbnailUrl` |
| Máy (`/machines`), `/kiosk/me` | `imageUrl`, `thumbnailUrl` |
| Chi tiết phản ánh | mỗi ảnh có `url` (ảnh gốc) và `thumbnailUrl` (URL ký, hết hạn sau vài phút — tải lại chi tiết để có URL mới) |

`/buy` không cần sửa: vẫn đọc `imageUrl` của catalog. Trường `imageUrl` dạng text trong body tạo / sửa sản phẩm vẫn được nhận nhưng đã
**deprecated** (Swagger); nó chỉ hiển thị khi sản phẩm chưa có ảnh upload.

### Ảnh phản ánh của khách

- Ảnh mới (form công khai) vào container `private`, `customer_report_photos.media_id` được đặt, `data` = NULL.
- Chi tiết phản ánh (`GET /api/v1/customer-reports/{id}`): mỗi ảnh có `url` (ảnh gốc) và `thumbnailUrl`, đều là URL ký 5 phút. Web dùng
  thẳng trong `<img src>`; không cần CORS trên storage. Ảnh cũ chưa chuyển (BYTEA): `url` = `thumbnailUrl` = `null`.
- `GET /api/v1/customer-reports/{id}/photos/{photoId}`: sau khi kiểm tra quyền như cũ → **302** tới URL ký (5 phút, `private, no-store`).
  Ảnh cũ chưa chuyển (BYTEA) vẫn được trả trực tiếp như trước. Trình duyệt **không** đọc được 302 này bằng `fetch` (chuyển sang origin
  `*.blob.core.windows.net` không có CORS): web dùng `url` trong chi tiết, chỉ gọi endpoint này cho ảnh cũ (cùng origin, 200).
- Chuyển ảnh cũ: `MEDIA_MIGRATE_REPORT_PHOTOS=true` rồi khởi động lại backend (một lần; theo lô 50, mỗi ảnh một transaction, bỏ qua ảnh đã
  chuyển, chạy lại an toàn, log chỉ có số lượng). Cột `data` bị xóa ở migration sau khi đã kiểm tra trên staging.

## Dọn dẹp

`MediaCleanupJob`, mỗi ngày 03:30 (giờ kinh doanh, `MEDIA_CLEANUP_CRON`):

- ảnh soft delete quá `MEDIA_SOFT_DELETE_RETENTION` (7 ngày) → xóa blob + thumbnail, giữ dòng `media_files` (`deleted_at`, `purged_at`) để
  audit;
- kiểm tra blob mồ côi (blob không có dòng `media_files`): chỉ log WARN số lượng, **không** xóa.

## Cấu hình

| Biến | Mặc định | Ý nghĩa |
| --- | --- | --- |
| `AZURE_STORAGE_CONNECTION_STRING` | — | **bí mật**; thiếu thì backend không khởi động (trừ profile test). Không bao giờ được log |
| `MEDIA_PUBLIC_BASE_URL` | URL container `catalog` của account | gốc của `imageUrl`, ví dụ `https://stfreshvendstg.blob.core.windows.net/catalog` |
| `MEDIA_CATALOG_CONTAINER` / `MEDIA_PRIVATE_CONTAINER` | `catalog` / `private` | tên container |
| `MEDIA_SIGNED_URL_TTL` | `PT5M` | thời hạn URL ký (tối đa 1 giờ) |
| `MEDIA_STORAGE_TIMEOUT` / `MEDIA_STORAGE_MAX_TRIES` | `PT10S` / `4` | timeout mỗi lần gọi, số lần thử (retry mũ của SDK) |
| `MEDIA_SOFT_DELETE_RETENTION` | `P7D` | thời gian giữ blob của ảnh đã soft delete |
| `MEDIA_MIGRATE_REPORT_PHOTOS` | `false` | chuyển ảnh phản ánh BYTEA khi khởi động |
| `MEDIA_CLEANUP_ENABLED` / `MEDIA_CLEANUP_CRON` | `true` / `0 30 3 * * *` | job dọn dẹp |

Log chỉ có tên container và tên blob; connection string, account key và chữ ký SAS không bao giờ xuất hiện (có test kiểm tra).

## Chạy local

```powershell
docker compose -f infra/docker-compose.yml up -d azurite
```

Backend với `SPRING_PROFILES_ACTIVE=dev`: để trống `AZURE_STORAGE_CONNECTION_STRING` thì dùng `UseDevelopmentStorage=true` (Azurite `127.0.0.1:10000`), container
`catalog` (public) và `private` được tạo khi khởi động. Test dùng storage trong bộ nhớ (profile `test`) và Azurite qua Testcontainers
(`AzuriteMediaStorageTest`).
