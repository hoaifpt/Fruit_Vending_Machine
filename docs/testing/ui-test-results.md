# Kết quả test giao diện trên staging

Ghi chép khi chạy thật, dùng để điền file Test Report sau này. Ca chưa chạy ghi "Chưa chạy", không ghi "Đạt".

- Web: https://vending-machine-fe.vercel.app (repo frontend, `main` 364b47a, 24/12/2026)
- Backend: `dev` 2dda676 (deploy 25/12/2026)
- Trình duyệt: trình duyệt có sẵn trong ứng dụng Claude (Chromium), cửa sổ 875 x 889
- Người thao tác: Claude, dưới sự giám sát của nhóm

## Vòng 1 – 25/12/2026

### Trang công khai

| Mã | Ca kiểm thử | Thao tác | Kết quả thực tế | Kết quả |
|---|---|---|---|---|
| PUB-01 | Trang giới thiệu mở được | Mở `/` | Hiện tiêu đề, nút Hợp tác đặt máy, Mua trái cây, Đăng nhập quản lý | Đạt |
| PUB-02 | Địa chỉ không tồn tại | Mở `/trang-khong-co` | Hiện "404 – Trang này không tồn tại." và link về trang giới thiệu | Đạt |
| AUTH-01 | Đăng nhập khi để trống | Bấm Đăng nhập, không nhập gì | "Vui lòng nhập email.", "Vui lòng nhập mật khẩu."; không gửi request | Đạt |
| AUTH-02 | Email sai định dạng | Nhập `khong-phai-email`, bấm Đăng nhập | "Email chưa đúng định dạng. Kiểm tra lại, ví dụ ten@congty.vn."; không gửi request | Đạt |
| AUTH-03 | Chưa đăng nhập mà mở trang quản trị | Mở `/admin/users` | Chuyển về `/login?next=/admin/users` | Đạt |
| AUTH-04 | Quên mật khẩu khi để trống email | Bấm Gửi liên kết đặt lại | "Nhập email của tài khoản." | Đạt |
| REP-01 | Mã QR phản ánh không đúng | Mở `/report/token-khong-ton-tai` | "Mã QR không còn dùng được", hướng dẫn quét lại mã trên máy | Đạt |
| KIO-01 | Kiosk chưa ghép | Mở `/buy` | Hiện màn hình Cài đặt máy, yêu cầu mã ghép, báo khách máy chưa bán được | Đạt |
| KIO-02 | Ghép kiosk khi để trống mã | Bấm Ghép máy | "Mã ghép gồm 8 ký tự, dạng XXXX-XXXX. Kiểm tra lại mã trên trang quản trị." | Đạt |

### Đăng nhập và phân quyền (Admin)

| Mã | Ca kiểm thử | Thao tác | Kết quả thực tế | Kết quả |
|---|---|---|---|---|
| AUTH-05 | Admin đăng nhập đúng | Người dùng tự đăng nhập | Vào `/admin/overview`, đủ menu của Admin; nhật ký có Đăng nhập và phiên cũ bị hủy | Đạt |
| AUTH-06 | Màn hình phân quyền đã bỏ | Mở `/admin/roles` | "Không tìm thấy màn hình" | Đạt |

### Tổng quan, báo cáo

| Mã | Ca kiểm thử | Thao tác | Kết quả thực tế | Kết quả |
|---|---|---|---|---|
| OVR-01 | Số liệu tổng quan khớp nhau | Mở Tổng quan | 7 ngày 52.000 ₫, 13 đơn = 20.000 + 24.000 + 8.000 trên đồ thị | Đạt |
| RPT-01 | Báo cáo 7 ngày | Mở Báo cáo doanh thu | 52.000 ₫, 13 đơn, trung bình 4.000 ₫; theo sản phẩm 36.000 + 16.000 ₫ | Đạt |
| RPT-02 | Báo cáo một ngày | Lọc 25/12/2026 | 8.000 ₫, 2 đơn, khớp Tổng quan | Đạt |
| ORD-01 | Lọc đơn nhả hàng thất bại | Lọc trạng thái | 6 đơn, đều Nhả hàng thất bại, khớp 6 khoản chờ hoàn | Đạt |
| ORD-02 | Chi tiết đơn | Mở đơn mới nhất | Có dòng thời gian, thanh toán, hộp, ngăn, sản phẩm | Đạt |
| REF-01 | Danh sách cần hoàn tiền | Mở Hoàn tiền | 6 khoản, có tài khoản nhận tiền; chưa thử ghi nhận hoàn tiền | Đạt |
| PAY-01 | Danh sách thanh toán và webhook | Mở hai màn hình | Có mã giao dịch, trạng thái xác thực | Đạt |

### Sản phẩm, lô hàng

| Mã | Ca kiểm thử | Thao tác | Kết quả thực tế | Kết quả |
|---|---|---|---|---|
| PRD-01 | Thêm sản phẩm khi để trống | Bấm Thêm sản phẩm | Báo thiếu tên và giá | Đạt |
| PRD-02 | Giá bằng 0 | Nhập 0 | "Giá phải lớn hơn 0 ₫." | Đạt |
| PRD-03 | Giá có chữ | Nhập `35abc` | "Giá chưa đúng định dạng..." | Đạt |
| PRD-04 | Thêm sản phẩm hợp lệ | TEST-R5 Dua hau, 35.000 | Tạo `SP-261225-J5R2`, Đang bán, tự sinh SKU | Đạt |
| PRD-05 | Sửa giá | 36000 | Danh sách hiện 36.000 ₫ | Đạt |
| PRD-06 | Tìm sản phẩm | `test-r5`; từ không có | Ra đúng 1 dòng; "Không có sản phẩm nào khớp bộ lọc" | Đạt |
| BAT-01 | Tạo lô khi để trống | Bấm Tạo lô | Báo đủ 4 trường thiếu | Đạt |
| BAT-02 | Hạn dùng trước ngày sản xuất, số lượng 0 | 24/12 so với 25/12; 0 | Báo lỗi đúng ở cả hai ô | Đạt |
| BAT-03 | Tạo lô hợp lệ | 10 hộp, hạn 30/12/2026 | Tạo `LO-261225-JEXQ`, còn nạp được 10 hộp | Đạt |

### Máy, ngăn, tồn kho

| Mã | Ca kiểm thử | Thao tác | Kết quả thực tế | Kết quả |
|---|---|---|---|---|
| MAC-01 | Đăng ký máy với dữ liệu sai | 27 ngăn, sức chứa 0, nhiệt độ tối thiểu 9 > tối đa 8 | Báo lỗi đúng từng ô | Đạt |
| MAC-02 | Đăng ký máy 4 ngăn, không nhập mã | TEST-R5 May thu, sức chứa 6 | Tạo `FV-261225-9PUR`, ngăn A đến D; máy Ngừng hoạt động | Đạt |
| MAC-03 | Ngăn máy chưa hỗ trợ | Xem ngăn C, D; thử bật C | C, D Ngừng hoạt động; nút bị khóa, có lý do | Đạt |
| MAC-04 | Bật bán máy chưa có khóa kiosk | Bấm Bật bán | Cảnh báo còn thiếu khóa kiosk, vẫn cho bật | Đạt |
| MAC-05 | Sửa sức chứa ngăn | 0, rồi 8 | 0 bị báo lỗi; 8 được lưu | Đạt |
| MAC-06 | Lịch sử lệnh của máy thật | Mở thẻ Bảo trì của NVH-001 | Có trạng thái, thời gian, người gửi, lý do thất bại | Đạt |
| INV-01 | Sơ đồ ngăn | NVH-001 và máy test | Đúng số hộp, hộp đáy, ngưỡng sắp hết | Đạt |
| INV-02 | Máy chưa kết nối không nạp hàng | Xem máy test | "Máy chưa từng kết nối nên chưa nạp hàng được." | Đạt |
| INV-03 | Lịch sử kho bằng tiếng Việt | Mở Lịch sử | Cột lý do hiện mã `CLOSE_LOWER DISPENSE_FAILED`, `NO_BOWL_DETECTED` | Lỗi (UI-01) |

### Phiếu công việc, lịch bảo trì, cảnh báo

| Mã | Ca kiểm thử | Thao tác | Kết quả thực tế | Kết quả |
|---|---|---|---|---|
| WO-01 | Tạo phiếu khi để trống | Bấm Tạo phiếu | "Vui lòng kiểm tra các trường được đánh dấu." | Đạt |
| WO-02 | Tạo phiếu bảo trì | Máy test | `WO-20261225-GMHS`, Chưa phân công | Đạt |
| WO-03 | Admin tự nhận việc | Phân công cho chính mình | Đã nhận việc ngay | Đạt |
| WO-04 | Check-in cần ảnh | Chưa có ảnh, rồi thêm ảnh | Nút bị khóa khi chưa có ảnh; có ảnh thì check-in được, máy sang Bảo trì | Đạt |
| WO-05 | Check-out cần kết quả và ảnh | Chưa nhập, rồi nhập đủ | Nút bị khóa; đủ thì Hoàn tất, máy tự về Hoạt động | Đạt |
| WO-06 | Hồ sơ làm việc | Mở chi tiết phiếu | Đủ mốc thời gian, ảnh check-in và check-out, ghi chú | Đạt |
| PLN-01 | Tạo lịch khi để trống | Bấm Tạo lịch | Báo thiếu máy, tên, người nhận | Đạt |
| PLN-02 | Tạo lịch hàng tuần | Máy test, người nhận Admin | Đến hạn 01/01/2027, tạo phiếu trước 1 ngày | Đạt |
| PLN-03 | Tạo phiếu ngay từ lịch, tắt lịch | Bấm Tạo phiếu ngay; bấm Tắt lịch | Tạo `WO-20261225-6E75`, giao cho người nhận mặc định; lịch chuyển Đã tắt | Đạt |
| WO-07 | Hủy phiếu cần lý do | Để trống, rồi nhập lý do | Để trống bị báo lỗi; có lý do thì phiếu Đã hủy | Đạt |
| WO-08 | Admin giao phiếu cho nhân viên | Tìm theo email, chọn Đặng Đình Bắc, bấm Phân công | `WO-20261225-KRXS` chuyển Chờ nhận việc, đúng người phụ trách. Ghi chú: phím Enter không chọn được người ở lần này (các lần trước chọn được), phải bấm chuột | Đạt |
| ALR-01 | Cảnh báo ngăn sắp hết của máy test | Bật máy rồi xem Cảnh báo | 2 cảnh báo cho ngăn A, B; lọc theo máy đúng | Đạt |
| ALR-02 | Xác nhận và đóng cảnh báo | Cảnh báo ngăn A của máy test | Hiện người và giờ tiếp nhận; đóng được kèm ghi chú | Đạt |
| ALR-03 | Sự cố vẫn còn thì tạo cảnh báo mới | Chờ sau khi đóng cảnh báo ngăn A (ngăn vẫn trống) | Cảnh báo mới xuất hiện trong khoảng 1 phút, danh sách tự cập nhật | Đạt |
| NOT-01 | Thông báo tới ngay | Để trang mở khi có cảnh báo mới | Chuông tăng từ 14 lên 16, không tải lại trang | Đạt |
| USR-01 | Tạo tài khoản khi để trống | Bấm Tạo tài khoản | Báo thiếu họ tên, email, mật khẩu | Đạt |
| USR-02 | Không tự khóa Admin cuối cùng | Xem danh sách tài khoản | Có giải thích không khóa được | Đạt |
| AUD-01 | Nhật ký thao tác | Mở sau các ca trên | Có sản phẩm, lô, phiếu; không có đăng ký máy, bật máy, sửa ngăn | Lỗi (UI-02) |

### Nạp hàng và điều khiển ngăn (NVH-002, máy ảo firmware 0.5.0-sim)

| Mã | Ca kiểm thử | Thao tác | Kết quả thực tế | Kết quả |
|---|---|---|---|---|
| RST-01 | Nạp quá sức chứa khi lập kế hoạch | 5 hộp cho ngăn 4 chỗ | "Dòng 1: Tối đa 4 hộp (sức chứa của ngăn)." | Đạt |
| RST-02 | Tạo phiếu nạp hàng | 4 hộp vào ngăn A, tự nhận | `WO-20261225-31Y1`, hệ thống tự chọn lô `LO-261225-JEXQ` | Đạt |
| RST-03 | Chưa nhận việc thì không check-in được | Mở màn nạp hàng | Yêu cầu bấm Nhận việc trước | Đạt |
| GAT-01 | Mở, đóng ngăn trên | Bấm lần lượt | Trạng thái cổng đổi đúng; nút khóa 1,8 giây mỗi lệnh | Đạt |
| GAT-02 | Mở, đóng ngăn dưới | Bấm lần lượt | Trạng thái cổng đổi đúng; nút khóa 1,7 giây mỗi lệnh | Đạt |
| GAT-03 | Mở, đóng tất cả | Bấm lần lượt | Cả hai cổng mở rồi đóng; nút khóa 2,3 giây mỗi lệnh | Đạt |
| RST-04 | Nhập số hộp quá chỗ trống | 5 hộp | "Ngăn A chỉ còn 4 hộp chỗ trống: nhập tối đa 4." | Đạt |
| RST-05 | Nhập đúng, đối chiếu, check-out | 4 hộp, có ảnh | Kế hoạch 4, đã nạp 4, khớp; phiếu Hoàn tất | Đạt |
| RST-06 | Sau check-out máy bán lại, tồn kho đúng | Xem sơ đồ ngăn | NVH-002 về Hoạt động, ngăn A 4/4 hộp, bán được 4 | Đạt |

### Kiosk (NVH-002)

| Mã | Ca kiểm thử | Thao tác | Kết quả thực tế | Kết quả |
|---|---|---|---|---|
| KIO-03 | Mã ghép sai | `0000-0000` | "Mã không đúng hoặc đã hết hạn. Tạo mã mới trên trang quản trị." | Đạt |
| KIO-04 | Tạo mã ghép cho máy đã có khóa | Bấm Tạo mã ghép | Cảnh báo khóa cũ bị thu hồi; mã hết hạn sau 10 phút | Đạt |
| KIO-05 | Ghép kiosk, gõ mã chữ thường không gạch | Nhập mã đúng | "Đã ghép với máy NVH-002"; màn quản trị báo ngay, khóa cũ bị thu hồi | Đạt |
| KIO-06 | Danh mục của kiosk | Vào danh mục | Hiện TEST-R5 Dua hau, 4.000 ₫, Còn hàng | Đạt |
| KIO-07 | Tạo đơn, hiện mã QR | Chạm để mua | `ORD-20261225-0GKQRDXV`, đếm ngược 5 phút, số tiền 4.000 ₫ | Đạt |
| KIO-08 | Tải lại trang khi đang chờ thanh toán | Tải lại `/buy` | Vẫn đơn cũ, thời gian đếm tiếp | Đạt |
| KIO-09 | Giữ hộp cho đơn | Xem sơ đồ ngăn khi đơn đang chờ | Hộp đáy Đang giữ, tự cập nhật | Đạt |
| KIO-10 | Hủy đơn trên kiosk | Hủy đơn và chọn lại, xác nhận | Đơn Đã hủy, "Bạn chưa bị trừ tiền", hộp trả lại, bán được 4 | Đạt |
| INV-04 | Nhãn "Sắp hết" khi có đơn đang giữ hộp đáy | Ngăn A còn 3 hộp bán được, ngưỡng 2 | Hiện "Sắp hết: còn 3 hộp bán được, ngưỡng 2." | Lỗi (UI-03) |

### Thanh toán và nhả hàng (NVH-002)

| Mã | Ca kiểm thử | Thao tác | Kết quả thực tế | Kết quả |
|---|---|---|---|---|
| PAY-02 | Thanh toán VietQR thật | Người dùng quét mã, trả 4.000 ₫ cho `ORD-20261225-TA94X2HW` | Kiosk tự chuyển sang "Đã nhận thanh toán", không cần thao tác | Đạt |
| DSP-01 | Nhả hàng sau khi thanh toán | Chờ máy ảo NVH-002 | Khoảng 1 giây sau hiện "Mời bạn lấy trái cây"; đơn Hoàn tất, đã nhả 1/1 hộp | Đạt |
| DSP-02 | Tồn kho sau khi bán | Xem sơ đồ ngăn | Ngăn A từ 4 còn 3 hộp, không còn hộp đang giữ | Đạt |
| RPT-03 | Doanh thu sau khi bán | Xem doanh thu máy và Tổng quan | NVH-002: 4.000 ₫, 1 đơn; hôm nay 8.000 lên 12.000 ₫; 7 ngày 52.000 lên 56.000 ₫, 14 đơn | Đạt |
| REP-02 | QR báo sự cố của đơn | Bấm "Có vấn đề với đơn hàng?" | Hiện QR riêng của đơn, đúng máy và mã đơn | Đạt |
| REP-03 | Form phản ánh của đơn điền sẵn thông tin | Mở đường dẫn trong QR | Đúng máy, mã đơn, món, 4.000 ₫, giờ mua; dùng được 7 ngày | Đạt |
| REP-04 | Gửi phản ánh khi để trống | Bấm Gửi báo cáo | Báo thiếu loại sự cố, chi tiết, họ tên, điện thoại, 3 ô ngân hàng, ô đồng ý; không gửi request | Đạt |
| REP-05 | Gửi phản ánh hợp lệ | Người dùng tự điền, loại Trái cây hư, có 1 ảnh | "Đã gửi báo cáo", mã `RPT-20261225-86XE` | Đạt |
| REP-06 | Mỗi đơn chỉ gửi một phản ánh | Mở lại đường dẫn của đơn | "Đơn này đã được phản ánh", không hiện form | Đạt |
| REP-07 | Danh sách phản ánh che thông tin liên hệ | Admin mở danh sách | Họ tên, điện thoại, email đều bị che một phần | Đạt |
| REP-08 | Chi tiết phản ánh | Admin mở phản ánh | Có đối chiếu đơn "Máy báo đã giao", lô của hộp, ảnh, tài khoản nhận hoàn, 4 nút xử lý | Đạt |
| REP-09 | Phản ánh tự tạo phiếu sự cố | Mở phiếu của NVH-002 | `WO-20261225-KRXS`, có sẵn việc "Rút hộp hỏng" ở ngăn A, hạn 24 giờ | Đạt |
| REP-10 | Giải quyết phản ánh | Bấm Giải quyết, giữ lựa chọn mặc định "Đã khắc phục" | Phản ánh Đã giải quyết, ghi người và giờ xử lý; hộp thoại có cảnh báo không hoàn tác được | Đạt |
| INV-05 | Tồn kho sau khi bán 1, bỏ 1 hộp | Xem sơ đồ ngăn NVH-002 | Ngăn A 2/4 hộp, báo Sắp hết đúng ngưỡng 2 | Đạt |

### Nhân viên (Staff)

| Mã | Ca kiểm thử | Thao tác | Kết quả thực tế | Kết quả |
|---|---|---|---|---|
| STF-01 | Menu của nhân viên | Đăng nhập Staff Đặng Đình Bắc | 8 mục, không có đơn hàng, thanh toán, hoàn tiền, doanh thu, tài khoản, nhật ký | Đạt |
| STF-02 | Mở thẳng trang chỉ dành cho Admin | `/admin/users`, `/admin/refunds`, `/admin/reports/revenue` | Cả ba "Không có quyền truy cập"; trang tài khoản không gửi request | Đạt |
| STF-03 | Sản phẩm, máy chỉ xem | Mở hai danh sách | Không có nút thêm, sửa, ngừng bán, đăng ký máy | Đạt |
| STF-04 | Tồn kho chỉ ở máy có phiếu của mình | Chọn NVH-001, không có phiếu đang mở | "Máy này không có phiếu công việc đang mở của bạn nên không xem được tồn kho." | Đạt |
| STF-05 | Phiếu của người khác | Mở phiếu của Admin bằng đường dẫn | "Không tìm thấy phiếu"; danh sách cũng không có | Đạt |
| STF-06 | Nhận việc | Mở phiếu được giao, bấm Nhận việc | Đã nhận việc; Staff không có nút phân công, hủy, sửa phiếu | Đạt |
| STF-07 | Check-in phiếu sự cố có việc theo ngăn | Có ảnh, ô "Chuyển máy sang Bảo trì" không tick | Check-in được, máy vẫn sang Bảo trì dù không tick | Lỗi (UI-04) |
| STF-08 | Mở tất cả, đóng tất cả ngăn A | Bấm lần lượt | Trạng thái cổng đúng; nút khóa 2,3 giây mỗi lệnh | Đạt |
| STF-09 | Nhập số hộp hỏng nhiều hơn số hộp có | 9 hộp | "Ngăn chỉ có 3 hộp." | Đạt |
| STF-10 | Rút 1 hộp hỏng, check-out | Nhập 1, kết quả, ảnh | Việc Đã xong, phiếu Hoàn tất, máy về Hoạt động | Đạt |
| STF-11 | Kiosk theo trạng thái máy | Quan sát kiosk khi check-in và check-out | "Máy đang bảo trì", rồi tự bán lại | Đạt |
| STF-12 | Thẻ Ngăn của máy khi không còn phiếu | Mở máy NVH-002 sau check-out | "Không tải được tồn kho"; ngăn B trống mà ghi "Ngăn có hộp và đang bán được" | Lỗi (UI-05) |

## Phát hiện

| Mã | Mức độ | Mô tả | Nơi sửa |
|---|---|---|---|
| UI-01 | Nhẹ | Lịch sử kho hiện mã kỹ thuật tiếng Anh ở cột lý do | Frontend hoặc backend |
| UI-02 | Vừa | Nhật ký thao tác không ghi đăng ký/sửa/đổi trạng thái máy, thêm/sửa ngăn, tạo/sửa/khóa tài khoản (đã đối chiếu code: không có hành động tương ứng) | Backend |
| UI-03 | Nhẹ | Khi hộp đáy đang giữ cho một đơn, ngăn bị báo "Sắp hết" dù số hộp còn lại lớn hơn ngưỡng; hết đơn thì nhãn mất | Backend (`belowThreshold`) |
| UI-04 | Vừa | Check-in phiếu sự cố: ô "Chuyển máy sang Bảo trì" không có tác dụng. Web không gửi gì khi ô không được tick (`src/api/resources.ts` dòng 315), backend hiểu là có dừng máy | Frontend: luôn gửi `stopMachine` true/false |
| UI-05 | Nhẹ | Staff không còn phiếu mở: thẻ Ngăn của máy báo "Không tải được tồn kho" như lỗi mạng và mô tả sai ngăn trống | Frontend |

## Dữ liệu test đã tạo trên staging

- Sản phẩm `SP-261225-J5R2` (TEST-R5 Dua hau), lô `LO-261225-JEXQ`
- Máy `FV-261225-9PUR` (TEST-R5 May thu), đang Hoạt động, 2 cảnh báo sắp hết hàng
- Phiếu `WO-20261225-GMHS` (Hoàn tất), `WO-20261225-6E75` (Đã hủy), `WO-20261225-31Y1` (nạp hàng NVH-002, Hoàn tất), `WO-20261225-KRXS` (sự cố NVH-002, Hoàn tất, bỏ 1 hộp)
- Phản ánh `RPT-20261225-86XE` (Đã giải quyết)
- Lịch bảo trì "TEST-R5 Ve sinh dinh ky", đã tắt
- Đơn `ORD-20261225-0GKQRDXV` (Đã hủy), `ORD-20261225-TA94X2HW` (Hoàn tất, 4.000 ₫ tiền thật)
- Kiosk NVH-002 đang ghép với trình duyệt test, khóa cũ đã thu hồi
- NVH-002: nạp 4 hộp TEST-R5 Dua hau vào ngăn A, bán 1, bỏ 1, còn 2, máy từ Bảo trì chuyển về Hoạt động sau check-out

## Chưa kiểm thử trên giao diện

- Ghi nhận hoàn tiền: cần một lần chuyển khoản thật, thao tác không hoàn tác được
- Nhả hàng lỗi, hộp kẹt trên giao diện: chưa chạy trong vòng này
- Phần cứng trên máy thật: NVH-002 dùng máy ảo
- Đổi cài đặt chung (giảm giá cận hạn, ngưỡng sắp hết), tạo/khóa tài khoản, đặt lại mật khẩu: chưa chạy để không ảnh hưởng người khác
- Điện thoại và trình duyệt khác
