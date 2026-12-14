# Hồ sơ Quyết định Kiến trúc (Architecture Decision Records — ADR)

Thư mục này lưu giữ các **Architecture Decision Records (ADR)** cho quá trình thiết kế và nâng cấp **DiagramIO Phase 2**. Mỗi ADR ghi lại bối cảnh, cơ sở định lượng từ QAS/ASR, quyết định đã chọn, các phương án bị loại, đánh đổi (trade-offs) và cách kiểm chứng thực nghiệm.

---

## 1. Quy ước đặt tên và Vòng đời Trạng thái

- **Đặt tên tệp:** `docs/adr/NNNN-slug-tieng-anh.md` với số thứ tự 4 chữ số tăng dần (`0001`, `0002`, ...).
- **Khung mẫu chuẩn:** Sao chép từ [0000-adr-template.md](0000-adr-template.md). Mọi ADR trong Phase 2 phải điền đủ **6 mục bắt buộc**:
  1. Bối cảnh & Vấn đề (Context & Problem Statement)
  2. Bằng chứng & QAS / ASR liên quan (Evidence & Related QAS / ASR)
  3. Phương án được chọn (Decision Outcome / Chosen Option)
  4. Các phương án đã cân nhắc nhưng loại (Considered & Rejected Alternatives — tối thiểu ≥ 1 phương án)
  5. Hệ quả & Đánh đổi (Consequences & Trade-offs)
  6. Cách kiểm chứng & Tiêu chí nghiệm thu (Verification & Compliance)
- **Trạng thái (Status):**
  - `Proposed`: Đang thảo luận và chờ review chéo.
  - `Accepted`: Đã thống nhất và áp dụng vào mã nguồn/tài liệu.
  - `Superseded by ADR-XXXX`: Đã bị thay thế bởi quyết định mới hơn.
  - `Deprecated`: Không còn hiệu lực.

---

## 2. Danh mục ADR hiện có

| Mã ADR | Tiêu đề | Trạng thái | Ticket / QAS liên quan |
|---|---|---|---|
| [ADR-0000](0000-adr-template.md) | Khung mẫu ADR chuẩn cho DiagramIO Phase 2 | Template | `#1` |
| [ADR-0001](0001-layered-modular-monolith-api-gateway-shared-redis.md) | Giữ kiến trúc Layered Modular Monolith kết hợp Nginx API Gateway và Redis dùng chung cho mở rộng ngang không trạng thái | Accepted | `#1` (`QAS-PERF-01..03`, `QAS-SEC-01..02`, `QAS-AVAIL-01`, `QAS-SCALE-01`, `QAS-DEPLOY-01`) |
| [ADR-0002](0002-actuator-prometheus-observability.md) | Expose Actuator health probes và Prometheus metrics | Accepted | `#4` (`QAS-DEPLOY-01`, `QAS-AVAIL-01`) |
| [ADR-0003](0003-k6-load-testing-v2-and-sql-baseline.md) | Dùng k6 (Open-Model Arrival-Rate) cho kiểm thử tải v2 và StatementInspector cho đếm SQL trong CI | Accepted | `#5` (`QAS-PERF-01..03`, `QAS-SEC-01`, `ASR-06`) |
| [ADR-0004](0004-cqrs-lite-diagram-list-projection.md) | CQRS-lite Projection cho danh sách sơ đồ | Accepted | `#9` (`QAS-PERF-02`, `ASR-01`, `ASR-06`) |
| [ADR-0005](0005-version-history-projection-and-pagination.md) | Projection và phân trang lịch sử phiên bản | Accepted | `#10` (`QAS-PERF-02`, `ASR-01`, `ASR-06`) |
| [ADR-0006](0006-diagram-access-metadata.md) | Kiểm quyền bằng metadata sơ đồ | Accepted | `#11` (`QAS-PERF-02`, `ASR-01`, `ASR-06`) |
| [ADR-0007](0007-btree-indexes-for-diagram-lists-and-shares.md) | Bổ sung B-tree Indexes cho truy vấn danh sách sơ đồ & link chia sẻ | Accepted | `#7` (`QAS-PERF-02`, `ASR-02`) |
| [ADR-0008](0008-pg-trgm-gin-index-for-title-search.md) | Tăng tốc tìm kiếm tiêu đề sơ đồ bằng GIN Trigram Index (`pg_trgm`) | Accepted | `#8` (`QAS-PERF-02`, `ASR-02`) |
| [ADR-0009](0009-redis-cache-infrastructure-and-conditional-readiness.md) | Tích hợp hạ tầng Redis, cổng Cache thuần Java và Readiness Probe có điều kiện | Accepted | `#12` (`QAS-PERF-03`, `QAS-AVAIL-01`, `QAS-DEPLOY-01`, `ASR-03`) |
| [ADR-0010](0010-redis-cache-aside-and-after-commit-eviction.md) | Cache-Aside 1 tầng trên Redis cho đường đọc sơ đồ & Xóa cache sau commit | Accepted | `#13` (`QAS-PERF-03`, `QAS-AVAIL-01`, `ASR-03`) |
| [ADR-0011](0011-redis-share-token-cache-and-immediate-revocation.md) | Cache phân giải X-Share-Token trên Redis & Thu hồi, đổi quyền tức thì | Accepted | `#14` (`QAS-PERF-03`, `QAS-SEC-02`) |
| [ADR-0012](0012-http-etag-conditional-requests.md) | Hỗ trợ HTTP Conditional Request (`ETag` / `If-None-Match` -> `304 Not Modified`) | Accepted | `#15` (`QAS-PERF-03`, `ASR-03`) |
| [ADR-0013](0013-http-gzip-compression.md) | Nén phản hồi HTTP JSON bằng Gzip | Accepted | `#16` (`QAS-PERF-03`, `ASR-03`) |
| [ADR-0014](0014-bcrypt-password-utf8-byte-limit.md) | Giới hạn mật khẩu BCrypt theo byte UTF-8 | Accepted | `#25` (`QAS-SEC-02`, `ASR-04`) |
| [ADR-0015](0015-nginx-api-gateway-routing-offloading-gatekeeper.md) | Triển khai API Gateway Nginx (Routing, Offloading, Gatekeeper) & Failover | Accepted | `#18` (`QAS-AVAIL-01`, `QAS-SCALE-01`, `ASR-05`) |
| [ADR-0016](0016-postgresql-write-path-optimization.md) | Tối ưu đường ghi PUT, Snapshot & Restore bằng Conditional UPDATE và chép JSONB nội bộ PostgreSQL | Accepted | `#29` (`QAS-PERF-01`, `ASR-01`) |
| [ADR-0017](0017-redis-distributed-auth-rate-limiting.md) | Giới hạn tần suất phân tán trên Redis cho các endpoint xác thực công khai | Accepted | `#19` (`QAS-SEC-01`, `ASR-04`) |
| [ADR-0018](0018-bcrypt-bulkhead-load-shedding.md) | Giới hạn số phép BCrypt đồng thời và từ chối khi hết thời gian chờ | Accepted | `#20` (`QAS-SEC-01`, `ASR-04`) |
| [ADR-0019](0019-refresh-token-family-revocation.md) | Phát hiện dùng lại refresh token và thu hồi chuỗi phiên | Accepted | `#21` (`QAS-SEC-02`, `ASR-04`) |
| [ADR-0020](0020-http-request-body-limits.md) | Giới hạn HTTP request body và cấu trúc JSON | Accepted | `#22` (`QAS-SEC-02`, `ASR-04`) |
| [ADR-0021](0021-production-profiles-and-secret-validation.md) | Spring Profiles và kiểm tra bí mật khi khởi động production | Accepted | `#23` (`QAS-SEC-02`, `ASR-04`) |
| [ADR-0022](0022-retain-raw-json-serialization.md) | Giữ đường ghi raw JSON hiện tại cho phản hồi sơ đồ | Accepted | `#30` (`QAS-PERF-01`, `QAS-PERF-03`, `ASR-01`) |
| [ADR-0023](0023-async-diagram-export-queue.md) | Hàng đợi xuất sơ đồ và worker riêng | Accepted | `#28` |

---

## 3. Quy hoạch ADR dự kiến cho các Track Phase 2

Các thành viên tiếp tục đánh số tăng dần từ `ADR-0024` khi hoàn thiện từng nhóm ticket trong quá trình thực thi:

| Nhóm / Track | Chủ đề ADR dự kiến | Ticket liên quan |
|---|---|---|
| **Gate M0** | Cơ chế Feature Flags cho Ablation | `#2` |
| **Track 1 — Data** | Chiến lược chỉ mục B-tree & GIN `pg_trgm` trên PostgreSQL | `#7`, `#8` |
| **Track 1 — Data** | CQRS-lite Read Model Projection cho danh sách sơ đồ | `#9` |
| **Track 1 — Data** | Projection phiên bản, kiểm quyền metadata và tối ưu đường ghi/JSONB (ADR riêng nếu cần) | `#10`, `#11`, `#29`, `#30` |
| **Track 2 — Cache & Scale** | Redis Cache-Aside 1 tầng dùng chung (vs Caffeine L1 + Redis L2) & Thu hồi tức thì `X-Share-Token` | `#12`, `#13`, `#14` |
| **Track 2 — HTTP & Gateway** | HTTP Conditional Request (`ETag`/`304`), Gzip có ngưỡng & Nginx API Gateway (Routing, Offloading, Gatekeeper) | `#15`, `#16`, `#18` |
| **Track 3 — Security** | Redis Rate Limiting, BCrypt Bulkhead & Load Shedding, Token Family Revocation, Defense-in-Depth Payload/Secrets/CORS & Password 72-byte | `#19`, `#20`, `#21`, `#22`, `#23`, `#24`, `#25` |
| **Stretch & Gate Final** | Xuất sơ đồ bất đồng bộ theo Queue-Based Load Leveling & Tổng duyệt benchmark Before/After | `#26`, `#27`, `#28` |
