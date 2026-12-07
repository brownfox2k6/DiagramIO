# ADR-0013: Giới hạn mật khẩu BCrypt theo byte UTF-8

- **Trạng thái:** Proposed
- **Ngày:** 2026-12-07
- **Người đề xuất / Track:** Track 3 — Security, Resiliency & Guardrails
- **QAS / ASR liên quan:** `QAS-SEC-02`, `ASR-04`
- **Ticket liên quan:** `#25`

---

## 1. Bối cảnh & Vấn đề (Context & Problem Statement)

DiagramIO dùng `BCryptPasswordEncoder` của Spring Security 6.4.5 với Spring Boot 3.4.5. Trước cải tiến, `@Size(max = 72)` trên mật khẩu đăng ký và mật khẩu mới đếm đơn vị mã UTF-16. Chẳng hạn, chuỗi gồm 24 lần `ệ` và một ký tự ASCII có 25 đơn vị UTF-16 và 73 byte UTF-8, nên vẫn qua constraint cũ.

Trong phiên bản đã kiểm tra, `encode` ném `IllegalArgumentException` khi đầu vào vượt 72 byte. Handler tổng quát chuyển exception thành HTTP 500 ở luồng đăng ký và băm mật khẩu mới. `matches` đi qua nhánh so khớp có thể tiếp tục xử lý đầu vào vượt trần byte. Vì vậy, login và kiểm tra mật khẩu hiện tại cũng cần validation chủ động.

## 2. Bằng chứng & QAS / ASR liên quan (Evidence & Related QAS / ASR)

`QAS-SEC-02` mô tả phòng thủ chiều sâu, với yêu cầu mật khẩu vượt 72 byte UTF-8 nhận 400 hoặc 401 và không gây 500. `ASR-04` đặt mục tiêu phòng vệ trước bão hòa CPU và tấn công phiên, trong đó có chặn đầu vào độc hại sớm. Issue `#25` áp dụng chiến thuật **Validate Input** của thuộc tính chất lượng **Security**, với **Defense in Depth** tại biên HTTP và điểm vào domain service. [Yêu cầu và chiến thuật Phase 2](../phase2/README.md)

## 3. Phương án được chọn (Decision Outcome / Chosen Option)

Từ chối mật khẩu vượt **72 byte UTF-8** ở API và domain, giữ nguyên BCrypt. API phụ thuộc domain theo một chiều.

- **API** dùng `MaxUtf8Bytes` và `MaxUtf8BytesValidator` cho bốn trường trong `RegisterRequest`, `LoginRequest` và `ChangePasswordRequest`. Validator tái sử dụng `PasswordPolicy`. `GlobalExceptionHandler` hiện có trả `ErrorResponse` với thông báo theo tên trường. Cả ba endpoint dùng HTTP 400 cho lỗi vượt trần, kể cả login. Sai thông tin đăng nhập sau validation vẫn trả 401. PATCH tiếp tục yêu cầu xác thực tài khoản.
- **Domain** dùng `PasswordPolicy` Java thuần làm nguồn chung cho ngưỡng và phép đo UTF-8. `AuthService` và `UserService` từ chối bằng `InvalidInputException` trước tra cứu, so khớp, băm, ghi dữ liệu hoặc cấp token. Hai service bao phủ các caller production của `PasswordHasher` đã rà soát.
- **Infrastructure** giữ nguyên `BCryptPasswordHasher`, cấu hình encoder và định dạng hash lưu trữ.

## 4. Các phương án đã cân nhắc nhưng loại (Considered & Rejected Alternatives)

| Phương án | Đánh giá |
|---|---|
| A. Giữ `@Size(max = 72)` | Dễ áp dụng nhưng đếm UTF-16, nên chuỗi Unicode 73 byte trong regression test vẫn qua. |
| B. Kiểm tra UTF-8 ở API và domain | **Được chọn.** API phát hiện lỗi theo trường, domain bảo vệ lời gọi trực tiếp, cả hai dùng chung một phép đo. |
| C. Chỉ kiểm tra ở adapter | Bảo vệ encoder nhưng phát hiện muộn, sau khi luồng có thể đã truy vấn hoặc xử lý nghiệp vụ. Cần thêm cơ chế chuyển lỗi sang response theo trường. |
| D. Cắt xuống 72 byte | Làm đổi đầu vào và có thể khiến các mật khẩu khác nhau được xử lý giống nhau. |
| E. Tiền băm trước BCrypt | Có thể phù hợp với thiết kế riêng. Thay đổi đầu vào của BCrypt đòi hỏi versioning hoặc chiến lược tương thích hash cũ, ngoài phạm vi issue. |
| F. Chuyển sang Argon2 | Cần đánh giá cấu hình, tài nguyên và lộ trình chuyển đổi hash. Phạm vi hiện tại chỉ cần kiểm tra đầu vào. |

## 5. Hệ quả & Đánh đổi (Consequences & Trade-offs)

### Tích cực (Benefits)

- Hai đường dẫn HTTP 500 đã tái hiện chuyển thành 400. Ba endpoint dùng cùng giới hạn và domain có thể tự bảo vệ khi được gọi trực tiếp.
- Quy tắc dùng chung dễ kiểm thử và bảo trì. BCrypt, cấu hình encoder và hash lưu trữ được giữ nguyên, nên thay đổi này không cần migration.

### Tiêu cực & Đánh đổi (Costs, Risks & Mitigations)

- Một mật khẩu Unicode có thể chạm trần byte với ít ký tự hiển thị hơn ASCII. OpenAPI và README công bố rõ đơn vị byte. Kiểm tra ở hai tầng thêm một lượt đo byte tại domain cho request hợp lệ. Chi phí này chưa được benchmark.
- Tài khoản lịch sử có thể bị ảnh hưởng nếu luồng hoặc encoder cũ từng chấp nhận mật khẩu dài hơn 72 byte. BCrypt hash không cho biết độ dài đầu vào gốc. Hash mẫu Phase 1 vẫn xác thực được và E2E bao phủ mật khẩu trong giới hạn. Phạm vi ảnh hưởng tới toàn bộ tài khoản lịch sử chưa được xác minh.

## 6. Cách kiểm chứng & Tiêu chí nghiệm thu (Verification & Compliance)

| Bốn ca HTTP với mật khẩu 73 byte | RED | GREEN |
|---|---|---|
| Đăng ký | 500 | 400, lỗi giới hạn byte của `password` |
| Đăng nhập | 401 | 400, lỗi giới hạn byte của `password` |
| Đổi `newPassword` | 500 | 400, lỗi giới hạn byte của `newPassword` |
| Đổi `currentPassword` | 400, mật khẩu hiện tại sai | 400, lỗi giới hạn byte của `currentPassword` |

- **Unit và MockMvc.** 29 ca domain mới, gồm 17 ca vượt trần chuyển từ RED sang GREEN và 12 ca đúng biên. Validator kiểm tra 72/73 byte với ASCII, tiếng Việt và emoji. Các test xác nhận đường từ chối không gọi service hoặc dependency tương ứng, thông báo an toàn và mật khẩu hợp lệ được chuyển nguyên vẹn.
- **E2E và tương thích.** BCrypt thật và PostgreSQL Testcontainers xác nhận vòng đời 72 byte của cả ba nhóm, lần lượt 201, 200, 204, 401 với mật khẩu cũ và 200 với mật khẩu mới. Các ca vượt trần xác nhận không cắt ngắn, không tạo tài khoản và giữ mật khẩu cũ sau PATCH bị từ chối. Test hash mẫu Phase 1 và `ArchitectureTest` (4/4) đều pass.
- **Kết quả bước 7.** 206 test liên quan pass, 0 failures, 0 errors, 0 skipped. Kết quả thuộc phạm vi kiểm thử Issue `#25`. [Hợp đồng OpenAPI](../openapi.yaml)
