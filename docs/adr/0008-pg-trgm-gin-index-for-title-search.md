# ADR-0008: Tăng tốc tìm kiếm tiêu đề sơ đồ bằng GIN Trigram Index (`pg_trgm`)

- **Trạng thái:** Proposed
- **Ngày:** 2026-12-06
- **Người đề xuất / Track:** Track 1 — Data
- **QAS / ASR liên quan:** `QAS-PERF-02`, `ASR-02`
- **Ticket liên quan:** [#8](https://github.com/brownfox2k6/DiagramIO/issues/8)

---

## 1. Bối cảnh & Vấn đề (Context & Problem Statement)

Endpoint `GET /api/v1/diagrams?title=...` cho phép tìm kiếm chuỗi con không phân biệt hoa thường trong tiêu đề sơ đồ (`ContainingIgnoreCase`, bao gồm cả ký tự tiếng Việt UTF-8 có dấu, chuỗi ngắn 1–2 ký tự và ký tự đặc biệt `%`, `_`, `\`). Ở Phase 1:

1. Toán tử `LIKE '%keyword%'` chứa ký tự đại diện `%` ở đầu chuỗi nên vô hiệu hóa hoàn toàn các chỉ mục B-tree thông thường (kể cả `idx_diagrams_owner_updated_at` từ `#7`). PostgreSQL buộc phải quét tuần tự qua toàn bộ các dòng của người dùng (`Seq Scan` hoặc đọc hết trang heap theo `owner_id`) và so khớp chuỗi trên từng dòng.
2. Trên đường legacy (`diagramio.features.list-projection=false`), Spring Data JPA derived query (`findByOwnerIdAndTitleContainingIgnoreCase`) sinh SQL `UPPER(title) LIKE UPPER(?) ESCAPE '\'`, trong khi đường projection (`list-projection=true`) dùng `LOWER(title) LIKE LOWER(...) ESCAPE '!'`. Sự khác biệt giữa `UPPER(title)` và `LOWER(title)` khiến một expression index trên `LOWER(title)` không thể phục vụ cả hai đường nếu không thống nhất biểu thức truy vấn ở tầng `infrastructure`.

Ràng buộc bắt buộc:
- Không chỉnh sửa các migration đã merge `V1`–`V4`; migration mới chạy sạch trên Docker `postgres:15-alpine`, Kaggle PostgreSQL 16 và Testcontainers mà không cần quyền OS đặc biệt.
- Bảo toàn 100% ngữ nghĩa tìm kiếm chuỗi con của Phase 1 và không thay đổi chữ ký tầng `domain` / `api`.

## 2. Bằng chứng & QAS / ASR liên quan (Evidence & Related QAS / ASR)

- **Số liệu Baseline `C0` (`docs/phase2/baseline-c0.md`, `QAS-PERF-02`, `ASR-02`):** Trong kịch bản S2, truy vấn tìm kiếm theo tiêu đề xuất hiện dưới dạng `upper(title) LIKE upper($3)` khi chưa có chỉ mục trigram, nằm trong nhóm truy vấn danh sách/tìm kiếm gây áp lực CPU & I/O PostgreSQL (cùng nhóm với 842 lần gọi list theo chủ tốn 54.413,38 ms cộng dồn).
- **Thực đo `EXPLAIN (ANALYZE, BUFFERS)` trên PostgreSQL 15.20 (Testcontainers, `PgTrgmTitleIndexIntegrationTest`):** Tập dữ liệu 2.500 dòng `diagrams`, trong đó `owner_id` mục tiêu sở hữu 2.000 dòng (5 dòng `"Payment Microservices Architecture"`, 5 dòng `"Sơ đồ Đồ Án môn học"`, 1.990 dòng không khớp), đã chạy `VACUUM ANALYZE diagrams`, **không tắt `enable_seqscan`**:

| Truy vấn tìm kiếm (`LIMIT 20`) | Trước (`V1–V4`) | Sau (`V5`) | Chênh lệch chính |
|---|---|---|---|
| `WHERE owner_id = ? AND LOWER(title) LIKE LOWER('%microservices%') ESCAPE '\'` | `Seq Scan on diagrams` (`Rows Removed by Filter: 2495`) -> `Sort (quicksort, 26kB)` · cost `99.76..99.77` · `shared hit=56` · `0.478 ms` | `Bitmap Index Scan` (`idx_diagrams_title_lower_trgm`) -> `Bitmap Heap Scan` (`Heap Blocks: exact=1`) -> `Sort` · cost `96.03..96.03` · `shared hit=24` · `0.038 ms` (lần chạy đầu `0.106 ms`) | Giảm **57,1%** buffer hit (`56 -> 24`), bỏ `Seq Scan` |
| `WHERE owner_id = ? AND LOWER(title) LIKE LOWER('%đồ án%') ESCAPE '\'` | `Seq Scan on diagrams` (`Rows Removed by Filter: 2495`) -> `Sort (quicksort, 25kB)` · cost `99.76..99.77` · `shared hit=56` · `0.581 ms` | `Bitmap Index Scan` (`idx_diagrams_title_lower_trgm`) -> `Bitmap Heap Scan` (`Heap Blocks: exact=1`) -> `Sort` · cost `32.03..32.03` · `shared hit=8` · `0.032 ms` (lần chạy đầu `0.066 ms`) | Giảm **85,7%** buffer hit (`56 -> 8`), bỏ `Seq Scan` |

## 3. Phương án được chọn (Decision Outcome / Chosen Option)

Áp dụng mẫu **Index Table (GIN Trigram Index)** và chiến thuật **Reduce Computational Overhead**:

1. **Flyway migration `src/main/resources/db/migration/V5__add_pg_trgm_title_index.sql`:**
   - Kích hoạt extension `pg_trgm` bằng `CREATE EXTENSION IF NOT EXISTS pg_trgm;`.
   - Tạo chỉ mục GIN trigram trên biểu thức chuẩn hóa chữ thường:
     `CREATE INDEX idx_diagrams_title_lower_trgm ON diagrams USING GIN (LOWER(title) gin_trgm_ops);`.
2. **Thống nhất biểu thức ở tầng `infrastructure` (`DiagramJpaRepository`, `DiagramRepositoryAdapter`):**
   - Thay hai derived query `findByOwnerIdAndTitleContainingIgnoreCase` và `findByOwnerIdAndDiagramTypeAndTitleContainingIgnoreCase` (trước đây sinh `UPPER(title)`) bằng `@Query` tường minh dùng `lower(d.title) like lower(concat('%', :title, '%')) escape '\\'` (biên dịch thành `ESCAPE '\'`), khớp chính xác biểu thức `LOWER(title)` trong `idx_diagrams_title_lower_trgm`.
   - Thống nhất `escapeLikeWildcards` trong `DiagramRepositoryAdapter` escape `\`, `%`, `_` bằng `\` cho cả đường `listProjection=true` và `listProjection=false`.
3. **Phạm vi 3 tầng:** Chỉ thay đổi Flyway migration và `com.diagramio.infrastructure.diagram`; tầng `domain` và `api` giữ nguyên chữ ký và hành vi Phase 1.

## 4. Các phương án đã cân nhắc nhưng loại (Considered & Rejected Alternatives)

### Phương án A: PostgreSQL Full-Text Search (`to_tsvector` / `tsquery`)
- **Mô tả ngắn:** Tạo chỉ mục GIN trên `to_tsvector('simple', title)` và chuyển truy vấn sang `@@ to_tsquery(...)`.
- **Lý do loại:** Đặc tả Phase 1 yêu cầu tìm kiếm **chuỗi con tùy ý** không phân biệt hoa thường (`ContainingIgnoreCase`), ví dụ `"libRARY"` khớp `"Library Management System"`, `"ER"` khớp `"Shop ERD"`, hay chuỗi chứa `%`, `_`, `\`. `to_tsvector` tách văn bản theo ranh giới từ (lexeme) nên sẽ bỏ sót các từ khóa nằm giữa từ hoặc chứa ký tự đặc biệt, phá vỡ tính tương thích ngược với `DiagramE2eTest`.

### Phương án B: GiST Trigram Index (`gist_trgm_ops`) thay cho GIN (`gin_trgm_ops`)
- **Mô tả ngắn:** Dùng `USING GIST (LOWER(title) gist_trgm_ops)` để giảm dung lượng index và chi phí ghi.
- **Lý do loại:** Tiêu đề sơ đồ ngắn (`VARCHAR(255)`), trong khi kịch bản S2 thiên về đọc/tìm kiếm liên tục. GiST lưu chữ ký nén lossy nên tạo nhiều dương tính giả hơn (phải recheck nhiều trang heap hơn), tốc độ tra cứu chậm hơn GIN rõ rệt khi số lượng sơ đồ tăng lớn.

### Phương án C: Giữ nguyên derived query `ContainingIgnoreCase` (`UPPER(title)`) ở đường legacy
- **Mô tả ngắn:** Chỉ thêm `V5__add_pg_trgm_title_index.sql` và giữ nguyên derived method của Spring Data JPA.
- **Lý do loại:** Derived query sinh `UPPER(title)` không khớp expression `LOWER(title)` của `idx_diagrams_title_lower_trgm`, khiến đường `list-projection=false` bị bỏ rơi không dùng được GIN index và không thoát ký tự `%`, `_` nhất quán bằng cùng một hàm `escapeLikeWildcards`.

## 5. Hệ quả & Đánh đổi (Consequences & Trade-offs)

### Tích cực (Benefits)
- Truy vấn tìm kiếm chuỗi con `LIKE '%keyword%'` (kể cả tiếng Việt UTF-8 có dấu) sử dụng `Bitmap Index Scan` trên `idx_diagrams_title_lower_trgm` thay vì `Seq Scan`.
- Cả hai chế độ `list-projection=true` và `list-projection=false` đều khớp biểu thức chỉ mục và xử lý đồng nhất các ký tự đặc biệt `%`, `_`, `\`.

### Tiêu cực & Đánh đổi (Costs, Risks & Mitigations)
- **Đánh đổi:** Chỉ mục GIN (`gin_trgm_ops`) có chi phí cập nhật (`INSERT` và `UPDATE` đổi `title`) cao hơn B-tree và chiếm thêm dung lượng lưu trữ. Ngoài ra, với chuỗi tìm kiếm rất ngắn (`< 3` ký tự, như `"er"`), `pg_trgm` trích xuất ít hoặc không đủ trigram đặc hiệu nên PostgreSQL planner có thể phối hợp hoặc quay về quét theo `idx_diagrams_owner_updated_at` (vẫn nằm trong tập của một chủ sở hữu).
- **Biện pháp giảm thiểu:** Chỉ đánh GIN trên cột ngắn `title` (`VARCHAR(255)`), không đánh trên `data` (`JSONB`); giữ nguyên `idx_diagrams_owner_updated_at` (`#7`) để hỗ trợ lọc theo `owner_id` với từ khóa ngắn `< 3` ký tự.

## 6. Cách kiểm chứng & Tiêu chí nghiệm thu (Verification & Compliance)

- **Kiểm thử tự động:**
  - `PgTrgmTitleIndexIntegrationTest` (Testcontainers PostgreSQL 15, 2.500 dòng `diagrams`, `VACUUM ANALYZE`, không tắt `enable_seqscan`): kiểm tra extension `pg_trgm`, cấu trúc `idx_diagrams_title_lower_trgm` và `EXPLAIN (ANALYZE, BUFFERS)` cho từ khóa ASCII (`%microservices%`) và tiếng Việt (`%đồ án%`).
  - `JpaRepositoriesIntegrationTest`: kiểm tra độ chính xác trên cả `findSummaryPageByOwnerId` và `findByOwnerId` với chữ hoa/thường (`"shop"`), tiếng Việt có dấu (`"đồ án"`), chuỗi ngắn (`"er"`), ký tự đặc biệt (`"100%"`, `"field_name"`, `"docs\\v1"`), chuỗi rỗng/khoảng trắng, chuỗi không khớp và kết hợp lọc `diagramType`.
  - Trọn bộ `mvn test -B` trên Java 21 (`ArchitectureTest`, `DiagramE2eTest`, `ListProjectionEnabledE2eTest`, `ListProjectionDisabledE2eTest`, `SqlCountBaselineTest`).
- **Đo kiểm định lượng:** Đối chiếu `EXPLAIN (ANALYZE, BUFFERS)` trước/sau (mục 2) và kiểm tra lại trong đợt benchmark tổng hợp kịch bản `S2` (Issue `#26`).
