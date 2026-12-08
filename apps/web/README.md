# Fruit Vending Machine — Web

Ứng dụng frontend cho hệ thống máy bán trái cây, gồm trang giới thiệu công khai, đăng nhập admin/staff, khu quản trị, màn hình nhân viên và màn hình mua hàng tại kiosk.

**Trạng thái:** khu quản trị ADMIN/STAFF (`/login`, `/admin/*`) đã tích hợp backend REST theo `api-contract/api.yaml`: đăng nhập JWT, phân quyền theo vai trò, người dùng, sản phẩm, máy, ngăn, khóa kiosk, lô hàng, tồn kho, đơn hàng, thanh toán và log webhook. Màn hình kiosk (`/buy`) đã nối API kiosk: danh mục, đơn một hộp, thanh toán VietQR và polling tới `PAID`. Nhả hàng qua ESP32 chưa làm (backend Milestone 3).

## Công nghệ

- React 19, TypeScript 6, Vite 8.
- CSS responsive, minh họa trái cây WebP và hỗ trợ giảm chuyển động.
- Oxlint để kiểm tra mã nguồn; Node.js Test Runner để kiểm thử.

## Khởi chạy

Khuyến nghị Node.js 24 LTS và npm. Cần backend chạy ở `http://localhost:8080` (xem [JWT authentication](../../docs/jwt-authentication.md)). Thực hiện từ thư mục gốc repository:

```powershell
cd apps/web
npm ci
npm run dev
```

Mở địa chỉ Vite in trong terminal, thường là `http://localhost:5173`. Nếu đang ở `apps/web`, bỏ qua lệnh `cd`.

### Chạy không cần backend (mock)

```powershell
npm run dev:mock
```

Toàn bộ web (admin, đăng nhập, kiosk) chạy trên dữ liệu giả trong bộ nhớ, dựng từ seed dev; tải lại trang là về dữ liệu ban đầu. Đăng nhập bằng `admin@freshvend.test` / `mock-admin-password` hoặc `staff@freshvend.test` / `mock-staff-password` (giá trị giả, chỉ dùng cho mock). Kiosk `/buy` tự xác nhận thanh toán sau 15 giây.

Chỉ mock một phần: đặt `VITE_API_MOCK` trong `.env.local` (`all` hoặc danh sách nhóm: `auth,users,products,machines,slots,kiosk-credentials,batches,inventory,orders,payments,webhook-logs,kiosk,roles,alerts,telemetry,customer-reports,refunds,reports,dashboard`; `alerts` mô phỏng API cảnh báo thật (gồm `POST /alerts/{id}/work-orders`), `telemetry` mô phỏng số đo và sự kiện máy; `refunds` mô phỏng API hoàn tiền thật (ứng viên, ghi nhận, danh sách, tổng); `reports` mô phỏng API báo cáo bán hàng thật (summary, timeseries, peak-hours, products, machines, xuất CSV/PDF), `dashboard` mô phỏng `GET /dashboard/overview`; `customer-reports` mô phỏng phản ánh của khách (form công khai theo token máy, link QR của kiosk, quản trị phản ánh, đổi mã QR), giới hạn 5 lần gửi/phút trong bộ nhớ, mỗi phản ánh mở hoặc gắn vào một phiếu INCIDENT), rồi chạy `npm run dev`; nhóm không bật vẫn gọi API thật. Muốn mock nhóm `kiosk` theo cách này thì ghép tablet bằng mã (`window.__fvMock.createPairingCode()` trong console) hoặc đặt `VITE_KIOSK_API_KEY` một giá trị bất kỳ làm khóa dev dự phòng. Mock giữ phiên kiosk (khóa, đơn đang mở) trong sessionStorage của tab để thử tải lại giữa đơn; `?scenario=rate-limit` cho 429 + Retry-After. Khi không mock nhóm `auth`, đăng nhập đi qua backend thật; token thật mang tài khoản mà dữ liệu mock không có, nên mock dựng một tài khoản tạm từ claim của token (`sub`, `email`, `roles`) và xét quyền theo bảng vai trò của mock thay vì trả 401. Token hết hạn hoặc thiếu `roles` vẫn bị 401.

Mock chỉ dành cho máy phát triển và demo, **không bao giờ triển khai**:

- `npm run build` (mode `production`) dừng ngay nếu `VITE_API_MOCK` có giá trị (trong `.env*.local` hoặc biến môi trường CI), và sau khi build chạy `scripts/check-dist.mjs` để chắc `dist/` không chứa mã mock (`installMock` và các chuỗi riêng của `src/api/mock`).
- `vite build --mode mock` vẫn chạy được để demo cục bộ, nhưng bản build đó chứa mock và trang mẫu `/admin/_kit`: **không được đưa lên máy chủ hay kiosk thật**.

Thêm `?scenario=<tên>` vào URL trang để ép trạng thái, ví dụ `/admin/products?scenario=empty`:

| Tên | Tác dụng |
| --- | --- |
| `empty` | Danh sách rỗng |
| `slow` | Mọi phản hồi chậm 3 giây |
| `error500`, `network` | Lỗi hệ thống, mất mạng |
| `401`, `403` | Hết phiên, không có quyền |
| `expire` | Phiên hiện tại hết hạn một lần: mọi lời gọi trả 401, chuyển về đăng nhập; đăng nhập lại thì quay về đúng trang cũ và chạy bình thường |
| `400`, `409` | Lỗi khi ghi (POST/PUT/PATCH), trang vẫn tải được để gửi biểu mẫu |
| `pending` | Kiosk: mã QR không tự được thanh toán |
| `missing` | Trả 404 như backend chưa có endpoint; dùng kèm giới hạn, ví dụ `?scenario=missing:telemetry` |

Kịch bản giữ nguyên khi chuyển trang cho tới khi đóng tab hoặc mở `?scenario=none`. Có thể giới hạn theo nhóm hoặc đường dẫn: `?scenario=403:orders,payments`, `?scenario=409:/inventory/load`; khi có giới hạn thì `400`/`409` áp dụng cho cả GET. Khi kịch bản được mang từ trang trước, đăng nhập vẫn hoạt động để quay lại được.

## Các màn hình

| Đường dẫn | Nội dung |
| --- | --- |
| `/` | Giới thiệu hệ thống, đăng nhập quản lý và liên hệ hợp tác đặt máy |
| `/login` | Đăng nhập bằng email và mật khẩu; quay lại URL đang xem sau khi đăng nhập |
| `/admin/machines`, `/admin/machines/:id` | Máy, cấu hình, ngăn chứa, tóm tắt tồn kho, khóa kiosk (ADMIN) |
| `/admin/products` | Sản phẩm, SKU, giá, trạng thái |
| `/admin/batches` | Lô hàng (tạo và xem) |
| `/admin/inventory`, `/admin/inventory/history` | Sơ đồ ngăn theo máy (hộp đáy, hộp đang giữ, hộp chặn ngăn), danh sách hộp, nạp/rút hộp, lịch sử |
| `/admin/orders`, `/admin/orders/:id` | Đơn hàng (chỉ xem) |
| `/admin/payments`, `/admin/payments/:id` | Thanh toán và danh sách "Cần xử lý" (ADMIN, chỉ xem) |
| `/admin/alerts`, `/admin/alerts/:id` | Cảnh báo của máy: lọc, xác nhận, đóng (ghi người và thời điểm); chuông trên thanh trên cùng cập nhật mỗi 30 giây (API nháp, chờ BE 3.6) |
| `/admin/refunds` | Hoàn tiền (chỉ ADMIN): lọc nhanh "Cần hoàn tiền" (đơn nhả hàng thất bại, thanh toán muộn hoặc trùng) và "Đã hoàn tiền" (`?view=refunded`); sau khi chuyển khoản trả khách, nhập mã giao dịch để ghi nhận, mỗi khoản chỉ một lần (API thật BE #72) |
| `/admin/customer-reports` | Phản ánh của khách: danh sách, chi tiết (ảnh, liên hệ, đơn, phiếu sự cố), nhận xử lý / giải quyết / từ chối (ADMIN); STAFF chỉ thấy phản ánh thuộc phiếu được giao |
| `/admin/webhook-logs`, `/admin/webhook-logs/:id` | Log webhook thanh toán (ADMIN, chỉ xem) |
| `/admin/users` | Tài khoản nhân viên (ADMIN) |
| `/buy` | Màn hình kiosk: chọn sản phẩm và thanh toán VietQR. Lần đầu (hoặc khi khóa bị thu hồi) hiện màn "Cài đặt máy" để kỹ thuật viên nhập mã ghép một lần (backend #78); mở lại màn này bằng cách nhấn giữ logo 5 giây, chạm logo 5 lần hoặc Ctrl+Alt+K |
| `/report/{reportToken}` | Báo sự cố công khai cho khách (không cần tài khoản, ưu tiên điện thoại), mở từ QR của máy (link do máy chủ cấp, `?order=` sau khi nhả lỗi). Loại sự cố quyết định trường bắt buộc, tối đa 3 ảnh JPG/PNG; mã QR sai hoặc đã đổi thì trang hướng dẫn quét lại (`/report`, `/bao-su-co` không có token cũng vậy) |

Các đường dẫn `/admin/*` yêu cầu đăng nhập; chưa đăng nhập hoặc token hết hạn (`401`) sẽ chuyển tới `/login`. Menu và nút thao tác ẩn theo vai trò, nhưng backend mới là nơi kiểm tra quyền. Bảng quyền và quy ước chi tiết: [web quản trị tích hợp backend](docs/admin-implementation.md).

## Luồng mua hàng tại kiosk

1. Khởi động: `GET /kiosk/me` kiểm tra khóa kiosk; khóa thiếu hoặc bị thu hồi → màn hình "Máy chưa được cấu hình".
2. `GET /kiosk/catalog`: `acceptingOrders = false` → "Máy tạm ngừng phục vụ". Danh mục làm mới mỗi 45 giây khi rảnh, sau mỗi đơn kết thúc và sau lỗi `409`.
3. Khách chạm sản phẩm → `POST /kiosk/orders` với **chỉ** `{ productId }` (1 đơn = 1 hộp). Không tự gửi lại khi lỗi/timeout vì đơn có thể đã giữ hàng; giữ chỗ tự hết hạn ở backend.
4. Kiosk tự gọi `POST /kiosk/orders/{id}/payments`, vẽ QR từ chuỗi `qrCode` (VietQR) ngay trên máy và hiển thị số tiền do server trả về.
5. Polling `GET /kiosk/orders/{id}` mỗi 2,5 giây (lỗi mạng: lùi dần tới 10 giây, hiện "Đang kết nối lại"). Chỉ kết quả polling quyết định màn hình; kiosk không bao giờ tự đánh dấu đã thanh toán.
6. `PAID` → "Đã xác nhận thanh toán", tự về danh mục sau 12 giây. `CANCELLED` → "Đơn hàng đã hủy/hết hạn". QR `FAILED`/`EXPIRED` khi đơn còn hạn → nút "Tạo mã QR mới". `502` từ cổng thanh toán → nút "Thử lại".
7. Nút "Hủy và chọn lại" hoặc không chạm màn hình trong `VITE_KIOSK_PAYMENT_IDLE_SECONDS` (mặc định 120 giây) → `POST /kiosk/orders/{id}/cancel`. Nếu hủy trả `409` (khách vừa trả kịp), kiosk hiển thị màn hình đã thanh toán.

Bộ đếm dùng `min(currentPayment.expiresAt, order.expiresAt)` và hiệu chỉnh lệch đồng hồ bằng `timestamp` của phản hồi. Hết giờ vẫn tiếp tục polling vì backend mới là nơi quyết định hết hạn.

### Cách hiển thị danh sách

- Giao diện nằm gọn trong một màn hình, không cuộn dọc.
- Mỗi trang tối đa **2 sản phẩm**; tự chuyển trang sau **30 giây**; vuốt trái/phải, nút trước/sau hoặc phím mũi tên.
- Chỉ hiển thị sản phẩm backend cho là bán được ngay. `availableQuantity` chỉ để tham khảo ("Còn ít"), không giữ hàng.

### Thử với backend local (MOCK)

Đặt `PAYMENT_PROVIDER=MOCK` và `PAYMENT_MOCK_WEBHOOK_SECRET` ở backend. Mã `MOCK-QR|…` không thanh toán được bằng app ngân hàng; giả lập thanh toán bằng webhook MOCK đã ký hoặc `python scripts/payment_test_data.py mock-pay` (xem [payment webhook](../../docs/payment-webhook.md)). Chi tiết: [luồng kiosk và thanh toán](docs/purchase-flow.md).

## Chức năng quản trị và nhân viên

- **ADMIN:** toàn quyền quản lý người dùng, sản phẩm, máy, ngăn, khóa kiosk; xem thanh toán và log webhook; ghi nhận hoàn tiền.
- **STAFF:** chỉ xem sản phẩm, máy, ngăn; tạo/xem lô hàng; nạp/gỡ hộp và xem tồn kho; xem đơn hàng.
- Danh sách phân trang, sắp xếp, lọc phía server; bộ lọc nằm trong URL.
- Khóa API kiosk chỉ hiện một lần khi cấp; web không lưu lại.
- Dữ liệu thanh toán/đơn hàng chỉ đọc: không có thao tác đánh dấu đã thanh toán, hủy hay sửa đơn. Thao tác duy nhất là ADMIN ghi nhận hoàn tiền (mã giao dịch chuyển khoản) cho đơn nhả hàng thất bại, thanh toán muộn hoặc trùng ở `/admin/refunds`; STAFF không thấy màn này.

## Cấu hình môi trường

Từ `apps/web`, tạo file cấu hình local nếu chưa có:

```powershell
Copy-Item .env.example .env.local
```

| Biến | Mục đích |
| --- | --- |
| `VITE_API_BASE_URL` | Địa chỉ backend (không kèm `/api/v1`). Để trống để gọi cùng origin |
| `DEV_API_PROXY_TARGET` | Chỉ cho `npm run dev`: Vite proxy `/api` tới backend, mặc định `http://localhost:8080` |
| `VITE_KIOSK_API_KEY` | Chỉ là khóa dự phòng cho dev (`npm run dev`), dùng khi tablet chưa ghép; không bao giờ được đọc trong bản build production. Kiosk thật ghép bằng mã một lần, khóa lưu trong localStorage của tablet |
| `VITE_KIOSK_PAYMENT_IDLE_SECONDS` | Số giây không chạm màn hình thanh toán trước khi tự hủy đơn (mặc định 120) |
| `VITE_API_MOCK` | `all` hoặc danh sách nhóm API dùng mock; để trống thì gọi API thật. Xem mục mock ở trên |
| `VITE_PARTNERSHIP_EMAIL` | Email liên hệ hợp tác công khai |
| `VITE_PARTNERSHIP_PHONE` | Số điện thoại liên hệ hợp tác công khai |

Khởi động lại Vite sau khi thay đổi cấu hình. Các biến `VITE_*` được đưa vào mã phía trình duyệt; không đặt secret trong các biến này. Backend chưa bật CORS nên khi phát triển hãy để `VITE_API_BASE_URL` trống và dùng proxy.

Không có tài khoản demo: dùng tài khoản ADMIN do backend tạo (xem [Initial Admin Bootstrap](../../docs/initial-admin-bootstrap.md)). Chi tiết phiên, token và xử lý lỗi: [kết nối đăng nhập và API](docs/auth-integration.md). Nếu chưa cấu hình email/số điện thoại, landing page hiển thị thông tin đang cập nhật.

## Dữ liệu mẫu và lưu trữ

| Phần | Nơi lưu | Khóa |
| --- | --- | --- |
| Phiên quản trị | `sessionStorage` (mất khi đóng tab) | `fruit-vending-session-v1` |

- Khu quản trị không lưu dữ liệu nghiệp vụ trong trình duyệt; mọi dữ liệu lấy từ API.
- Token truy cập không có refresh token; hết hạn thì đăng nhập lại.
- Kiosk không lưu đơn hàng hay khóa API vào storage; khởi động lại giữa chừng thì giữ chỗ tự hết hạn ở backend.

## Lệnh phát triển

Chạy các lệnh trong `apps/web`:

| Lệnh | Tác dụng |
| --- | --- |
| `npm run dev` | Khởi chạy máy chủ phát triển Vite (proxy `/api`) |
| `npm run build` | Kiểm tra TypeScript, tạo bản build trong `dist/` và kiểm tra `dist/` không chứa mock (dừng nếu đặt `VITE_API_MOCK`) |
| `npm run preview` | Xem bản build local sau khi build |
| `npm run lint` | Kiểm tra mã nguồn với Oxlint |
| `npm test` | Chạy kiểm thử API client, phiên, phân quyền, định dạng và kiosk |
| `npm run dev:mock` | Khởi chạy web với API giả, không cần backend |
| `npm run gen:api` | Sinh lại `src/api/schema.d.ts` từ `../../api-contract/api.yaml` |
| `npm run gen:api:drafts` | Sinh `src/api/drafts/*.d.ts` từ `../../api-contract/drafts/*.yaml` |

| `npm run test:ux` | Bộ test UX/UI tự động (Playwright + axe) trên mock, xuất ảnh chụp và báo cáo |

Chạy `npm run gen:api` mỗi khi contract thay đổi và commit file kết quả. Các tương tác vuốt, bố cục responsive và tự chuyển trang của kiosk cần kiểm tra thêm trên trình duyệt.

### Test UX/UI tự động (Playwright)

```powershell
npm run test:ux
```

Một lệnh chạy toàn bộ luồng mẫu trong `e2e/`, không cần backend: Playwright tự khởi động `vite --mode mock` ở cổng `5199` (dùng lại nếu đã có server ở cổng đó; đổi bằng `PW_PORT`).

- Trình duyệt: Microsoft Edge có sẵn trên máy (`channel: 'msedge'`), không cần `npx playwright install`. Trên CI hoặc máy không có Edge: `npx playwright install chromium` rồi đặt `PW_CHANNEL=chromium`. Số worker mặc định 3 (`PW_WORKERS`).
- Luồng: đăng nhập ADMIN/STAFF bằng bàn phím, sai mật khẩu, bỏ trống; STAFF không thấy mục ADMIN và gặp 403 khi gõ URL ADMIN; `?scenario=expire` về đăng nhập rồi quay lại đúng trang; Đơn hàng lọc/sắp xếp/phân trang trên URL, trạng thái rỗng, 403, lỗi 500.
- Ảnh và axe: đăng nhập, Đơn hàng, `/admin/_kit`, trang 403 ở 1440/768/390px × sáng/tối; kiosk `/buy` (danh mục và màn QR) ở 1280×800 nền sáng. Mỗi kích thước kiểm không cuộn ngang. axe chạy với tag `wcag2a`, `wcag2aa`, `wcag21a`, `wcag21aa`: vi phạm critical/serious làm test FAIL, moderate/minor chỉ ghi báo cáo. Vi phạm đã biết (ngoài phạm vi, có lý do) khai báo trong `e2e/axe-known.ts`, không tắt rule toàn cục.
- Kết quả trong `e2e-report/` (không commit): `ux-summary.md` và `ux-summary.json` (ảnh theo màn × kích thước × giao diện, cuộn ngang, vi phạm axe theo mức), `screenshots/`, báo cáo HTML `html/index.html` (`npx playwright show-report e2e-report/html`).
- Chạy một phần: `npm run test:ux -- e2e/orders.spec.ts` hoặc `npm run test:ux -- --project=kiosk`. Bật trace khi cần gỡ lỗi: `npx playwright test --trace on`.

## Cấu trúc thư mục

```text
apps/web/
├── src/
│   ├── api/                # client, phiên JWT, hàm theo endpoint, schema.d.ts (sinh từ contract)
│   ├── kiosk/              # API kiosk (X-Kiosk-Key) và quy tắc trạng thái đơn/QR
│   ├── lib/                # định dạng tiền/giờ, router History API
│   ├── admin/              # khung quản trị, ma trận quyền, thành phần dùng chung, pages/
│   ├── assets/             # Ảnh và minh họa
│   ├── components/         # Thành phần dùng chung
│   ├── features/
│   │   ├── auth/           # Đăng nhập
│   │   ├── landing/        # Xử lý thông tin liên hệ
│   ├── pages/              # Landing, đăng nhập, kiosk
│   ├── App.tsx
│   ├── routing.ts
│   ├── main.tsx
│   └── index.css
├── tests/                  # Kiểm thử tự động (Node test runner)
├── e2e/                    # Test UX/UI Playwright + axe (npm run test:ux)
├── docs/                   # Thiết kế, nghiệp vụ và tích hợp
├── public/                 # Tài nguyên tĩnh
├── .env.example            # Mẫu biến môi trường
└── vite.config.ts          # Cấu hình Vite và proxy dev
```

## Build và triển khai

```powershell
npm run build
npm run preview
```

Triển khai nội dung `dist/` lên hosting tĩnh. Hosting cần rewrite các đường dẫn ứng dụng như `/buy`, `/login`, `/admin/*` và `/staff` về `index.html` để truy cập trực tiếp hoặc tải lại không gặp lỗi 404. `npm run preview` chỉ dùng kiểm tra bản build local.

Hosting cũng cần phục vụ API cùng origin (reverse proxy) hoặc backend phải bật CORS. Một bản build dùng chung cho mọi kiosk: khóa máy không nằm trong bundle mà được cấp khi ghép bằng mã (backend #78) và lưu trong localStorage của tablet; `check-dist` chặn bản build có giá trị `VITE_KIOSK_API_KEY`. Trước khi vận hành thật còn cần luồng nhả hàng (Serial/USB tới ESP32).

## Tài liệu liên quan

- [Thiết kế giao diện](DESIGN.md)
- [Kết nối đăng nhập và API](docs/auth-integration.md)
- [Landing page và liên hệ](docs/landing-page.md)
- [Web quản trị tích hợp backend](docs/admin-implementation.md)
- [Hợp đồng API](../../api-contract/api.yaml)
- [Luồng kiosk và thanh toán](docs/purchase-flow.md)
- [Ảnh giao diện và bản thiết kế](docs/design/)
