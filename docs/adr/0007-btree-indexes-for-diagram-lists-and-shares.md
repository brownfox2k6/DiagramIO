# ADR-0007: Bổ sung B-tree Indexes cho truy vấn danh sách sơ đồ & link chia sẻ

- **Trạng thái:** Proposed
- **Ngày:** 2026-12-06
- **Người đề xuất / Track:** Track 1 — Data
- **QAS / ASR liên quan:** `QAS-PERF-02`, `ASR-02`
- **Ticket liên quan:** [#7](https://github.com/brownfox2k6/DiagramIO/issues/7)

---

## 1. Bối cảnh & Vấn đề (Context & Problem Statement)

Ở schema Phase 1 (`V1__create_tables.sql`), bảng `diagrams` chỉ có duy nhất một chỉ mục phụ `idx_diagrams_owner ON diagrams(owner_id)`, còn bảng `diagram_shares` chỉ có `PRIMARY KEY (id)` và `UNIQUE (share_token)`. Khi khối lượng sơ đồ và link chia sẻ tăng lên hàng nghìn bản ghi, các truy vấn cốt lõi gặp 3 nút thắt:

1. `GET /api/v1/diagrams` (`owner_id`, tùy chọn `diagram_type`, sắp theo `updated_at DESC, id DESC`): Không có chỉ mục bao gồm `diagram_type` và thứ tự sắp xếp, nên PostgreSQL phải quét toàn bộ các trang heap của chủ sở hữu, lọc `diagram_type` trên heap rồi chạy bước `Sort` phụ (`top-N heapsort` / `quicksort`) trong bộ nhớ. Đường C0 (`findByOwnerId`, `findByOwnerIdAndDiagramType`, `findByIsPublicTrue`) cũng chưa truyền `ORDER BY updated_at DESC, id DESC` nhất quán.
2. `GET /api/v1/diagrams/public` (`is_public = TRUE`, sắp theo `updated_at DESC, id DESC`): Không có chỉ mục trên `is_public`, buộc PostgreSQL `Seq Scan` toàn bộ bảng `diagrams` (bao gồm phần lớn sơ đồ riêng tư) rồi mới `Sort`.
3. `GET /api/v1/diagrams/{id}/shares` & `DELETE /api/v1/diagrams/{id}` (`ON DELETE CASCADE` trên `diagram_shares.diagram_id`): Không có chỉ mục trên khóa ngoại `diagram_shares(diagram_id)`, buộc PostgreSQL `Seq Scan` toàn bảng `diagram_shares` mỗi lần liệt kê link chia sẻ hoặc xóa sơ đồ.

Ràng buộc bắt buộc của Phase 1 & 2:
- Không chỉnh sửa các migration đã merge `V1`–`V3` (Flyway kiểm tra checksum); Hibernate `ddl-auto: validate` phải khởi động xanh.
- Giữ nguyên kiến trúc 3 tầng (`ArchitectureTest`), tương thích ngược hoàn toàn với cả hai trạng thái cờ `diagramio.features.list-projection` (`true`/`false`), phân trang và `ON DELETE CASCADE`.

## 2. Bằng chứng & QAS / ASR liên quan (Evidence & Related QAS / ASR)

- **Số liệu Baseline `C0` (`docs/phase2/baseline-c0.md`, `QAS-PERF-02`, `ASR-02`):** Trong lượt S2 số 2, endpoint danh sách public có 243 HTTP 200 (486 câu đọc và 486 câu đếm); truy vấn danh sách theo chủ ghi nhận 842 lần gọi với tổng thời gian thực thi cộng dồn **54.413,38 ms**.
- **Thực đo `EXPLAIN (ANALYZE, BUFFERS)` trên PostgreSQL 15.20 (Testcontainers, `BtreeIndexPlanIntegrationTest`):** Tập dữ liệu 2.500 dòng `diagrams` (80 dòng của `owner_id` mục tiêu, 50 dòng `is_public = TRUE` ~2%), 2.500 dòng `diagram_shares` (5 dòng cho `diagram_id` mục tiêu), đã chạy `VACUUM ANALYZE`, **không tắt `enable_seqscan`**:

| Truy vấn mục tiêu | Trước (`V1`) | Sau (`V4`) | Chênh lệch chính |
|---|---|---|---|
| `diagrams WHERE owner_id = ? ORDER BY updated_at DESC, id DESC LIMIT 20` | `Bitmap Index Scan` (`idx_diagrams_owner`) -> `Bitmap Heap Scan` (80 dòng) -> `Sort (top-N heapsort, 30kB)` · cost `70.14..70.19` · `shared hit=4` · `0.088 ms` | `Index Scan` (`idx_diagrams_owner_updated_at`, dừng ở 20 dòng, không `Sort`) · cost `0.28..49.63` · `shared hit=4` · `0.061 ms` | Bỏ bước `Sort` và không quét thừa các dòng ngoài trang |
| `diagrams WHERE owner_id = ? AND diagram_type = 'UML' ORDER BY updated_at DESC, id DESC LIMIT 20` | `Bitmap Index Scan` (`idx_diagrams_owner`) -> `Bitmap Heap Scan` (`Rows Removed by Filter: 40`) -> `Sort (quicksort, 30kB)` · cost `69.27..69.32` · `shared hit=4` · `0.091 ms` | `Index Scan` (`idx_diagrams_owner_type_updated_at`, `Rows Removed by Filter: 0`, không `Sort`) · cost `0.28..62.68` · `shared hit=4` · `0.115 ms` | Bỏ lọc dư trên heap và bỏ bước `Sort` |
| `diagrams WHERE is_public = TRUE ORDER BY updated_at DESC, id DESC LIMIT 20` | `Seq Scan on diagrams` (`Rows Removed by Filter: 2450`) -> `Sort (top-N heapsort, 30kB)` · cost `85.33..85.38` · `shared hit=59` · `0.127 ms` | `Index Scan` (`idx_diagrams_public_updated_at`, không `Seq Scan`, không `Sort`) · cost `0.14..29.96` · `shared hit=3` · `0.018 ms` | Giảm **94,9%** buffer hit (`59 -> 3`), bỏ `Seq Scan` & `Sort` |
| `diagram_shares WHERE diagram_id = ?` | `Seq Scan on diagram_shares` (`Rows Removed by Filter: 2495`) · cost `0.00..75.25` · `shared hit=44` · `0.100 ms` | `Bitmap Index Scan` (`idx_diagram_shares_diagram_id`) -> `Bitmap Heap Scan` (`Heap Blocks: exact=1`) · cost `4.32..19.32` · `shared hit=3` · `0.030 ms` | Giảm **93,2%** buffer hit (`44 -> 3`), bỏ `Seq Scan` |

## 3. Phương án được chọn (Decision Outcome / Chosen Option)

Áp dụng mẫu **Index Table** (Azure Cloud Design Patterns) và chiến thuật **Reduce Computational Overhead** (SEI) tại tầng dữ liệu & `infrastructure`:

1. **Flyway migration `src/main/resources/db/migration/V4__add_btree_indexes.sql`** (giữ nguyên tuyệt đối `V1`–`V3`):
   - `CREATE INDEX idx_diagrams_owner_updated_at ON diagrams (owner_id, updated_at DESC, id DESC);`
   - `CREATE INDEX idx_diagrams_owner_type_updated_at ON diagrams (owner_id, diagram_type, updated_at DESC, id DESC);`
   - `CREATE INDEX idx_diagrams_public_updated_at ON diagrams (updated_at DESC, id DESC) WHERE is_public = TRUE;`
   - `CREATE INDEX idx_diagram_shares_diagram_id ON diagram_shares (diagram_id);`
   - `DROP INDEX IF EXISTS idx_diagrams_owner;` (vì `owner_id` là leftmost prefix của `idx_diagrams_owner_updated_at`, giữ lại sẽ gây trùng lặp ghi không cần thiết).
2. **Tầng `infrastructure` (`DiagramJpaRepository`, `DiagramRepositoryAdapter`):**
   - Áp dụng `Sort.by(Sort.Order.desc("updatedAt"), Sort.Order.desc("id"))` cho các truy vấn danh sách `findByOwnerId` và `findPublicDiagrams` trên đường C0 để thứ tự trả về đồng nhất và bám đúng chiều B-tree index.
   - Tách truy vấn JPQL động có điều kiện `(:diagramType is null or ...)` ở `findSummaryPageByOwnerId` / `countSummariesByOwnerId` thành 4 cặp truy vấn tường minh theo từng tổ hợp `(diagramType, title)` để PostgreSQL planner dùng trực tiếp `idx_diagrams_owner_updated_at` hoặc `idx_diagrams_owner_type_updated_at` ổn định kể cả sau khi chuyển sang generic plan.
3. **Phạm vi 3 tầng:** Không thay đổi `api` hay `domain`; ranh giới ArchUnit giữ nguyên. Không đánh index B-tree trên cột `data` (`JSONB` tới 2 MB).

## 4. Các phương án đã cân nhắc nhưng loại (Considered & Rejected Alternatives)

### Phương án A: Tạo B-tree index đầy đủ `(is_public, updated_at DESC, id DESC)` thay cho Partial Index
- **Mô tả ngắn:** Đánh index toàn bảng trên cột boolean `is_public` kèm khóa sắp xếp cho mọi dòng của `diagrams`.
- **Lý do loại:** Phần lớn sơ đồ trong hệ thống là riêng tư (`is_public = FALSE`). Index đầy đủ vẫn phải cấp phát trang chỉ mục và cập nhật B-tree mỗi khi tạo/cập nhật sơ đồ riêng tư, trong khi không có truy vấn nghiệp vụ nào cần liệt kê toàn bộ sơ đồ `is_public = FALSE` trên toàn hệ thống. Partial Index `WHERE is_public = TRUE` giữ kích thước index nhỏ và triệt tiêu chi phí cập nhật index cho sơ đồ riêng tư.

### Phương án B: Giữ `idx_diagrams_owner` song song hoặc đánh B-tree index trên cột `data` (`JSONB`)
- **Mô tả ngắn:** Chỉ thêm các index mới mà không xóa `idx_diagrams_owner`, hoặc cân nhắc index thêm cột `data`.
- **Lý do loại:** B-tree trên `(owner_id)` là tiền tố trái hoàn toàn của `(owner_id, updated_at DESC, id DESC)`, nên giữ cả hai chỉ làm tăng chi phí ghi cho mọi `INSERT`/`UPDATE`/`DELETE` trên `diagrams` và giảm khả năng HOT update mà không đem lại lợi ích đọc nào. Cột `data` có kích thước tới 2 MB vượt giới hạn kích thước tuple B-tree của PostgreSQL và không phục vụ điều kiện lọc hay sắp xếp.

### Phương án C: Giữ một câu JPQL động duy nhất với `(:diagramType is null or d.diagramType = :diagramType)`
- **Mô tả ngắn:** Giữ nguyên cấu trúc một method JPQL duy nhất trong `DiagramJpaRepository` và chỉ thêm index ở DB.
- **Lý do loại:** Với predicate `(:diagramType is null or ...)`, khi driver JDBC chuyển sang generic plan (sau `prepareThreshold`), PostgreSQL không biết trước `:diagramType` có `NULL` hay không nên khó chọn `idx_diagrams_owner_type_updated_at` tối ưu. Tách thành 4 cặp truy vấn tường minh trong `DiagramJpaRepository` giúp mỗi nhánh có kế hoạch thực thi cố định và khớp chính xác với index tương ứng.

## 5. Hệ quả & Đánh đổi (Consequences & Trade-offs)

### Tích cực (Benefits)
- Loại bỏ `Seq Scan` trên `diagrams` (cho public list) và `diagram_shares` (cho tra cứu theo `diagram_id` và `ON DELETE CASCADE`), đưa độ phức tạp tìm kiếm/sắp xếp từ $O(N)$ về $O(\log N)$.
- Loại bỏ bước `Sort` phụ (`top-N heapsort` / `quicksort`) khi đọc danh sách sơ đồ theo chủ sở hữu hoặc công khai.
- Thống nhất thứ tự sắp xếp `updated_at DESC, id DESC` trên cả hai nhánh cờ `listProjection` (`true` và `false`).

### Tiêu cực & Đánh đổi (Costs, Risks & Mitigations)
- **Đánh đổi:** Mọi thao tác `INSERT`, `DELETE` và `UPDATE` (đặc biệt khi cập nhật `updated_at`, `diagram_type` hoặc `is_public`) trên `diagrams` phải cập nhật 2–3 cây B-tree thay vì 1 cây như `V1`; bảng `diagram_shares` thêm 1 cây B-tree khi tạo/xóa link. Các index mới cũng tiêu tốn thêm dung lượng đĩa và RAM buffer.
- **Biện pháp giảm thiểu:** Dùng Partial Index `WHERE is_public = TRUE` để bỏ qua sơ đồ riêng tư; xóa bỏ `idx_diagrams_owner` dư thừa; tuyệt đối không đánh index trên cột `data` (`JSONB`).

## 6. Cách kiểm chứng & Tiêu chí nghiệm thu (Verification & Compliance)

- **Kiểm thử tự động:**
  - `BtreeIndexPlanIntegrationTest` (PostgreSQL Testcontainers, 2.500 dòng `diagrams`, 2.500 dòng `diagram_shares`, `VACUUM ANALYZE`, không tắt `enable_seqscan`): kiểm tra `EXPLAIN (ANALYZE, BUFFERS)` dùng đúng 4 index mới, 0 `Seq Scan`, 0 `Sort Key`, `idx_diagrams_owner` đã được xóa và không có index nào trên `data`.
  - `JpaRepositoriesIntegrationTest`: kiểm chứng thứ tự `updated_at DESC, id DESC` trên cả đường legacy và đường summary projection với đủ 4 tổ hợp lọc `(diagramType, title)`, cùng `ON DELETE CASCADE` sang `diagram_shares`.
  - Trọn bộ `./mvnw test` gồm `ArchitectureTest`, E2E Phase 1, `ListProjectionEnabledE2eTest`, `ListProjectionDisabledE2eTest` và `SqlCountBaselineTest`.
- **Đo kiểm định lượng:** Đối chiếu kế hoạch `EXPLAIN (ANALYZE, BUFFERS)` trước/sau (mục 2) và kiểm tra lại trong đợt benchmark tổng hợp kịch bản `S2` (Issue `#26`).
