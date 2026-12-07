# ADR-0017: Giới hạn tần suất phân tán trên Redis cho các endpoint xác thực công khai

- **Trạng thái:** Proposed
- **Ngày:** 2026-12-07
- **Người đề xuất / Track:** Track 3 — Security
- **QAS / ASR liên quan:** `QAS-SEC-01`, `ASR-04`
- **Ticket liên quan:** [#19](https://github.com/brownfox2k6/DiagramIO/issues/19)

---

## 1. Bối cảnh & Vấn đề (Context & Problem Statement)

Ở Baseline Phase 1 (`C0`), ba endpoint xác thực công khai `POST /api/v1/auth/login`, `POST /api/v1/auth/register` và `POST /api/v1/auth/refresh-token` không có cơ chế giới hạn tần suất (Rate Limiting). Một nguồn gửi lặp với cường độ cao có thể vừa dò mật khẩu/spam đăng ký tài khoản, vừa đẩy toàn bộ request đi thẳng tới `AuthService` và `BCryptPasswordHasher`, tiêu tốn toàn bộ tài nguyên CPU của môi trường `4 vCPU` (Kaggle / multi-replica Docker).

Khi mở rộng ngang sau Nginx (`deploy.replicas >= 2`), bộ đếm cục bộ trong JVM mỗi replica sẽ làm ngưỡng thực tế bị nhân đôi theo số bản sao và mất đồng bộ khi Nginx điều phối `least_conn`. Vì vậy hệ thống cần một cơ chế giới hạn tần suất phân tán trên Redis dùng chung, chặn sớm ngay tại Security Filter trước khi chạm Controller/`BCryptPasswordHasher`, nhưng vẫn giữ nguyên hành vi baseline `C0` khi tắt cờ và không biến Redis outage thành lỗi `500 Internal Server Error`.

## 2. Bằng chứng & QAS / ASR liên quan (Evidence & Related QAS / ASR)

- **QAS-SEC-01:** Chống brute-force và spam trên các endpoint xác thực công khai bằng HTTP `429 Too Many Requests`, header `Retry-After` hợp lệ và thân `ErrorResponse` chuẩn; đồng thời bảo toàn luồng nghiệp vụ sơ đồ (`/api/v1/diagrams/**`, `/api/v1/shares/**`, `/api/v1/health`) không bị vạ lây khi một client bị chặn ở đường auth.
- **ASR-04:** Cách ly chi phí CPU của BCrypt và bảo vệ tầng xác thực khi chạy nhiều replica phía sau Nginx API Gateway.

## 3. Phương án được chọn (Decision Outcome / Chosen Option)

Áp dụng chiến thuật SEI **Throttle / Limit Access** với mẫu **Throttling / Distributed Rate Limiting** bọc sau `FeatureFlags.rateLimiting()` (`FEATURE_RATE_LIMITING`, mặc định `false`):

- **Tầng `domain` (thuần Java):** Định nghĩa cổng `AuthRateLimiter.check(String endpoint, String clientIp)` và `RateLimitDecision(allowed, retryAfterSeconds)` trong `com.diagramio.domain.security` — không phụ thuộc Spring, Servlet hay Redis (`ArchitectureTest` xanh).
- **Tầng `config` & `infrastructure`:**
  - `RateLimitProperties` ánh xạ `diagramio.security.rate-limit.auth-capacity` (`RATE_LIMIT_AUTH_CAPACITY`, mặc định `20`) và `window-seconds` (`RATE_LIMIT_WINDOW_SECONDS`, mặc định `60`). `RateLimitConfig` lắp `RedisAuthRateLimiter` khi `FeatureFlags.rateLimiting() == true`, ngược lại lắp `NoOpAuthRateLimiter`.
  - `AuthRateLimitFilter` được đăng ký trong `SecurityConfig` đứng trước `JwtAuthenticationFilter` (tức trước mọi controller và `BCryptPasswordHasher`), chỉ áp dụng với `POST` tới `/api/v1/auth/login`, `/api/v1/auth/register`, `/api/v1/auth/refresh-token`; bỏ qua `/auth/logout`, `/api/v1/diagrams/**`, `/api/v1/shares/**` và `/api/v1/health`.
  - **Khóa & thuật toán nguyên tử:** Dùng Lua script Fixed Window (`INCR` + `PEXPIRE` khi count = 1 + tự phục hồi `PTTL < 0`) trên Redis dùng chung với khóa `diagramio:ratelimit:auth:<endpoint>:<clientIp>`. Địa chỉ IP client đọc từ `HttpServletRequest.getRemoteAddr()` sau khi `ForwardedHeaderFilter` (`server.forward-headers-strategy: framework`) phân giải `X-Forwarded-For` từ Nginx.
  - **Phản hồi từ chối & Fail-Open:** Khi vượt ngưỡng, filter gọi `RateLimitRejectionHandler` tại `SecurityConfig` trả ngay HTTP `429`, header `Retry-After: <seconds>` (`>= 1`) và JSON `ErrorResponse` chuẩn (không gọi tiếp `FilterChain`). Khi Redis lỗi hoặc quá thời gian chờ (`REDIS_TIMEOUT`), ghi log `WARN`, tăng counter `diagramio.ratelimit.errors` (`diagramio_ratelimit_errors_total`) và fail-open cho request đi qua.

## 4. Các phương án đã cân nhắc nhưng loại (Considered & Rejected Alternatives)

### Phương án A: Giới hạn cục bộ trong bộ nhớ JVM mỗi replica (Caffeine / Bucket4j local)
- **Mô tả ngắn:** Lưu bộ đếm hoặc token bucket ngay trên bộ nhớ từng instance `app` thay vì đồng bộ qua Redis.
- **Lý do loại:** Khi chạy `2` bản sao sau Nginx (`least_conn`), mỗi client thực tế được phép gọi gấp `N` lần ngưỡng cấu hình và lưu lượng vượt ngưỡng không được cộng dồn chính xác giữa các container.

### Phương án B: Fail-closed (`429` hoặc `503`) khi Redis tạm gián đoạn
- **Mô tả ngắn:** Từ chối toàn bộ yêu cầu đăng nhập/đăng ký khi không thể giao tiếp với Redis.
- **Lý do loại:** Đặt nặng khả năng khóa tuyệt đối hơn tính sẵn sàng (`Availability`), khiến toàn bộ người dùng hợp lệ không thể đăng nhập/đăng ký mỗi khi Redis tái khởi động hoặc mất mạng cục bộ. Fail-open kết hợp cảnh báo `diagramio.ratelimit.errors` và `redisReadiness` giữ dịch vụ khả dụng cho người dùng thật.

### Phương án C: Khóa theo email/username thay vì IP client hoặc chỉ chặn bằng Nginx `limit_req`
- **Mô tả ngắn:** Dùng định danh tài khoản làm khóa chính hoặc ủy quyền hoàn toàn việc rate limit cho chỉ thị `limit_req` của Nginx.
- **Lý do loại:** Khóa thuần theo email tạo lỗ hổng DoS khóa cứng tài khoản của người dùng hợp lệ từ IP bất kỳ; còn chặn thuần bằng `limit_req` ở Nginx không chia sẻ bộ đếm động theo `FeatureFlags.rateLimiting()` trong ứng dụng khi đo kiểm tăng dần C0 -> Full trên từng cấu hình Docker Compose.

## 5. Hệ quả & Đánh đổi (Consequences & Trade-offs)

### Tích cực (Benefits)
- Request vượt ngưỡng bị cắt ở lớp Security Filter với chi phí `0` chu kỳ BCrypt và `0` truy vấn PostgreSQL.
- Tổng ngưỡng đồng bộ chính xác xuyên suốt nhiều replica qua 1 lệnh Lua nguyên tử trên Redis dùng chung.
- Bảo toàn 100% đường nghiệp vụ sơ đồ, chia sẻ, và baseline `C0` (`rate-limiting=false`).

### Tiêu cực & Đánh đổi (Costs, Risks & Mitigations)
- **Security vs Usability (NAT & Fixed Window):** Nhiều người dùng hợp lệ cùng đi sau một NAT IP dùng chung có thể chia sẻ cùng hạn mức và gặp `429` nếu cấu hình `auth-capacity` quá thấp; cửa sổ cố định (`INCR` + `PEXPIRE`) có thể cho phép burst ngắn gần ranh giới chuyển cửa sổ (gấp tối đa `2x` tại biên giây). Ngược lại, botnet phân tán trên nhiều IP có thể vượt qua giới hạn theo từng IP.
- **Availability vs Security (Fail-open & Edge Trust):** Khi Redis gián đoạn, cơ chế fail-open tạm thời không chặn brute-force trong lúc chờ Redis phục hồi; đồng thời độ tin cậy của `X-Forwarded-For` phụ thuộc vào lớp Nginx Gatekeeper cô lập cổng `app` ở mạng nội bộ (`#18`) và sẽ được bổ sung lớp phòng thủ tải BCrypt Bulkhead ở `#20`.
- **Biện pháp giảm thiểu:** Ngưỡng mặc định `20 req / 60s` cân bằng cho từng endpoint auth (`login`, `register`, `refresh-token`), ngưỡng có thể tinh chỉnh qua biến môi trường (`RATE_LIMIT_AUTH_CAPACITY`, `RATE_LIMIT_WINDOW_SECONDS`), giám sát bằng metrics `diagramio.ratelimit.requests` & `diagramio.ratelimit.errors`, và bật/tắt tức thì qua `FEATURE_RATE_LIMITING`.

## 6. Cách kiểm chứng & Tiêu chí nghiệm thu (Verification & Compliance)

- **Kiểm thử tự động:**
  - Unit & MockMvc tests (`AuthRateLimitFilterTest`, `RedisAuthRateLimiterTest`, `RateLimitConfigTest`, `AuthControllerTest`) kiểm tra lọc đúng 3 endpoint POST auth, bypass các endpoint khác, làm tròn `Retry-After`, trả JSON `ErrorResponse` `429`, không chạm `AuthService`, và fail-open khi Redis lỗi.
  - `ArchitectureTest` xác minh `com.diagramio.domain.security` thuần Java và không phụ thuộc ngược giữa `infrastructure` <-> `api`.
- **Kiểm thử tích hợp Testcontainers (Redis + PostgreSQL):**
  - `AuthRateLimitEnabledE2eTest`: xác minh vượt ngưỡng trả `429` + `Retry-After` cho `/login`, `/register`, `/refresh-token`, tự mở lại sau `window-seconds`, IP bị chặn ở `/login` vẫn gọi bình thường `/api/v1/diagrams`, `/api/v1/shares/{token}`, `/api/v1/health`, IP khác độc lập nhau, và `2` instance `RedisAuthRateLimiter` dùng chung Redis cộng dồn chính xác ngưỡng `3`.
  - `AuthRateLimitDisabledE2eTest`: xác minh khi `rateLimiting=false`, gửi quá `auth-capacity` không trả `429`.
  - `AuthRateLimitRedisUnavailableE2eTest`: xác minh khi Redis không khả dụng, auth vẫn fail-open (0 lỗi `500`), `diagramio_ratelimit_errors_total` tăng trên `/actuator/prometheus`, và readiness báo `503 DOWN`.
