# ADR-0010: Cache-Aside 1 tầng trên Redis cho đường đọc sơ đồ & Xóa cache sau commit

- **Trạng thái:** Proposed
- **Ngày:** 2026-12-06
- **Người đề xuất / Track:** Track 2 — Cache & Scale
- **QAS / ASR liên quan:** `QAS-PERF-03`, `QAS-AVAIL-01`, `ASR-03`
- **Ticket liên quan:** [#13](https://github.com/brownfox2k6/DiagramIO/issues/13)

---

## 1. Bối cảnh & Vấn đề (Context & Problem Statement)

Trong kịch bản đọc nhiều (`S3`), nhiều người dùng và khách ẩn danh cùng truy cập lặp lại một nhóm sơ đồ nóng qua `GET /api/v1/diagrams/{id}` và `GET /api/v1/shares/{token}`. Ở Baseline `C0`, mọi request đều gọi `DiagramRepositoryAdapter.findById` xuống PostgreSQL, tải lại toàn bộ cột `data` (`JSONB` kích thước tới 2 MB) qua mạng và JVM.

Việc đưa lớp đệm cho đường đọc phải bảo toàn các bất biến nghiêm ngặt của Phase 1 & 2:
1. **Không rò rỉ sơ đồ riêng tư qua cache:** Dù một sơ đồ riêng tư đã được chủ sở hữu đọc và nằm trong Redis, mọi request ẩn danh hoặc từ tài khoản khác vẫn phải nhận `401`/`403` từ `DiagramAccess`.
2. **Read-after-write & nhất quán khi rollback:** Ngay sau `PUT /diagrams/{id}`, `POST .../restore` hoặc `DELETE /diagrams/{id}`, dữ liệu trong cache phải bị vô hiệu hóa để request `GET` kế tiếp ở bất kỳ bản sao `app` nào đọc đúng `version` và `data` mới nhất; ngược lại, nếu transaction rollback (vd. `409 Conflict` hoặc lỗi giữa chừng), cache không được bị xóa sai.
3. **Graceful degradation:** Khi Redis sự cố hoặc `FeatureFlags.readCache()` tắt (`C0`), hệ thống rơi về đọc PostgreSQL an toàn với `0` lỗi `500`.

## 2. Bằng chứng & QAS / ASR liên quan (Evidence & Related QAS / ASR)

- **QAS-PERF-03 / ASR-03:** Cần đạt tỷ lệ cache hit ≥ 80% cho tập sơ đồ nóng, giảm tải `SELECT` JSONB trên PostgreSQL và hỗ trợ nhiều bản sao `app` không trạng thái.
- **QAS-AVAIL-01:** Timeout ngắn (150 ms) và fallback sang PostgreSQL khi Redis không khả dụng.
- **Thực chứng kiểm thử (`DiagramReadCacheE2eTest`, `RedisUnavailableFallbackE2eTest`):**
  - Lần đọc đầu `GET /api/v1/diagrams/{id}` ghi nhận `miss` trên `/actuator/prometheus` và nạp Redis; lần đọc lặp lại trên cả `GET /api/v1/diagrams/{id}` và `GET /api/v1/shares/{token}` đạt `0` câu `SELECT` vào bảng `diagrams` và tăng `diagramio_cache_requests_total{cache="diagram",result="hit"}`.
  - Sơ đồ riêng tư đã cache vẫn trả `401` cho anonymous / share token khác và `403` cho user khác.
  - Sau `PUT`, `restore`, `DELETE`, `GET` kế tiếp phản ánh đúng `version` và `data` mới; mô phỏng rollback bằng `TransactionTemplate` giữ nguyên entry trong Redis; ngắt kết nối Redis vẫn trả `200 OK` cho `GET`/`PUT`/`shares`.

## 3. Phương án được chọn (Decision Outcome / Chosen Option)

Áp dụng mẫu **Cache-Aside** 1 tầng trên Redis dùng chung cùng chiến thuật **Maintain Multiple Copies of Data** và **Graceful Degradation**, điều khiển bởi `FeatureFlags.readCache()`:

1. **Đường đọc (`DiagramService.getDiagramById`, `ShareService.getDiagramByShareToken`):**
   - Khi `readCache == false`: đọc thẳng từ PostgreSQL (`C0`).
   - Khi `readCache == true`: kiểm tra `DiagramCache.get(diagramId)` trước (khóa `diagramio:diagram:<diagramId>`).
     - **Hit:** chạy bắt buộc `DiagramAccess.check(diagram, caller, Permission.VIEW)` (với `GET /diagrams/{id}`) trước khi trả về.
     - **Miss:** đọc và kiểm quyền từ PostgreSQL qua `DiagramAccess.require` (hoặc `findById` với share link đã xác thực token), sau đó ghi cache với TTL cấu hình được (`DIAGRAMIO_CACHE_DIAGRAM_TTL_SECONDS`, mặc định `300s`).
2. **Xóa cache sau commit (After-Commit Eviction):**
   - `DiagramService.updateDiagram`, `DiagramService.deleteDiagram` và `DiagramVersionService.restore` gọi `diagramCache.evict(diagramId)` sau khi thao tác ghi thành công (ngoài `transactionRunner.inTransaction` đối với `restore`).
   - Tại tầng hạ tầng, `RedisJsonCacheSupport.evict` kiểm tra `TransactionSynchronizationManager.isActualTransactionActive()`: nếu đang ở trong một transaction Spring, việc `DELETE` khóa trên Redis được hoãn tới callback `afterCommit()`; nếu transaction rollback, cache không bị chạm tới.
3. **Graceful Degradation:** Toàn bộ lỗi đọc/ghi/xóa Redis đều được bắt trong `RedisJsonCacheSupport`, ghi log `WARN`/`ERROR`, tăng counter `result="error"` trên Micrometer và trả `Optional.empty()` để service rơi về PostgreSQL.

## 4. Các phương án đã cân nhắc nhưng loại (Considered & Rejected Alternatives)

### Phương án A: Cache 2 tầng (Caffeine L1 trong JVM + Redis L2)
- **Mô tả ngắn:** Giữ thêm bản sao sơ đồ trong Caffeine heap của từng container `app` phía trước Redis L2.
- **Lý do loại:** Dù giảm thêm ~0.5 ms độ trễ mạng cục bộ, L1 làm nảy sinh bài toán invalidation đa bản sao qua Redis Pub/Sub: nếu tin nhắn Pub/Sub bị trễ hoặc rớt khi reconnect, bản sao khác vẫn trả `data`/`version` cũ (vi phạm bất biến *read-after-write*). Ngoài ra, lưu các sơ đồ có `JSONB` tới 2 MB trong heap của mỗi JVM replica sẽ nhân đôi chi phí RAM và tăng áp lực GC trên container Kaggle giới hạn bộ nhớ.

### Phương án B: Write-Through (cập nhật thẳng giá trị mới lên Redis khi `PUT`/`restore`)
- **Mô tả ngắn:** Thay vì `evict` sau khi lưu DB, ghi đè luôn đối tượng `Diagram` mới vào Redis.
- **Lý do loại:** Tạo thêm áp lực bộ nhớ Redis cho cả những sơ đồ ít đọc (cold write) và dễ xảy ra race condition ghi đè thứ tự khi có hai request đồng thời, đặc biệt ở `PUT` hoặc `restore` nếu thứ tự ghi Redis lệch với thứ tự commit DB. `Evict after-commit` đơn giản hơn, an toàn trước race condition ghi và đảm bảo bản đọc kế tiếp luôn nạp trạng thái chuẩn từ PostgreSQL.

## 5. Hệ quả & Đánh đổi (Consequences & Trade-offs)

### Tích cực (Benefits)
- Loại bỏ hoàn toàn `SELECT ... FROM diagrams` (kể cả cột `JSONB data`) trên các lần đọc lặp lại qua `GET /diagrams/{id}` và `GET /shares/{token}`.
- Toàn bộ bản sao `app` chia sẻ chung một nguồn cache trên Redis, không cần đồng bộ L1 cục bộ.
- Bảo toàn 100% kiểm quyền của Phase 1 nhờ kiểm tra `DiagramAccess.check` ngay cả trên đường Cache Hit.

### Tiêu cực & Đánh đổi (Costs, Risks & Mitigations)
- **Đánh đổi:** Payload `data` tới 2 MB chiếm bộ nhớ Redis lớn khi có nhiều sơ đồ nóng cùng lúc; sau mỗi `PUT`/`restore`, request `GET` đầu tiên phải chịu 1 lần cache miss để nạp lại dữ liệu. Nếu Redis bị đứt đúng lúc `afterCommit` chạy `evict`, dữ liệu cũ có thể còn trên Redis cho tới khi hết TTL.
- **Biện pháp giảm thiểu:** Đặt TTL ngắn cấu hình được (`300s` mặc định) làm lưới an toàn tối đa khi eviction lỗi; kết hợp cấu hình `--maxmemory 128mb --maxmemory-policy allkeys-lru` trên Redis (`#12`) để tự đào thải sơ đồ nguội; ghi log `ERROR` và tăng counter `result="error"` khi eviction thất bại.

## 6. Cách kiểm chứng & Tiêu chí nghiệm thu (Verification & Compliance)

- **Kiểm thử tự động:**
  - `DiagramServiceTest`, `ShareServiceTest`, `DiagramVersionServiceTest`: xác minh hành vi cache hit/miss, kiểm quyền trên cache hit, bỏ qua cache khi `readCache=false`, và không evict khi `409` / rollback / exception.
  - `DiagramReadCacheE2eTest` (Testcontainers PostgreSQL + Redis + `SqlStatementRecorder`): xác nhận `0` câu `SELECT` vào `diagrams` trên lần đọc thứ 2 của `GET /diagrams/{id}` và `GET /shares/{token}`, bảo mật `401`/`403` cho sơ đồ riêng tư đã cache, nhất quán read-after-write sau `PUT`/`restore`/`DELETE`, và rollback transaction không xóa cache.
  - `RedisUnavailableFallbackE2eTest`: xác nhận `GET`/`PUT`/`shares` rơi về PostgreSQL bình thường với `0` lỗi `500` khi Redis ngắt kết nối.
  - Trọn bộ Java 21 `mvn test -B` bao gồm `ArchitectureTest` và toàn bộ E2E Phase 1 (`readCache=false`).
- **Đo kiểm định lượng:** Theo dõi số câu `SELECT ... FROM diagrams` trên `DiagramReadCacheE2eTest`, tỷ lệ hit/miss/error qua `diagramio_cache_requests_total` trên `/actuator/prometheus`, và độ trễ `p95` / cache hit ratio kịch bản `S3` trong đợt benchmark tổng hợp (`#26`).
