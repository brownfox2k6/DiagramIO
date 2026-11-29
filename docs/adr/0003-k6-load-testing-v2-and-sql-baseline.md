# ADR-0003: Dùng k6 (Open-Model Arrival-Rate) cho kiểm thử tải v2 và StatementInspector cho đếm SQL trong CI

- **Trạng thái:** Proposed
- **Ngày:** 2026-11-30
- **Người đề xuất / Track:** Gate M0 — Load Testing & Benchmarking
- **QAS / ASR liên quan:** `QAS-PERF-01`, `QAS-PERF-02`, `QAS-PERF-03`, `QAS-SEC-01`, `ASR-06`
- **Ticket liên quan:** `#5`

---

## 1. Bối cảnh & Vấn đề (Context & Problem Statement)

Bộ kiểm thử tải Phase 1 (mốc `ca41f27`) sử dụng Locust (Python) chạy một kịch bản mô hình đóng (closed-model) duy nhất với payload rỗng `{"nodes": [], "edges": []}`. Khi bước sang Phase 2 trên môi trường benchmark dùng chung **Kaggle 4 vCPU / 31 GB RAM**, cách đo cũ bộc lộ 3 vấn đề nghiêm trọng:

1. **Coordinated Omission:** Trong mô hình đóng, khi server bắt đầu chậm (ví dụ do `Seq Scan` trên bảng chứa JSONB 100 KB–1.5 MB hoặc tranh chấp CPU do BCrypt), Virtual User tự chờ response trước khi gửi request kế tiếp, làm che giấu hiện tượng hàng đợi phình to và cho số đo `p95`/`p99` lạc quan giả tạo.
2. **Chi phí CPU của bộ phát tải:** Locust chạy trên Python/gevent tiêu tốn đáng kể CPU khi serialize/parse payload 100 KB–1.5 MB ở tốc độ cao, dễ tranh giành quỹ **4 vCPU** dùng chung với ứng dụng Java và PostgreSQL.
3. **Thiếu phép đo độc lập phần cứng trong CI:** Kết quả `p95`/`RPS` phụ thuộc mạnh vào phần cứng runner, nên cần thêm bài test đếm chính xác số câu SQL và số lần đọc/ghi cột `data` (`JSONB`) ngay trong `./mvnw test`.

## 2. Bằng chứng & QAS / ASR liên quan (Evidence & Related QAS / ASR)

- `QAS-PERF-01` (`S1`) yêu cầu giữ hồi quy kịch bản 5 bước Phase 1 nhưng nâng lên payload thực tế `100 KB – 1.5 MB`.
- `QAS-PERF-02` (`S2`), `QAS-PERF-03` (`S3`), và `QAS-SEC-01` (`S4`) yêu cầu đo độ trễ `p95`/`p99` ở tốc độ đến cố định (arrival-rate) trên tập dữ liệu tái lập giữa các mốc Ablation `C0 -> Full`.
- `QAS-PERF-02` và `QAS-PERF-01` đặt mục tiêu định lượng trực tiếp trên tầng SQL (0 lần đọc cột `data` cho API danh sách/kiểm quyền metadata; giảm số lần chở `data` trên đường ghi).

## 3. Phương án được chọn (Decision Outcome / Chosen Option)

- **Công cụ phát tải (`loadtest/k6/`):** Chọn **k6** (viết bằng Go, event-driven, tiêu thụ CPU thấp) cho toàn bộ 4 kịch bản `S1–S4`:
  - `S1` dùng executor `constant-vus` (closed-model) để giữ tính so sánh hồi quy với Phase 1 nhưng nạp payload UML/ERD thực tế `150 KB – 900 KB` được dựng sẵn ở pha `init` (không tốn CPU tạo JSON trong vòng lặp VU).
  - `S2`, `S3`, `S4` dùng executor `constant-arrival-rate` (open-model) để giữ nhịp đến ổn định và loại bỏ Coordinated Omission; `S4` chạy song song 2 executor (`legit_diagram_traffic` + `auth_flood`) nhằm tách riêng độ trễ luồng hợp lệ khỏi luồng flood.
- **Trình sinh dữ liệu deterministic (`loadtest/seed/seed_data.py`):** Dùng Python + `psycopg2` với `--seed` cố định sinh đồng bộ `users`, `diagrams`, `diagram_versions`, `diagram_shares` (100 KB–1.5 MB JSONB hợp lệ `DiagramData`, UTF-8, đủ UML/ERD và tiêu đề tiếng Việt + ASCII), xuất `seed-manifest.json` cho k6 và tự kiểm tra số dòng + schema sau khi nạp.
- **Bài test đếm SQL trong CI (`SqlCountBaselineTest`):** Dùng Hibernate `StatementInspector` đăng ký qua `@TestConfiguration` trong `src/test/java/com/diagramio/e2e/` (không sửa `src/main/`, không vi phạm `ArchitectureTest`) chạy trên PostgreSQL Testcontainers thật.
- **Telemetry & Profiling (`loadtest/scripts/run_benchmark.py`):** Tự động gom `lscpu`, `git rev-parse HEAD`, tóm tắt k6 theo từng nhóm mã HTTP, CPU/RAM riêng của `k6`, `java`, `postgres` (kèm cờ kiểm tra `k6` không tự bão hòa CPU trước backend), snapshot `/actuator/prometheus` và hook JFR / `async-profiler`.

## 4. Các phương án đã cân nhắc nhưng loại (Considered & Rejected Alternatives)

### Phương án A: Tiếp tục dùng Locust (Python) cho toàn bộ `S1–S4`
- **Mô tả ngắn:** Mở rộng script Locust từ Phase 1 để thêm payload lớn và các kịch bản `S2–S4`.
- **Lý do loại:** Locust mặc định hoạt động theo mô hình đóng (dễ bị Coordinated Omission), và runtime Python tốn nhiều CPU/RAM hơn đáng kể so với k6 (Go) khi phát tải JSONB lớn trên cùng máy Kaggle 4 vCPU, làm nhiễu phép đo hiệu năng của backend.

### Phương án B: Chỉ đo tải bằng k6, không viết `SqlCountBaselineTest` trong CI
- **Mô tả ngắn:** Chỉ theo dõi cải thiện Track 1 thông qua kết quả chạy k6 trên Kaggle.
- **Lý do loại:** Số đo độ trễ k6 nhạy cảm với tài nguyên máy chạy và không phát hiện ngay lập tức nếu một PR vô tình làm tăng số câu SQL hoặc kéo lại cột `data` JSONB. `StatementInspector` trong `./mvnw test` cho tín hiệu tức thì, tất định và không phụ thuộc phần cứng.

## 5. Hệ quả & Đánh đổi (Consequences & Trade-offs)

### Tích cực (Benefits)
- Loại bỏ Coordinated Omission ở `S2–S4` và giảm tối đa chi phí CPU của tiến trình phát tải trên Kaggle 4 vCPU.
- Tập dữ liệu sinh ra hoàn toàn tái lập theo `--seed`, đảm bảo công bằng giữa mọi mốc Ablation `C0 -> Full`.
- Có cả bằng chứng tải thực tế (k6 + telemetry + JFR) lẫn bằng chứng SQL tất định trong CI.

### Tiêu cực & Đánh đổi (Costs, Risks & Mitigations)
- **Đánh đổi:** Thêm công cụ `k6` vào môi trường chạy benchmark (local/Kaggle) và thêm 1 Spring test context dùng `@Import(SqlStatementRecorder.Config.class)` cho `SqlCountBaselineTest`.
- **Biện pháp giảm thiểu:** `k6` là một file binary Go độc lập dễ cài trên mọi môi trường Linux/Windows/Kaggle; `SqlCountBaselineTest` tái sử dụng singleton PostgreSQL Testcontainer của `E2eTestBase` và hoàn toàn cô lập trong `src/test/` nên không ảnh hưởng mã sản phẩm hay các test Phase 1.

## 6. Cách kiểm chứng & Tiêu chí nghiệm thu (Verification & Compliance)

- **Kiểm thử tự động:** Chạy `./mvnw test` xác minh `ArchitectureTest`, `SqlStatementRecorderTest`, `SqlCountBaselineTest` và toàn bộ bộ test Phase 1 đều xanh.
- **Smoke test thực tế:** Nạp dữ liệu bằng `loadtest/seed/seed_data.py --profile smoke --truncate` (tự xác minh số dòng & `DiagramData` schema) và chạy `loadtest/scripts/run_benchmark.sh --scenarios ALL --duration 15s` để xác nhận đủ 4 kịch bản `S1–S4`, đầy đủ log telemetry, snapshot Prometheus và `k6` không bão hòa CPU trước backend.
