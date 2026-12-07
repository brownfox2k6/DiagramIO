# ADR-0009: Tích hợp hạ tầng Redis, cổng Cache thuần Java và Readiness Probe có điều kiện

- **Trạng thái:** Proposed
- **Ngày:** 2026-12-06
- **Người đề xuất / Track:** Track 2 — Cache & Scale
- **QAS / ASR liên quan:** `QAS-PERF-03`, `QAS-AVAIL-01`, `QAS-DEPLOY-01`, `ASR-03`
- **Ticket liên quan:** [#12](https://github.com/brownfox2k6/DiagramIO/issues/12)

---

## 1. Bối cảnh & Vấn đề (Context & Problem Statement)

Ở Phase 1 và Baseline `C0`, hệ thống chỉ có container ứng dụng và PostgreSQL (`docker-compose.yml`), chưa có kho trạng thái dùng chung ngoài bộ nhớ JVM. Để phục vụ Track 2 & Track 3 (`#13` Cache-Aside đọc sơ đồ, `#14` Cache phân giải `X-Share-Token`, `#19` Redis Rate Limiting) khi mở rộng ngang nhiều bản sao `app` sau API Gateway (`#18`), hệ thống cần tích hợp Redis làm bộ nhớ đệm phân tán.

Tuy nhiên, việc đưa Redis vào hệ thống phải bảo toàn hai ràng buộc cốt lõi:
1. **Ranh giới 3 tầng (`ArchitectureTest`):** Tầng `domain` chỉ được dùng Java thuần, tuyệt đối không phụ thuộc `org.springframework.data.redis.*`, `io.lettuce.*`, `io.micrometer.*` hay `io.github.resilience4j.*`.
2. **Tái hiện Baseline `C0` và độ sẵn sàng:** Khi toàn bộ cờ Redis (`readCache`, `shareTokenCache`, `rateLimiting`) đều tắt (`false`), ứng dụng phải khởi động và phục vụ bình thường chỉ với PostgreSQL ngay cả khi không có máy chủ Redis nào đang chạy (`/actuator/health/readiness` vẫn `200 UP`). Ngược lại, khi cờ Redis bật nhưng Redis mất kết nối, cache phải fail-fast để fallback về PostgreSQL thay vì treo request, đồng thời `readiness` phải báo `503 DOWN` để Nginx rút node khỏi pool lưu lượng nếu cần (`liveness` vẫn `200 UP`).

## 2. Bằng chứng & QAS / ASR liên quan (Evidence & Related QAS / ASR)

- **QAS-PERF-03 / ASR-03:** Đọc lặp sơ đồ nóng và phân giải `X-Share-Token` trên Redis dùng chung để giảm tải DB; yêu cầu đo kiểm tỷ lệ hit/miss/eviction/error trên `/actuator/prometheus`.
- **QAS-AVAIL-01 / QAS-DEPLOY-01:** Cần `readiness` probe chính xác cho container orchestrator/Gateway và cơ chế fail-fast timeout (~150 ms) khi Redis sự cố.
- **Thực chứng kiểm thử tự động (`RedisCacheIntegrationTest`, `RedisUnavailableFallbackE2eTest`, `ObservabilityE2eTest`):**
  - Với `readCache=false, shareTokenCache=false, rateLimiting=false` và không có Redis server: `ObservabilityE2eTest` xác nhận toàn bộ probe (`/actuator/health`, `/actuator/health/liveness`, `/actuator/health/readiness`) trả `200 UP`.
  - Với `readCache=true, shareTokenCache=true` và Redis `7-alpine`: `DiagramCache` và `ShareTokenCache` thực hiện đầy đủ `put`/`get`/`evict`/hết hạn TTL, ghi nhận `diagramio_cache_requests_total{cache,result=hit|miss}` và `diagramio_cache_evictions_total{cache}` trên `/actuator/prometheus`, và `readiness` trả `200 UP`.
  - Khi Redis không thể kết nối (`port=1`, `timeout=150ms`): `get`/`put`/`evict` trả về ngay lập tức (`Optional.empty()`, không ném ngoại lệ), ghi nhận `result="error"` trên `/actuator/prometheus`, `/actuator/health/readiness` trả `503 DOWN` (không lộ chi tiết) và `/actuator/health/liveness` giữ `200 UP`.

## 3. Phương án được chọn (Decision Outcome / Chosen Option)

Áp dụng chiến thuật **Encapsulate & Use an Intermediary** (Modifiability) và **Ping/Echo** (Availability):

1. **Hạ tầng & cấu hình (`pom.xml`, `docker-compose.yml`, `.env.example`, `application.yml`):**
   - Thêm `spring-boot-starter-data-redis` (Lettuce client).
   - Thêm service `redis:7-alpine` vào `docker-compose.yml` với `healthcheck: ["CMD", "redis-cli", "ping"]`, `--maxmemory 128mb --maxmemory-policy allkeys-lru --save "" --appendonly no` (tối ưu cho cache thuần túy không ghi đĩa) trên mạng `diagramio`.
   - Cấu hình `spring.data.redis.host`, `port`, `timeout: ${REDIS_TIMEOUT:150ms}`.
2. **Cổng thuần Java ở `domain` (`com.diagramio.domain.cache` & `FeatureFlags.usesRedis()`):**
   - Định nghĩa `DiagramCache` và `ShareTokenCache` chỉ sử dụng kiểu domain (`Diagram`, `DiagramShare`, `UUID`, `Duration`, `Optional`).
   - Mở rộng `ArchitectureTest` để cấm thêm `io.lettuce..` và `io.github.resilience4j..` trong `..domain..`.
3. **Adapter, No-op Fallback, Metrics & Conditional Readiness (`infrastructure.cache`, `config.CacheConfig`):**
   - `RedisDiagramCache` và `RedisShareTokenCache` dùng `StringRedisTemplate` + `ObjectMapper` của Spring Boot, bắt toàn bộ ngoại lệ để fail-fast về `Optional.empty()` và ghi nhận qua `CacheMetrics` (`diagramio.cache.requests` tag `cache`, `result=hit|miss|error`; `diagramio.cache.evictions` tag `cache`).
   - `NoOpDiagramCache` và `NoOpShareTokenCache` được `CacheConfig` nạp khi cờ tương ứng tắt (`C0`).
   - Tắt `management.health.redis.enabled: false` (indicator mặc định của Spring Boot) và đăng ký `RedisReadinessHealthIndicator` (`@Bean("redisReadiness")`) vào `management.endpoint.health.group.readiness.include: readinessState, db, redisReadiness`: chỉ gọi `PING` tới Redis khi `FeatureFlags.usesRedis()` là `true`.

## 4. Các phương án đã cân nhắc nhưng loại (Considered & Rejected Alternatives)

### Phương án A: Dùng `@Cacheable` / `RedisCacheManager` của Spring trực tiếp trong `domain`
- **Mô tả ngắn:** Gắn annotation `@Cacheable` / `@CacheEvict` trực tiếp lên `DiagramService` và `ShareService`.
- **Lý do loại:** Đưa annotation Spring Framework vào `domain` (vi phạm ràng buộc Java thuần của `ArchitectureTest`), khó kiểm soát fail-fast khi Redis treo, và không tách được logic nghiệp vụ (như xóa cache *after-commit* ở `#13`/`#14`) khỏi cơ chế cache.

### Phương án B: Giữ `RedisHealthIndicator` mặc định của Spring Boot trong `/actuator/health/readiness`
- **Mô tả ngắn:** Không viết `RedisReadinessHealthIndicator` riêng mà để Spring Boot Actuator tự kiểm tra Redis bất kể Feature Flags.
- **Lý do loại:** Khi chạy mốc baseline `C0` hoặc test Phase 1 không có Redis server, `RedisHealthIndicator` mặc định sẽ đánh dấu `/actuator/health` và `/actuator/health/readiness` là `DOWN` (`503`), làm hỏng tính chất ablation độc lập của `C0` và khiến các E2E test không bật Redis bị lỗi.

### Phương án C: Giữ command timeout mặc định (60s) của Spring Data Redis
- **Mô tả ngắn:** Dùng cấu hình timeout mặc định thay vì giới hạn ngắn `150ms`.
- **Lý do loại:** Nếu Redis gặp sự cố mạng hoặc treo gói tin, timeout 60s sẽ làm nghẽn thread pool của Tomcat và khiến độ trễ API vượt xa SLA `QAS-AVAIL-01`, thay vì fallback nhanh về PostgreSQL.

## 5. Hệ quả & Đánh đổi (Consequences & Trade-offs)

### Tích cực (Benefits)
- Hoàn thiện nền tảng Redis dùng chung cho `#13`, `#14` và `#19` mà không làm thay đổi hành vi hay phụ thuộc hạ tầng của `C0`.
- Tầng `domain` giữ nguyên 100% Java thuần, dễ unit test với mock/no-op và được `ArchitectureTest` bảo vệ tự động.
- Metrics `diagramio.cache.*` và probe `readiness` có điều kiện sẵn sàng cho giám sát Prometheus và kiểm thử failover.

### Tiêu cực & Đánh đổi (Costs, Risks & Mitigations)
- **Đánh đổi:** Đặt timeout ngắn (`150ms`) ưu tiên fallback nhanh về PostgreSQL khi Redis treo (`QAS-AVAIL-01`), đánh đổi bằng khả năng phát sinh cache miss/error giả nếu mạng giữa `app` và `redis` có jitter cao bất thường. Ngoài ra, Redis chạy ở chế độ `--save "" --appendonly no` với `allkeys-lru` nên dữ liệu cache sẽ mất khi Redis restart.
- **Biện pháp giảm thiểu:** Trong `docker-compose.yml`, `app` và `redis` nằm cùng mạng bridge nội bộ trên cùng host nên RTT thường < 1 ms; biến `REDIS_TIMEOUT` có thể điều chỉnh qua môi trường mà không cần build lại; dữ liệu gốc vẫn nằm bền vững trên PostgreSQL (Redis chỉ là cache/trạng thái ngắn hạn).

## 6. Cách kiểm chứng & Tiêu chí nghiệm thu (Verification & Compliance)

- **Kiểm thử tự động:**
  - `ArchitectureTest`: xác nhận `..domain..` không import `org.springframework..`, `io.lettuce..`, `io.micrometer..`, `io.github.resilience4j..`.
  - `FeatureFlagsTest`: xác nhận `usesRedis()` cho mọi tổ hợp cờ.
  - `RedisCacheIntegrationTest` (Testcontainers PostgreSQL + `redis:7-alpine`): xác nhận `put`/`get`/`evict`/TTL và metrics `hit`/`miss`/`evictions` trên `/actuator/prometheus`, cùng `readiness` `200 UP`.
  - `RedisUnavailableFallbackE2eTest` (không có Redis): xác nhận `readiness` `503 DOWN`, `liveness` `200 UP`, thao tác cache fail-fast không ném lỗi và ghi nhận `result="error"`.
  - `ObservabilityE2eTest` và toàn bộ E2E Phase 1: xác nhận khởi động xanh không cần Redis khi tất cả cờ tắt (`C0`).
- **Hạ tầng:** `docker compose config --quiet` xác nhận cấu hình service `redis` hợp lệ.
