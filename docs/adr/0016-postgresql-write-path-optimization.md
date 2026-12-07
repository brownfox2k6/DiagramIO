# ADR-0016: Tối ưu đường ghi PUT, Snapshot & Restore bằng Conditional UPDATE và chép JSONB nội bộ PostgreSQL

- **Trạng thái:** Proposed
- **Ngày:** 2026-12-07
- **Người đề xuất / Track:** Track 1 — Data
- **QAS / ASR liên quan:** `QAS-PERF-01`, `ASR-01`
- **Ticket liên quan:** [#29](https://github.com/brownfox2k6/DiagramIO/issues/29)

---

## 1. Bối cảnh & Vấn đề (Context & Problem Statement)

Ở Baseline Phase 1 (`C0`), cả ba thao tác ghi cốt lõi trên sơ đồ đều vận chuyển lặp lại khối `JSONB` (tới `2 MB`) giữa PostgreSQL và JVM trong lúc giữ khóa giao dịch hoặc kiểm tra optimistic locking:

1. `PUT /api/v1/diagrams/{id}` (`DiagramService.updateDiagram` + `DiagramRepositoryAdapter.save`): `DiagramAccess.require` thực hiện `SELECT * FROM diagrams` kéo tới `2 MB` cột `data` cũ lên JVM dù `PUT` ghi đè toàn bộ bằng `data` mới từ request. Sau đó `saveAndFlush(mapper.toEntity(diagram))` kích hoạt `entityManager.merge` của JPA, phát sinh thêm `1` câu `SELECT *` trước khi `UPDATE`.
2. `POST /api/v1/diagrams/{id}/versions` (`DiagramVersionService.createVersion`): Sau `lockDiagram` (`SELECT id FROM diagrams WHERE id = :id FOR UPDATE`), `DiagramAccess.require` vẫn kéo `2 MB` cột `data` từ bảng `diagrams` lên JVM rồi `entityManager.persist` đẩy ngược chính `2 MB` đó xuống bảng `diagram_versions`.
3. `POST /api/v1/diagrams/{id}/versions/{version_id}/restore` (`DiagramVersionService.restore`): Trong lúc giữ khóa dòng `FOR UPDATE`, hệ thống kéo `2 MB` `data` hiện tại của `diagrams` lên JVM, kéo tiếp `2 MB` `data` của snapshot mục tiêu lên JVM, đẩy `2 MB` bản sao lưu xuống `diagram_versions`, rồi đẩy `2 MB` dữ liệu cũ ngược xuống `diagrams` — tổng cộng tới `8 MB` `JSONB` đi qua mạng & heap JVM ngay trong thời gian giữ khóa dòng.

Bài toán đặt ra là loại bỏ việc kéo/đẩy `JSONB` thừa và giữ nguyên 100% hợp đồng API Phase 1, ranh giới 3 tầng (`ArchitectureTest`), optimistic locking (`409 Conflict`), khóa dòng tuần tự (`version_number` tuyến tính) và cơ chế Feature Flag mặc định `false` cho đo kiểm ablation.

## 2. Bằng chứng & QAS / ASR liên quan (Evidence & Related QAS / ASR)

Đáp ứng `QAS-PERF-01`, `ASR-01` và các bất biến lưu trữ Phase 1 (optimistic locking & khôi phục nguyên tử). Đo kiểm trực tiếp bằng `StatementInspector` trên PostgreSQL 15 thật (Testcontainers) trước (`SqlCountBaselineTest`, `writeOptimization=false`) và sau (`WriteOptimizationEnabledE2eTest`, `writeOptimization=true`):

| Endpoint | Before (`writeOptimization=false`) | After (`writeOptimization=true`) | Ghi chú dòng chảy `JSONB data` |
|---|---|---|---|
| `PUT /api/v1/diagrams/{id}` (Bearer) | `3 SQL` (`2 data reads`, `1 data write`) | `2 SQL` (`0 data reads`, `1 data write`) | Chỉ truyền `data` mới 1 chiều xuống DB; dùng `SELECT` 5 cột metadata + Conditional `UPDATE` (`X-Share-Token` cộng thêm `1` query xác thực token khi tắt `shareTokenCache`) |
| `POST /api/v1/diagrams/{id}/versions` | `4 SQL` (`1 data read`, `1 data write`) | `4 SQL` (`0 data reads`, `1 data write`) | Chép `d.data` nội bộ qua `INSERT ... SELECT ... FROM diagrams ... RETURNING cast(data as text)` |
| `POST /api/v1/diagrams/{id}/versions/{vid}/restore` | `6 SQL` (`2 data reads`, `2 data writes`) | `6 SQL` (`0 data reads`, `2 data writes`) | Chép backup `INSERT ... SELECT` (0 byte `data` trả về JVM) + `UPDATE diagrams ... FROM diagram_versions ... RETURNING` |

## 3. Phương án được chọn (Decision Outcome / Chosen Option)

Áp dụng chiến thuật SEI **Increase Resource Efficiency** & **Reduce Computational Overhead** thông qua mẫu **Feature Toggle (`FeatureFlags.writeOptimization`, mặc định `false`)** và phân tách rõ theo kiến trúc 3 tầng:

- **Tầng `config` & `domain.FeatureFlags`:** Bổ sung cờ `writeOptimization` (`FEATURE_WRITE_OPTIMIZATION`, mặc định `false` để không làm lệch mốc `C0`).
- **Tầng `domain` (thuần Java):**
  - Bổ sung `DiagramWriteMetadata(id, ownerId, isPublic, version, createdAt)` tách biệt khỏi `DiagramMetadata` (giữ nguyên projection 3 cột cho #11) và `DiagramAccess.requireWriteMetadata` / `permits`.
  - Đổi `RestoreResult.backup` sang `DiagramVersionSummary` (khớp đúng schema JSON `RestoreVersionResponse` vốn chỉ trả metadata của snapshot sao lưu) để không kéo `2 MB` `data` sao lưu từ DB về JVM.
  - `DiagramService.updateDiagram`: đọc metadata 5 cột, kiểm tra quyền/owner `isPublic` và `requestVersion`, gọi `repository.updateIfVersionMatches(...)`. Nếu số dòng ảnh hưởng `== 0`, đọc lại `version` hiện tại để ném chính xác `OptimisticLockConflictException` (`409 Conflict`).
  - `DiagramVersionService.createVersion` & `restore`: vẫn khóa `lockDiagram(diagramId)` trong `TransactionRunner`, kiểm quyền bằng `DiagramWriteMetadata`, rồi gọi các phương thức sao chép/khôi phục phía DB thay vì nạp entity đầy đủ.
- **Tầng `infrastructure` (PostgreSQL Native SQL):**
  - `DiagramRepositoryAdapter.updateIfVersionMatches`: thực thi một câu `UPDATE diagrams SET ..., data = cast(:data as jsonb), ..., version = version + 1 WHERE id = :id AND version = :expectedVersion`, sau đó `entityManager.clear()`.
  - `DiagramVersionRepositoryAdapter`: thực thi `INSERT INTO diagram_versions ... SELECT ..., d.data, ... FROM diagrams d WHERE d.id = :diagramId [RETURNING cast(data as text)]` cho snapshot/backup và `UPDATE diagrams d SET data = v.data, version = d.version + 1, ... FROM diagram_versions v ... RETURNING ...` cho restore.
  - Mọi câu Native SQL dùng `NativeQuery.setParameter(name, value, Class)` gắn kiểu tường minh (`UUID.class`, `String.class`, `Instant.class`, `Boolean.class`, `Integer.class`) để xử lý an toàn giá trị `null` khi sửa/tạo/khôi phục qua `X-Share-Token` hoặc ghi chú rỗng.

## 4. Các phương án đã cân nhắc nhưng loại (Considered & Rejected Alternatives)

### Phương án A: Dùng `@Basic(fetch = FetchType.LAZY)` của Hibernate trên cột `DiagramEntity.data`
- **Mô tả ngắn:** Giữ nguyên JPA ORM và đánh dấu trường `data` là lazy loading với bytecode enhancement để không nạp `data` khi chỉ sửa hoặc kiểm quyền.
- **Lý do loại:** Vẫn cần kéo `2 MB` `data` lên JVM để chép sang `DiagramVersion` khi snapshot/restore, làm thay đổi hành vi mặc định trên cùng codebase (khó cô lập mốc `C0` khi bật/tắt Feature Flag), và phụ thuộc vào Hibernate bytecode enhancement trong quá trình build.

### Phương án B: Tiếp tục dùng JPA `merge`/`persist` nhưng chỉ trả `DiagramVersionSummary` ở DTO
- **Mô tả ngắn:** Chỉ bỏ bớt `data` trong bước chuyển DTO trả về client, còn chép `data` giữa `diagrams` và `diagram_versions` vẫn đi qua ORM trên JVM.
- **Lý do loại:** Không giải quyết được nút thắt `2–8 MB` `JSONB` đi qua kết nối PostgreSQL–JVM trong thời gian giữ khóa `SELECT ... FOR UPDATE`.

## 5. Hệ quả & Đánh đổi (Consequences & Trade-offs)

### Tích cực (Benefits)
- `PUT /api/v1/diagrams/{id}` giảm từ `3` xuống `2` câu SQL (`0` lượt đọc `data` cũ, loại bỏ cả `SELECT *` của `DiagramAccess` lẫn `SELECT *` ẩn từ `entityManager.merge`).
- `POST /versions` không còn kéo `data` từ bảng `diagrams` lên JVM trước khi chèn `diagram_versions`.
- `POST /restore` chép cả bản sao lưu lẫn dữ liệu khôi phục trực tiếp bên trong PostgreSQL; bản sao lưu trả về `0` byte `data` qua mạng, rút ngắn tối đa thời gian giữ khóa dòng `SELECT ... FOR UPDATE`.

### Tiêu cực & Đánh đổi (Costs, Risks & Mitigations)
- **Đánh đổi:** Tầng `infrastructure` phụ thuộc rõ rệt hơn vào dialect PostgreSQL (`UPDATE ... FROM`, `INSERT ... SELECT`, `CAST(:data AS jsonb)`, `RETURNING`) thay vì JPA ORM thuần độc lập CSDL; đồng thời câu Native SQL bỏ qua persistence context của Hibernate.
- **Biện pháp giảm thiểu:**
  - Cô lập toàn bộ Native SQL sau các interface thuần Java ở tầng `domain` (`DiagramRepository`, `DiagramVersionRepository`) và kiểm soát bằng `ArchitectureTest`.
  - Gọi `entityManager.clear()` ngay sau các câu `UPDATE` native để tránh L1 cache giữ entity cũ trong cùng persistence context.
  - Ràng buộc kiểu tham số Hibernate (`UUID.class`, `String.class`, `Instant.class`) để tránh lỗi ép kiểu `bytea` trên PostgreSQL khi `updatedBy`/`createdBy`/`note` mang giá trị `null`.
  - Toàn bộ đường tối ưu nằm sau cờ `writeOptimization` (mặc định `false`), bảo toàn nguyên trạng mốc `C0` và cho phép tắt tức thì khi có sự cố.

## 6. Cách kiểm chứng & Tiêu chí nghiệm thu (Verification & Compliance)

- **Kiểm thử tự động:**
  - Unit tests (`FeatureFlagsTest`, `FeatureConfigTest`, `DiagramAccessTest`, `DiagramServiceTest`, `DiagramVersionServiceTest`) ở cả 2 trạng thái cờ tắt/bật.
  - Kiểm tra ranh giới kiến trúc 3 tầng bằng `ArchitectureTest`.
  - Test PostgreSQL Testcontainers (`WriteOptimizationConcurrencyTest`, `DiagramVersionConcurrencyTest`) với `20` luồng tạo snapshot song song (`version_number` `1..20`), `10` luồng restore song song, và `10` luồng `PUT` tranh chấp cùng `version` (`1` thành công, `9` nhận `OptimisticLockConflictException`).
  - Toàn bộ E2E Phase 1 (`DiagramE2eTest`, `VersionE2eTest`, `SqlCountBaselineTest`) xanh ở cả `writeOptimization=false` và `writeOptimization=true`.
- **Đo kiểm định lượng:** `WriteOptimizationEnabledE2eTest` xác minh bằng `StatementInspector` trên PostgreSQL 15 thật: `PUT` (`2 SQL`, `0 dataReads`, `1 dataWrite`; `3 SQL` với `X-Share-Token`), `POST /versions` (`0 dataReads`, `1 dataWrite` qua `INSERT ... SELECT`), `POST /restore` (`0 dataReads`, `2 dataWrites` qua `INSERT ... SELECT` + `UPDATE ... FROM`).
