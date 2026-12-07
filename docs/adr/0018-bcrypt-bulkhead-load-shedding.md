# ADR-0018 — Giới hạn số phép BCrypt đồng thời và từ chối khi quá tải

- **Trạng thái:** Proposed
- **Ngày:** 2026-12-08
- **Track:** Track 3 — Security
- **QAS / ASR liên quan:** `QAS-SEC-01`, `ASR-04`
- **Ticket:** [#20](https://github.com/brownfox2k6/DiagramIO/issues/20)

## 1. Bối cảnh và vấn đề

Đăng nhập, đăng ký và đổi mật khẩu gọi BCrypt trên HTTP worker. Khi nhiều yêu cầu đến cùng lúc, các phép băm cạnh tranh CPU với API sơ đồ. Giới hạn tần suất ở ADR-0017 kiểm soát lưu lượng tại đầu vào. Ứng dụng vẫn cần một giới hạn công việc BCrypt trên mỗi replica khi lưu lượng từ nhiều nguồn cộng dồn.

## 2. Bằng chứng và mục tiêu

Issue #20 mô tả BCrypt strength 10 dùng khoảng 70–100 ms CPU mỗi phép trong môi trường 4 vCPU, và p95 của API sơ đồ tăng trong kịch bản S4. Mục tiêu là duy trì khả năng đọc và ghi sơ đồ khi lưu lượng xác thực vượt công suất BCrypt, đồng thời giữ nguyên strength 10.

## 3. Quyết định

Áp dụng mẫu Bulkhead và Load Shedding cùng chiến thuật SEI Manage Event Arrival. Mỗi yêu cầu chỉ chờ permit trong thời gian hữu hạn để worker HTTP sớm xử lý được yêu cầu tiếp theo.

- **Infrastructure** dùng một semaphore công bằng chung cho `hash` và `matches` trên mỗi replica, luôn trả permit trong `finally`. Counter `diagramio.bcrypt.shedded` đếm lượt bị từ chối và gauge `diagramio.bcrypt.active` đo số phép BCrypt đang giữ permit.
- **Config** chỉ lắp decorator khi bật `FeatureFlags.bcryptBulkhead()`. `BCRYPT_MAX_CONCURRENT` mặc định là 3, `BCRYPT_MAX_WAIT_MS` mặc định là 200 và chỉ giới hạn thời gian chờ permit. Tắt cờ dùng BCrypt trực tiếp theo baseline C0.
- **Domain** giữ nguyên port `PasswordHasher`. Khi bật cờ, đăng nhập với email lạ xác minh một hash giả strength 10 trên cùng bulkhead để kết quả lúc quá tải giống đăng nhập sai mật khẩu.
- **API** ánh xạ tải quá mức thành `503`, `Retry-After: 1` và `ErrorResponse` chuẩn.

## 4. Phương án đã cân nhắc

- **Hạ BCrypt strength.** Giảm thời gian mỗi phép băm và giảm chi phí đoán mật khẩu nếu dữ liệu hash bị lộ. Giữ strength 10 để bảo toàn chi phí bảo vệ mật khẩu.
- **Thread pool riêng cho BCrypt.** Pool hữu hạn có thể kiểm soát cạnh tranh CPU và áp dụng Bound Queue Sizes, nhưng cần chọn kích thước hàng đợi, cách hủy và xử lý timeout. Với API đồng bộ, chờ kết quả từ pool vẫn giữ HTTP worker. Semaphore kiểm soát trực tiếp số phép đang chạy và giới hạn thời gian chờ.

## 5. Hệ quả

Khi một replica bão hòa, một số yêu cầu xác thực hợp lệ có thể nhận `503` và thử lại. Mỗi yêu cầu xếp hàng vẫn giữ HTTP worker cho tới khi lấy được permit hoặc hết thời gian chờ. Đăng nhập với email lạ cũng tiêu tốn một phép xác minh khi có permit. Giới hạn tần suất phân tán có thể giảm lượt yêu cầu đi đến BCrypt.

Điều chỉnh số permit theo CPU cấp cho từng replica và tổng số replica dùng chung host. Ví dụ hai replica với mặc định 3 permit cho mỗi replica có thể chạy 6 phép cùng lúc. Với host 4 vCPU dùng chung, có thể bắt đầu với 1 permit mỗi replica và đo S4 để điều chỉnh.

## 6. Kiểm chứng

Kiểm tra giới hạn và thời gian từ chối với các lời gọi `matches` đồng thời, kiểm tra đọc và ghi sơ đồ trong lúc xác thực bão hòa, và kiểm tra mã HTTP, header, JSON cùng số liệu Prometheus. Dùng `AuthE2eTest`, `UserE2eTest` và `ArchitectureTest` để kiểm tra hồi quy. Đo p95 trên tải S4 khi chạy benchmark với cấu hình triển khai thực tế.
