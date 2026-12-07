# ADR-0019 — Thu hồi chuỗi phiên khi refresh token bị dùng lại

- **Trạng thái:** Proposed
- **Ngày:** 2026-12-08
- **Người đề xuất / Track:** Nhóm DiagramIO trong issue #21 / Track 3 — Security
- **QAS / ASR liên quan:** `QAS-SEC-02`, `ASR-04`
- **Ticket:** [#21](https://github.com/brownfox2k6/DiagramIO/issues/21)

## 1. Bối cảnh và vấn đề

Khi một refresh token đã xoay vòng bị gửi lại, việc chỉ từ chối token cũ vẫn để token kế nhiệm tiếp tục hoạt động. Các yêu cầu refresh đồng thời cũng phải có tối đa một lần xoay thành công cho mỗi token.

## 2. Bằng chứng và mục tiêu

Schema V3 đánh dấu từng refresh token đã thu hồi bằng cột `revoked`. Thiếu liên kết giữa các lần xoay khiến ứng dụng không thể thu hồi đúng phiên khi phát hiện token cũ bị dùng lại. Mục tiêu của QAS-SEC-02 và ASR-04 là vô hiệu hóa phiên tương ứng ngay khi phát hiện.

## 3. Quyết định

Áp dụng Token Family Revocation cùng chiến thuật SEI **Detect Intrusion** và **Revoke Access**. Mỗi lần đăng nhập cấp một mã phiên là ID của refresh token đầu tiên. Token kế nhiệm kế thừa mã phiên. Flyway V6 gán mã phiên riêng cho mỗi dòng dữ liệu cũ và tạo chỉ mục `family_id`. Các lần xoay sau migration sẽ kế thừa mã đã gán.

- **Domain** phân biệt token không tồn tại, hết hạn và đã thu hồi. Yêu cầu dùng lại token đã thu hồi thu hồi toàn bộ phiên. Domain trả kết quả từ chối khỏi transaction trước khi ném ngoại lệ để lệnh cập nhật được commit. Đăng xuất cũng thu hồi toàn phiên tương ứng sau khi kiểm tra quyền sở hữu.
- **Infrastructure** khóa dòng gốc của phiên bằng `SELECT … FOR UPDATE`, sau đó đọc lại token bằng câu lệnh mới ở mức cô lập PostgreSQL mặc định `READ COMMITTED`. Xoay token và thu hồi cùng phiên vì vậy chạy tuần tự trong PostgreSQL, kể cả trên các replica khác nhau. Cập nhật điều kiện chỉ cho phép một lần chuyển token sang trạng thái đã thu hồi. Cập nhật này và việc lưu token kế nhiệm thành công hoặc rollback cùng nhau.
- **API** dùng phản hồi `401` chung cho refresh token bị từ chối và `204` cho đăng xuất. **Config** dùng transaction runner hiện có.

## 4. Phương án đã cân nhắc

- **Chỉ cập nhật có điều kiện trên token hiện tại.** Cách này chống hai yêu cầu xoay cùng một token nhưng không tuần tự hóa thu hồi phiên với yêu cầu xoay một token khác trong cùng phiên.
- **Thu hồi mọi phiên của tài khoản.** Cách này bao phủ mọi token của tài khoản nhưng làm đăng xuất cả những thiết bị dùng phiên độc lập. Mã phiên cho phép giới hạn phạm vi thu hồi đúng chuỗi.

## 5. Hệ quả

Khi hai yêu cầu refresh dùng chung một token, một yêu cầu có thể nhận cặp token trước khi yêu cầu kia phát hiện token cũ và thu hồi phiên. Client cần tuần tự hóa refresh và đăng nhập lại khi nhận `401`. Access JWT đã cấp tiếp tục có hiệu lực đến lúc hết hạn.

Giữ dòng gốc và các token đã thu hồi trong thời gian cần phát hiện dùng lại. Token lưu từ trước V6 bắt đầu ở các phiên độc lập vì schema cũ thiếu quan hệ giữa các lần xoay. Khi triển khai V6, cập nhật các replica cùng đợt vì bản app cũ chèn token thiếu cột bắt buộc `family_id`.

## 6. Kiểm chứng

Kiểm thử Flyway trên dữ liệu V5 và khởi động ứng dụng với Hibernate validate. Token còn hiệu lực trên dữ liệu cũ phải xoay được sau migration.

Tiêu chí QAS-SEC-02 là mọi lần gửi lại token đã thu hồi trong kiểm thử đều trả `401` và 100% token còn lại của phiên đó mất khả năng refresh. Với hai yêu cầu refresh dùng chung một token, đúng một yêu cầu trả `200` và yêu cầu còn lại trả `401`. Kiểm tra thêm việc thu hồi đồng thời với một lần xoay mới, đăng xuất đúng phiên và refresh thành công trên phiên độc lập.
