# ADR-0004: CQRS-lite Projection cho danh sách sơ đồ

- **Trạng thái:** Proposed
- **Ngày:** 2026-11-30
- **Người đề xuất / Track:** Track 1 — Data
- **QAS / ASR liên quan:** `QAS-PERF-02`, `ASR-01`, `ASR-06`
- **Ticket liên quan:** `#9`

---

## 1. Bối cảnh & Vấn đề (Context & Problem Statement)

Hai endpoint `GET /api/v1/diagrams` và `GET /api/v1/diagrams/public` chỉ trả metadata nhưng đường Phase 1 đọc đầy đủ `DiagramEntity`, bao gồm cột `data` JSONB. Controller gọi tách biệt truy vấn trang và truy vấn tổng số, làm lặp công việc đọc. Việc phân trang cũng chưa có thứ tự ổn định khi nhiều sơ đồ có cùng `updated_at`.

Yêu cầu của Issue #9 là loại bỏ việc đọc JSONB ở các danh sách, giảm còn tối đa hai SQL mỗi request, bảo toàn `PageResponse` và hành vi Phase 1 khi feature flag tắt. Tầng `domain` phải tiếp tục thuần Java; API, quyền sở hữu và các bộ lọc hiện có không thay đổi.

## 2. Bằng chứng & QAS / ASR liên quan (Evidence & Related QAS / ASR)

- Bài đo E2E qua HTTP với PostgreSQL Testcontainers và Hibernate `StatementInspector`, trong một test context xác nhận `listProjection=false`, ghi nhận mỗi endpoint chạy **3 SQL**, trong đó **2 SQL đọc cột `data`**: hai `SELECT` đầy đủ entity và một `COUNT`.
- Cùng phép đo khi `listProjection=true` ghi nhận mỗi endpoint chạy **2 SQL**, gồm một SELECT projection và một `COUNT`; **0 SQL** đọc cột `data`.
- SELECT projection chỉ trả `id`, `title`, `diagram_type`, `version`, `is_public`, `owner_id`, `updated_by`, `created_at`, `updated_at`. Không có `SELECT *`, dữ liệu JSONB hoặc entity đầy đủ.
- Phép đo này cung cấp bằng chứng SQL cho `QAS-PERF-02` và `ASR-01`. Chưa chạy benchmark tải để xác nhận mục tiêu giảm p95; đó không phải kết quả được suy ra từ số câu SQL.

## 3. Phương án được chọn (Decision Outcome / Chosen Option)

Chọn **CQRS-lite trên cùng PostgreSQL**:

- `domain` định nghĩa `DiagramSummary` thuần Java đúng chín trường metadata và `DiagramSummaryPage` chứa items cùng `totalElements`; không có `DiagramData`.
- Khi `FeatureFlags.listProjection()` bật, service gọi repository một lần. Adapter dùng JPQL interface projection cho chín cột metadata, sau đó chạy một count có cùng điều kiện owner/title/type hoặc `is_public`. Thứ tự là `updated_at DESC, id DESC`.
- Khi cờ tắt, service giữ đường Phase 1: đọc `Diagram` qua repository cũ và gọi count cũ; chuyển kết quả thành summary để API tiếp tục dùng một response shape thống nhất.
- Hai endpoint, tham số, xác thực, lọc và JSON `PageResponse<DiagramSummaryResponse>` được giữ nguyên.
- Tactic: **Reduce Computational Overhead**; pattern: **CQRS-lite Read Model Projection**. `FeatureFlags` giữ khả năng ablation theo `ASR-06`.

## 4. Các phương án đã cân nhắc nhưng loại (Considered & Rejected Alternatives)

### Phương án A: Full CQRS với Read Database riêng
- **Mô tả ngắn:** Đồng bộ dữ liệu từ PostgreSQL ghi sang một cơ sở dữ liệu đọc riêng bằng event/CDC.
- **Lý do loại:** Tạo thêm hạ tầng, quy trình đồng bộ và xử lý eventual consistency cho một danh sách cần phản ánh ngay thao tác ghi. Chi phí vận hành và tài nguyên không phù hợp giới hạn 4 vCPU của môi trường benchmark. CQRS-lite đã tách mô hình đọc khỏi entity ghi mà không cần duy trì bản sao dữ liệu độc lập.

### Phương án B: `COUNT(*) OVER()` trong một truy vấn với offset pagination
- **Mô tả ngắn:** Kèm tổng số dòng bằng window function trong SELECT projection để chỉ cần một SQL khi trang có kết quả.
- **Lý do loại:** Khi `OFFSET` vượt tổng số dòng, SELECT không trả hàng nào nên không có hàng mang `totalElements`. Việc bổ sung sentinel/CTE để khắc phục làm tăng độ phức tạp. Một SELECT dữ liệu và một COUNT đơn giản luôn trả tổng kể cả trang rỗng hoặc vượt trang, vẫn đáp ứng giới hạn hai SQL.

### Phương án C: Keyset/Cursor pagination
- **Mô tả ngắn:** Phân trang dựa trên cặp khóa thứ tự `updated_at`, `id` thay vì offset.
- **Lý do loại:** Hữu ích cho offset sâu, nhưng làm thay đổi tham số và semantics phân trang đang được client dùng; đồng thời `PageResponse` vẫn yêu cầu tổng số phần tử. Không cần thay hợp đồng Phase 1 cho mục tiêu hiện tại.

## 5. Hệ quả & Đánh đổi (Consequences & Trade-offs)

### Tích cực (Benefits)
- Không kéo JSONB tới JVM khi lấy danh sách; một request bật flag có tối đa hai SQL.
- Tổng số chính xác vẫn có khi trang rỗng hoặc offset vượt cuối danh sách.
- Thứ tự ổn định khi `updated_at` trùng nhau nhờ khóa phụ `id DESC`.
- Dữ liệu đọc cùng PostgreSQL ghi, không có chi phí đồng bộ bất đồng bộ hoặc độ trễ stale do read replica.
- Cờ tắt giữ đường Phase 1, hỗ trợ so sánh ablation.

### Tiêu cực & Đánh đổi (Costs, Risks & Mitigations)
- Count là câu SQL riêng nên không phải phép đo miễn phí; truy vấn lọc title vẫn giữ cùng semantics `LIKE` không phân biệt hoa thường của Phase 1.
- Hai SELECT riêng có thể quan sát thời điểm commit khác nhau nếu có ghi đồng thời giữa truy vấn trang và count; số phần tử chính xác được bảo đảm cho trạng thái dữ liệu ổn định của request, còn nhất quán snapshot đa câu lệnh không được thêm transaction chỉ để đọc.
- Offset lớn vẫn có chi phí bỏ qua các dòng trước đó. Keyset pagination có thể được xem xét khi có yêu cầu API riêng và benchmark chứng minh nhu cầu.
- JPQL projection bám vào cấu trúc entity hiện tại; chi phí này được giới hạn tại tầng infrastructure, không rò rỉ framework vào domain.

## 6. Cách kiểm chứng & Tiêu chí nghiệm thu (Verification & Compliance)

- Unit test `DiagramServiceTest` kiểm tra nhánh flag false gọi đường Phase 1 và nhánh true dùng repository projection cho cả danh sách chủ sở hữu và danh sách public.
- E2E `ListProjectionEnabledE2eTest` và `ListProjectionDisabledE2eTest` chạy trên PostgreSQL Testcontainers; mỗi test assert trực tiếp giá trị `FeatureFlags.listProjection()` trong Spring context.
- `StatementInspector` ghi toàn bộ SQL trong request. Với flag true, hai endpoint xác minh tối đa hai câu lệnh, không có `SELECT *`, không tham chiếu `data`, và kiểm tra điều kiện lọc/count, trang đầu/cuối/vượt trang, kết quả rỗng, ownership, private/public, thứ tự khi `updated_at` bằng nhau, JSON và dữ liệu mới cập nhật.
- Chạy toàn bộ suite với flag false và true, cùng `ArchitectureTest`. SQL statement thực tế được in trong test log để so sánh.
- Hợp đồng API không đổi, do đó `docs/openapi.yaml` không cần cập nhật.
