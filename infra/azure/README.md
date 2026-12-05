# Azure Blob Storage cho ảnh (issue #80)

Ảnh sản phẩm, ảnh máy và ảnh phản ánh của khách nằm trong Azure Blob Storage; backend là nơi duy nhất ghi vào đó. Thiết kế phía
backend: [docs/media-storage.md](../../docs/media-storage.md).

| Mục | Giá trị |
| --- | --- |
| Resource group | `rg-freshvend-staging` |
| Storage account | `stfreshvendstg` (tên toàn cầu, chữ thường + số; nếu bị chiếm thì đặt `STORAGE_ACCOUNT=<tên khác>`) |
| Loại / SKU / vùng | StorageV2, Standard_LRS, Southeast Asia |
| Bảo mật | chỉ HTTPS, TLS ≥ 1.2, shared key bật (connection string), cho phép public blob (chỉ dùng cho `catalog`) |
| Container `catalog` | public mức **Blob**: đọc ẩn danh khi biết tên blob, không liệt kê được |
| Container `private` | không public; chỉ đọc qua URL ký (SAS) 5 phút do backend cấp sau khi kiểm tra quyền |
| Soft delete blob | 7 ngày |
| Lifecycle | `private/work-orders/*` cũ hơn 180 ngày → tier Cool |
| CORS | không (upload đi qua backend; mọi ảnh, kể cả ảnh private, được web dùng qua URL trong JSON với thẻ `<img>`, không cần CORS; endpoint 302 ảnh phản ánh không dùng được bằng `fetch` từ trình duyệt) |

## Tạo / cập nhật (một lần, chạy lại an toàn)

Cần Azure CLI, đăng nhập đúng subscription:

```bash
az login
```

```bash
az account set --subscription "<subscription id>"
```

```bash
./infra/azure/setup-storage.sh
```

Script không in khóa. Nó in bảng tóm tắt (tên, vùng, HTTPS, TLS, public access của từng container, soft delete) — dán bảng đó vào PR
để ghi nhận.

## Đưa cấu hình vào server staging

Trên VM, trong `/opt/afvm-server/Fruit_Vending_Machine/.env` (Git bỏ qua file này). Lấy connection string bằng lệnh dưới (chạy ở máy
có `az`, sao chép thẳng vào `.env`, **không** dán vào chat / issue / log):

```bash
az storage account show-connection-string -g rg-freshvend-staging -n stfreshvendstg --query connectionString -o tsv
```

```dotenv
AZURE_STORAGE_CONNECTION_STRING=<kết quả lệnh trên>
MEDIA_PUBLIC_BASE_URL=https://stfreshvendstg.blob.core.windows.net/catalog
```

Rồi khởi động lại backend (`sudo docker compose up -d --build app`). Thiếu `AZURE_STORAGE_CONNECTION_STRING` thì backend **không khởi
động** (log nêu rõ biến thiếu). Kiểm tra: log có `Media storage: Azure Blob, containers catalog (public) and private (private)`; upload
một ảnh sản phẩm trên web quản trị và mở `imageUrl` trong trình duyệt.

### Chuyển ảnh phản ánh cũ (BYTEA) sang blob

Một lần, sau khi backend chạy ổn với Azure: thêm `MEDIA_MIGRATE_REPORT_PHOTOS=true` vào `.env`, khởi động lại backend, đọc log
(`Customer report photo move finished: N moved, 0 skipped, 0 failed`), rồi xóa biến đó và khởi động lại. Chạy lại cũng không sao
(ảnh đã chuyển được bỏ qua). Cột `customer_report_photos.data` chỉ bị xóa ở một migration sau, khi đã kiểm tra xong trên staging.

## Xoay vòng khóa (key rotation)

Storage account có hai khóa; backend chỉ dùng một khóa tại một thời điểm, nên xoay không gây gián đoạn:

1. Tạo lại **key2** (đang không dùng):

   ```bash
   az storage account keys renew -g rg-freshvend-staging -n stfreshvendstg --key key2 --output none
   ```

2. Lấy connection string theo key2 và thay vào `.env` trên server, khởi động lại backend, kiểm tra upload / xem ảnh:

   ```bash
   az storage account show-connection-string -g rg-freshvend-staging -n stfreshvendstg --key secondary --query connectionString -o tsv
   ```

3. Tạo lại **key1** (khóa cũ, giờ không còn ai dùng):

   ```bash
   az storage account keys renew -g rg-freshvend-staging -n stfreshvendstg --key key1 --output none
   ```

Lần xoay sau làm ngược lại (renew key1 → chuyển `.env` sang key1 → renew key2). URL ký đã phát ra trước đó hết hiệu lực khi khóa ký
chúng bị tạo lại (tối đa 5 phút, không ảnh hưởng ảnh catalog). Xoay ngay khi nghi lộ khóa, và định kỳ (ví dụ 90 ngày).

## Việc sau (ngoài phạm vi #80)

- **Entra ID / managed identity** thay cho connection string khi backend chạy trên Azure (App Service / Container Apps / VM có
  managed identity): cấp vai trò `Storage Blob Data Contributor` cho identity, ký URL bằng *user delegation SAS*, rồi tắt shared key
  (`--allow-shared-key-access false`).
- CDN / Azure Front Door trước container `catalog`.

## Local

Không cần tài khoản Azure: Azurite trong [`infra/docker-compose.yml`](../docker-compose.yml) (cổng 10000), backend chạy với
`SPRING_PROFILES_ACTIVE=dev` (connection string `UseDevelopmentStorage=true`, container được tạo khi khởi động). Staging không chạy
Azurite (`docker-compose.staging.yml`).
