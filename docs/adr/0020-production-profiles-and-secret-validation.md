# ADR-0020 — Spring Profiles và kiểm tra bí mật khi khởi động production

- **Trạng thái:** Proposed
- **Ngày:** 2026-12-08
- **Người đề xuất / Track:** Nhóm DiagramIO trong issue #23 / Track 3 — Security
- **QAS / ASR liên quan:** `QAS-SEC-02`, `ASR-04`
- **Ticket:** [#23](https://github.com/brownfox2k6/DiagramIO/issues/23)

## 1. Bối cảnh và vấn đề

Giá trị mẫu cho JWT và PostgreSQL giúp chạy local nhanh. Nếu áp dụng cùng giá trị khi triển khai, ứng dụng có thể khởi động với bí mật đã công khai.

## 2. Bằng chứng và mục tiêu

Trước thay đổi, cấu hình chung và Compose đều có giá trị dự phòng công khai. Để đáp ứng QAS-SEC-02 và ASR-04, cấu hình production cần bắt buộc có bí mật đạt yêu cầu và phải dừng trước khi ứng dụng phục vụ yêu cầu nếu cấu hình sai.

## 3. Quyết định

Áp dụng chiến thuật SEI **Self-test** tại tầng **config**. `application-dev.yml` cung cấp mặc định khi không có profile `prod`. `application-prod.yml` nhận khóa JWT và thông tin đăng nhập PostgreSQL từ môi trường. `StartupSecretValidator` dùng callback `ApplicationContextInitializer` của Spring. Framework gọi callback sau khi nạp cấu hình và trước khi khởi tạo bean, giữ logic kiểm tra ở tầng cấu hình.

Production từ chối khóa JWT thiếu, rỗng, ngắn hơn 32 byte UTF-8 hoặc trùng giá trị mẫu. Tài khoản PostgreSQL phải được khai báo và mật khẩu phải khác rỗng, khác giá trị mẫu. Các giá trị tài khoản và mật khẩu đặt riêng cho HikariCP cũng được kiểm tra khi có mặt. Lỗi chỉ nêu tên biến và điều kiện vi phạm. Compose production đặt profile `prod` và dừng ngay khi biến bắt buộc thiếu hoặc rỗng.

## 4. Phương án đã cân nhắc

- **Chỉ dùng Compose interpolation.** Compose phát hiện biến thiếu, còn ứng dụng chạy trực tiếp hoặc chạy ở môi trường khác cũng cần kiểm tra giá trị mẫu và độ dài.
- **Kiểm tra trong ApplicationRunner.** Runner dùng cấu hình đã nạp nhưng chạy sau khi bean được khởi tạo. Kiểm tra ở initializer báo lỗi về bí mật trước khi kết nối CSDL hoặc khởi động web server.

## 5. Hệ quả

Người vận hành cần cấu hình tài khoản, mật khẩu và khóa JWT trước khi khởi động production. Kiểm tra 32 byte là ngưỡng tối thiểu, vì vậy khóa production cần được tạo ngẫu nhiên. Các profile local và test tiếp tục dùng giá trị phát triển. Việc chuyển sang production trên volume PostgreSQL hiện có cần dùng thông tin tài khoản đã được thiết lập trên volume.

## 6. Kiểm chứng

Context production phải từ chối mọi ca thiếu, rỗng, dùng mẫu hoặc JWT dưới 32 byte. Kiểm tra thông báo khởi động chỉ nêu lỗi, kể cả khi giá trị chứa placeholder không phân giải được. Context hợp lệ phải nạp được khóa 32 byte UTF-8, và Compose thiếu biến bắt buộc phải trả mã lỗi. Chạy toàn bộ Maven suite để kiểm tra hồi quy local và Testcontainers.
