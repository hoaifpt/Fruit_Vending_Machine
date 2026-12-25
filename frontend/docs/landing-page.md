# Landing page

Trang công khai `/` dùng mẫu A đã duyệt, gồm hero minh họa trái cây/máy, quy trình mua hàng, giải pháp, hợp tác, liên hệ và hỏi đáp. Trang đăng nhập ở `/login`; URL không tồn tại có màn hình 404.

## Chạy và triển khai

- `npm run dev`: xem local.
- `npm run build`, `npm run lint`, `npm test`: kiểm tra.
- Hosting khi triển khai phải rewrite các đường dẫn ứng dụng về `index.html` để `/login` hoạt động khi mở trực tiếp/tải lại. Chưa triển khai hosting trong tác vụ này.

## Liên hệ hợp tác

- Số điện thoại và tên người nhận: `PARTNERSHIP_CONTACT` trong `src/features/landing/contact.ts`.
- `VITE_PARTNERSHIP_EMAIL` (`.env.local`, tùy chọn): email nhận liên hệ, để trống thì không hiện.

Số điện thoại mở ứng dụng gọi điện, email mở bản nháp trong ứng dụng email của khách. Trang không tự gửi thông tin.

Khởi động lại Vite hoặc build lại sau khi đổi biến môi trường. Các giá trị này là thông tin công khai, không chứa secret.

## Tài nguyên và thiết kế

Ảnh `landing-hero.webp` và `partnership-space.webp` tạo bằng imagegen theo mẫu A, lần lượt khoảng 150 KB và 141 KB. Đây là minh họa ý tưởng; không chứng thực máy đã lắp đặt hoặc địa điểm đang vận hành. Prompt: máy concept cùng đu đủ/dưa hấu/cam/kiwi trên nền trắng; không gian sinh hoạt chung sáng thoáng với bàn ghế, cây xanh.

Tiêu đề và thân dùng Be Vietnam Pro tự host (`@fontsource/be-vietnam-pro`, nạp trong `src/styles/app.css`), tiêu đề độ đậm 800.

Màu OKLCH và giao diện login được giữ riêng. Các mục tiêu đề/CTA/ảnh chính bám hướng A; phần giải pháp, hỏi đáp và trạng thái liên hệ bổ sung theo kế hoạch đã duyệt. Hỗ trợ reduced motion; menu có Escape, nhấp bên ngoài và tự đóng khi chuyển sang desktop; hỏi đáp dùng details/summary native.

## Triển khai trên Tailwind (FE 9.3)

`src/pages/LandingPage.tsx` dùng utility Tailwind v4, `Button` (`src/components/ui`, render dạng liên kết) và icon lucide; nội dung và thứ tự mục giữ nguyên hướng A. Màu lấy từ token OKLCH trong `src/index.css` (`--ink`, `--muted`, `--brand`, `--surface`, `--identity`) cùng hai token riêng khai báo ở gốc trang (`--landing-line`, `--landing-dark`). Trang luôn nền sáng (`color-scheme: light`), không đổi theo theme tối của khu quản trị. `@font-face` Source Serif 4 và cuộn mượt nằm trong `src/index.css` (FE 9.4 đã gỡ `LandingPage.css`). Kiểm tra: `e2e/landing.spec.ts` (axe, ảnh 1440/768/390, bàn phím); Lighthouse bản build: hiệu năng 92 (mobile) / 100 (desktop), truy cập 100.
