# Hướng dẫn BE sửa: ảnh phản ánh của khách không hiện trên web quản trị (#80)

Mã lỗi: **BE-80-CORS** · Mức: **Cao** (Admin/Staff không xem được bằng chứng của khách) · Phát hiện: 04/12/2026 khi FE test bản deploy.

## 1. Hiện tượng

- Môi trường: web `https://vending-machine-fe.vercel.app` (Vercel proxy `/api` → `https://104-214-184-23.sslip.io`), BE nhánh `dev` sau #80, storage `stfreshvendstg`.
- Tái hiện:
  1. Mở link báo sự cố của máy (QR kiosk) → gửi phản ánh có 1 ảnh PNG. Kết quả: 201, mã `RPT-20261204-MTZA`. **Đạt.**
  2. Đăng nhập ADMIN → Phản ánh của khách → mở `RPT-20261204-MTZA`.
  3. Khối "Ảnh khách gửi" báo **"Không tải được ảnh 1 của phản ánh rpt-20261204-mtza."**
- Console trình duyệt:

```
Access to fetch at 'https://stfreshvendstg.blob.core.windows.net/private/customer-reports%2F0cfe16f9-…%2Fec3458c4-….png?sv=2024-11-04&spr=https&se=…&sr=b&sp=r&sig=…'
(redirected from 'https://vending-machine-fe.vercel.app/api/v1/customer-reports/0cfe16f9-…/photos/0256cb96-…')
from origin 'https://vending-machine-fe.vercel.app' has been blocked by CORS policy:
No 'Access-Control-Allow-Origin' header is present on the requested resource.
```

- Kiểm tra trực tiếp storage (không cần đăng nhập):

```bash
curl -i -X OPTIONS \
  -H "Origin: https://vending-machine-fe.vercel.app" \
  -H "Access-Control-Request-Method: GET" \
  "https://stfreshvendstg.blob.core.windows.net/private/x"
# HTTP/1.1 403 CORS not enabled or no matching rule found for this request.
```

Không bị ảnh hưởng (đã test, hiện bình thường): ảnh bằng chứng phiếu công việc, ảnh sản phẩm, ảnh máy, thumbnail trong danh sách. Các ảnh này FE gắn thẳng URL vào `<img src>`.

## 2. Nguyên nhân

| Bước | Chi tiết |
| --- | --- |
| BE | `CustomerReportController.photo` (`backend/src/main/java/com/fruitmachine/backend/customerreport/controller/CustomerReportController.java`, khoảng dòng 98–108) trả **302** `Location: <signed URL>` khi ảnh đã nằm trên blob (`photo.getMediaId() != null`, xem `CustomerReportAdminService.photo`). |
| FE | Endpoint này cần `Authorization: Bearer …` (quyền `CUSTOMER_REPORT_READ`). Thẻ `<img>` không gửi được header, nên FE phải đọc bằng `fetch()` rồi tạo object URL (`customerReportsApi.photo` → `requestBlob`). |
| Trình duyệt | `fetch` đi theo 302 sang origin khác (`*.blob.core.windows.net`) ở chế độ CORS. Phản hồi của Azure phải có `Access-Control-Allow-Origin`, nếu không thì bị chặn. |
| Storage | `infra/azure/setup-storage.sh` bước 5/6 **cố ý không đặt CORS** ("`<img>` tags need none"), `infra/azure/README.md` dòng 16 cũng ghi vậy. Giả định này đúng với ảnh có URL trong JSON, nhưng **sai với endpoint ảnh phản ánh 302** vì endpoint đó buộc phải gọi bằng `fetch`. |

Tóm lại: thiết kế 302 + storage không CORS thì **không trình duyệt nào đọc được** ảnh qua endpoint có token.

## 3. Cách sửa

Chọn **một** trong hai. Khuyến nghị **cách B** (đúng tinh thần "không CORS" của #80, giống ảnh bằng chứng phiếu). Cách A nhanh hơn nếu cần chữa cháy.

### Cách A (nhanh, chỉ cấu hình): bật CORS cho Blob service

1. Chạy một lần (người có quyền trên subscription, đã `az login`):

```bash
az storage account blob-service-properties update \
  --resource-group rg-freshvend-staging \
  --account-name stfreshvendstg \
  --enable-delete-retention true --delete-retention-days 7 \
  --cors-rules '[{
      "allowedOrigins": ["https://vending-machine-fe.vercel.app", "http://localhost:5173"],
      "allowedMethods": ["GET", "HEAD"],
      "allowedHeaders": ["*"],
      "exposedHeaders": ["Content-Type", "Content-Length"],
      "maxAgeInSeconds": 3600
  }]'
```

   (Lệnh cũ tương đương nếu bản `az` không có `--cors-rules`, cần quyền shared key:
   `az storage cors add --services b --methods GET HEAD --origins https://vending-machine-fe.vercel.app http://localhost:5173 --allowed-headers '*' --exposed-headers 'Content-Type,Content-Length' --max-age 3600 --account-name stfreshvendstg`)

2. Đưa vào `infra/azure/setup-storage.sh` bước 5/6 để lần chạy sau không mất, thêm biến `CORS_ORIGINS` (mặc định 2 origin trên, cách nhau bằng dấu cách). Sửa câu chú thích "CORS rules are left empty on purpose" và dòng CORS trong `infra/azure/README.md`.
3. Không thêm `PUT/POST/DELETE` và không cho `*` ở `allowedOrigins`: upload vẫn đi qua backend.
4. Origin production thật (domain riêng nếu có) phải thêm vào danh sách khi đổi domain.

Lưu ý bảo mật: CORS chỉ cho phép trang web của mình **đọc** phản hồi; URL ký vẫn là thứ cấp quyền (hết hạn 5 phút, `sp=r`). Không mở thêm quyền nào.

### Cách B (khuyến nghị, đổi API): trả URL ký của ảnh gốc trong JSON chi tiết

Hiện `ReportPhotoResponse` đã có `thumbnailUrl` (URL ký thumbnail 400 px). Thêm `url` cho ảnh gốc, FE dùng `<img src>` như ảnh bằng chứng phiếu, không cần CORS.

1. `backend/src/main/java/com/fruitmachine/backend/customerreport/dto/ReportPhotoResponse.java`:

```java
public record ReportPhotoResponse(UUID id, String contentType, int sizeBytes,
        @Schema(description = "Issue #80: signed read-only URL of the 400 px thumbnail, valid for a few minutes ...", types = {"string", "null"}) String thumbnailUrl,
        @Schema(description = "Signed read-only URL of the full photo, valid for a few minutes (fetch the report again for a new one); "
                + "null for photos not yet moved to blob storage (then use GET .../photos/{photoId}).", types = {"string", "null"}) String url) {
}
```

2. `CustomerReportPhotoRepository.PhotoInfo` + query `findInfoByReportId`: lấy thêm blob ảnh gốc trong cùng câu (không N+1):

```java
interface PhotoInfo {
    UUID getId();
    String getContentType();
    int getSizeBytes();
    /** Issue #80: private thumbnail blob; null for rows still stored in the database. */
    String getThumbnailBlobName();
    /** Private blob of the full photo; null for rows still stored in the database. */
    String getBlobName();
}

@Query("select p.id as id, p.contentType as contentType, p.sizeBytes as sizeBytes, m.thumbnailBlobName as thumbnailBlobName,"
        + " m.blobName as blobName"
        + " from CustomerReportPhoto p left join MediaFile m on m.id = p.mediaId"
        + " where p.reportId = :reportId order by p.createdAt, p.id")
List<PhotoInfo> findInfoByReportId(@Param("reportId") UUID reportId);
```

3. `CustomerReportAdminService.detail(...)` (dòng ~212–213):

```java
var photoList = photos.findInfoByReportId(report.getId()).stream()
        .map(p -> new ReportPhotoResponse(p.getId(), p.getContentType(), p.getSizeBytes(),
                media.signedUrl(p.getThumbnailBlobName()), media.signedUrl(p.getBlobName()))).toList();
```

   `MediaService.signedUrl(String)` đã trả null khi tên blob null, nên ảnh cũ tự có `url = null`.
4. Giữ nguyên endpoint `GET /customer-reports/{id}/photos/{photoId}` (302) cho ảnh cũ / client khác; **ảnh cũ chưa chuyển sang blob** vẫn stream 200 với cùng origin nên FE đọc được.
5. Quyền: `url` chỉ có trong response đã qua `visible(id)` (`CUSTOMER_REPORT_READ`), như `thumbnailUrl` hiện nay. Không ghi log URL ký.
6. Cập nhật `api-contract/api.yaml` (schema `ReportPhotoResponse` thêm `url`, nullable) và `docs/media-storage.md` mục ảnh phản ánh.
7. Test BE:
   - `GET /customer-reports/{id}` với ảnh blob: `photos[0].url` khác null, bắt đầu bằng `https://`, chứa `sig=` và `sp=r`; ảnh cũ (data trong DB): `url` = null.
   - STAFF không thấy phản ánh ngoài phiếu của mình: vẫn 404 như cũ, không lộ URL.

Sau khi BE xong cách B, FE sẽ: dùng `photos[i].url` (hoặc `thumbnailUrl` khi chỉ cần ảnh nhỏ) qua `<img src>`, chỉ gọi endpoint `/photos/{photoId}` khi `url` = null. Báo FE khi merge để chạy lại test.

## 4. Kiểm tra sau khi sửa

1. Gửi phản ánh mới có ảnh từ link QR của kiosk.
2. ADMIN mở chi tiết phản ánh trên `https://vending-machine-fe.vercel.app`: ảnh hiện, không có lỗi CORS trong console.
3. Cách A: `curl -i -X OPTIONS -H "Origin: https://vending-machine-fe.vercel.app" -H "Access-Control-Request-Method: GET" https://stfreshvendstg.blob.core.windows.net/private/x` phải trả 200 kèm `Access-Control-Allow-Origin: https://vending-machine-fe.vercel.app`.
4. Cách B: response chi tiết có `photos[].url`; mở URL đó trong tab mới thấy ảnh; sau 5 phút URL hết hạn (403 từ Azure) và tải lại chi tiết thì có URL mới.
5. STAFF có phiếu INCIDENT liên kết xem được ảnh; STAFF không liên quan nhận 404.
