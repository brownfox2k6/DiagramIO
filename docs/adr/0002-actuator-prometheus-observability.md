# ADR-0002: Expose Actuator health probes and Prometheus metrics

- **Trạng thái:** Proposed
- **Ngày:** 2026-11-29
- **Người đề xuất / Track:** Gate M0 — Observability
- **QAS / ASR liên quan:** `QAS-DEPLOY-01`, `QAS-AVAIL-01`
- **Ticket liên quan:** `#4`

---

## 1. Bối cảnh & Vấn đề (Context & Problem Statement)

Phase 1 chỉ có `GET /api/v1/health`, endpoint kiểm tra PostgreSQL nhưng không cung cấp liveness/readiness riêng, HTTP latency histograms, JVM metrics hoặc HikariCP pool metrics. Các lần chạy tải cần những số liệu này để phát hiện tình trạng ứng dụng và tính p95/p99 mà không làm thay đổi hợp đồng API hiện có.

## 2. Bằng chứng & QAS / ASR liên quan (Evidence & Related QAS / ASR)

- Issue #4 xác định các khoảng trống cần đo: độ trễ HTTP theo URI/method/status, HikariCP active/idle/pending/acquire, JVM CPU/memory/GC và health probes.
- Trước thay đổi, `pom.xml` không có Actuator/Prometheus registry; `HealthController` chỉ truy vấn `DatabaseHealth`, còn `SecurityConfig` yêu cầu xác thực cho mọi route không được liệt kê công khai. Expose toàn bộ Actuator có thể làm lộ cấu hình môi trường hoặc cho phép thao tác quản trị.
- Baseline Phase 1 ghi nhận 483 tests xanh trước khi triển khai theo thông tin của nhóm; việc triển khai xác minh thêm metrics bằng integration test qua HTTP thật và PostgreSQL Testcontainers.
- Quyết định này hỗ trợ khả năng quan sát triển khai (`QAS-DEPLOY-01`) và phát hiện lỗi sẵn sàng (`QAS-AVAIL-01`). Chưa chạy benchmark tải Before/After trong phạm vi Issue #4.

## 3. Phương án được chọn (Decision Outcome / Chosen Option)

- Thêm Spring Boot Actuator và Micrometer Prometheus registry; bật rõ exporter Prometheus cho ứng dụng.
- Chỉ expose `health`, `info` và `prometheus` trên web. Public GET được giới hạn vào `/actuator/health`, `/actuator/health/liveness`, `/actuator/health/readiness` và `/actuator/prometheus`; các đường dẫn `/actuator/**` còn lại bị từ chối, kể cả với người dùng đã đăng nhập.
- Bật liveness/readiness probes độc lập theo nhóm mặc định của Spring Boot. Ẩn cả components và details trong mọi phản hồi health công khai.
- Bật HTTP server histogram và các percentile `0.5`, `0.95`, `0.99`, cùng tag chung `application=diagramio`. Dùng các binder mặc định của Micrometer cho JVM và HikariCP.
- Giữ toàn bộ cấu hình ở `application.yml` và `SecurityConfig`; không thêm thư viện metrics hoặc actuator vào `domain`, không sửa `HealthController` và không thêm feature flag vì telemetry là hạ tầng giám sát, không phải chiến thuật thay đổi hành vi nghiệp vụ để ablation.
- Áp dụng tactic **Monitor** và **Ping/Echo**, cùng pattern **Health Endpoint Monitoring**; giới hạn exposure là cách thực thi **Limit Exposure** cho bề mặt quản trị.

## 4. Các phương án đã cân nhắc nhưng loại (Considered & Rejected Alternatives)

### Phương án A: Expose mọi Actuator endpoint
- **Mô tả ngắn:** Mở tất cả endpoint quản trị để thuận tiện chẩn đoán.
- **Lý do loại:** `env`, `beans`, `configprops`, `heapdump`, `threaddump` và `shutdown` có thể làm lộ cấu hình nội bộ hoặc tạo bề mặt quản trị không cần thiết. Chỉ expose các endpoint phục vụ health và scrape metrics.

### Phương án B: Chỉ dùng `/api/v1/health` hoặc yêu cầu đăng nhập cho Prometheus
- **Mô tả ngắn:** Giữ nguyên endpoint health hiện tại làm probe duy nhất, hoặc bảo vệ metrics bằng phiên xác thực ứng dụng.
- **Lý do loại:** Endpoint hiện tại không tách liveness/readiness và không cung cấp metrics. Yêu cầu JWT cho scraper làm phức tạp việc thu thập tải; thay vào đó chỉ mở endpoint scrape có chủ đích và hạn chế `/actuator/**` còn lại.

## 5. Hệ quả & Đánh đổi (Consequences & Trade-offs)

### Tích cực (Benefits)
- Cung cấp HTTP histogram, percentile, HikariCP và JVM metrics cần thiết cho kiểm thử tải.
- Probe liveness/readiness tách biệt với health tổng hợp; endpoint health không công bố thành phần hoặc chi tiết.
- Không đổi API Phase 1 hay ranh giới ba tầng.

### Tiêu cực & Đánh đổi (Costs, Risks & Mitigations)
- Histogram theo các URI template làm tăng nhẹ bộ nhớ theo số bucket và cardinality. URI được ghi nhận theo route template của Spring, tránh dùng ID thực trong tag.
- `/actuator/prometheus` được public để scraper/k6 truy cập; dữ liệu metrics vẫn có thể tiết lộ cấu trúc vận hành. Khi thêm Nginx Gateway, cần giới hạn đường scrape ở mạng nội bộ tại gateway.
- Container healthcheck hiện tại tiếp tục gọi `/api/v1/health`; probes Actuator được cung cấp cho orchestrator và không thay đổi hành vi healthcheck Phase 1.

## 6. Cách kiểm chứng & Tiêu chí nghiệm thu (Verification & Compliance)

- `ObservabilityE2eTest` gọi endpoint qua HTTP thật với PostgreSQL Testcontainers: health/probes trả `200 UP` không có details; scrape sau các request API có HTTP histogram, HikariCP, JVM và CPU metrics; các endpoint quản trị không được phép truy cập; `/api/v1/health` vẫn trả đúng `{"status":"UP","database":"UP"}`.
- Chạy `.\mvnw.cmd -Dtest=com.diagramio.e2e.ObservabilityE2eTest test`, `.\mvnw.cmd -Dtest=ArchitectureTest test` và toàn bộ `.\mvnw.cmd test`.
- Các endpoint Actuator nằm ngoài hợp đồng `/api/v1`, do đó không thêm vào `docs/openapi.yaml`.
