# ADR-0005 — Projection và phân trang lịch sử phiên bản

- **Trạng thái:** Proposed
- **Ngày:** 2026-12-04
- **Track:** Track 1 — Data
- **QAS / ASR:** `QAS-PERF-02`, `ASR-01`, `ASR-06`
- **Ticket:** [#10](https://github.com/brownfox2k6/DiagramIO/issues/10)

## 1. Bối cảnh & vấn đề

`GET /api/v1/diagrams/{id}/versions` đọc entity đầy đủ và chỉ dùng metadata để trả danh sách. Một lịch sử nhiều snapshot làm tăng dữ liệu JSONB truyền từ PostgreSQL đến JVM dù mảng phản hồi chỉ chứa tóm tắt.

## 2. Bằng chứng & QAS / ASR liên quan

Lượt S2 số 2 của C0 ghi nhận 179 câu SELECT từ `diagram_versions` có cột `data` và trả tổng cộng 537 dòng. Đây là đường đọc cần tối ưu cho QAS-PERF-02. [SQL của lượt đo](../../benchmarks/c0/S2-5CfCKz/run-2/pg-stat-statements.csv)

## 3. Phương án được chọn

Domain dùng `DiagramVersionSummary` thuần Java. Khi `FeatureFlags.listProjection()` bật, truy vấn JPQL lấy đúng sáu cột metadata từ bảng phiên bản theo `version_number DESC`. Khi cờ tắt, danh sách tiếp tục đọc entity để giữ đường đo C0. Cả hai đường dùng cùng kiểm tra `VIEW_HISTORY` và cùng DTO phản hồi.

API giữ mảng JSON đầy đủ nếu thiếu cả hai tham số phân trang. Client muốn phân trang truyền cả `page` (từ 0) và `size` (1–100). Trang trả mảng JSON cùng `X-Total-Count`. Trang vượt cuối trả mảng rỗng cùng tổng số. Thiếu một tham số hoặc giá trị sai trả `400`.

## 4. Các phương án đã cân nhắc

Cấu trúc `PageResponse` sẽ đưa metadata trang vào body, nhưng thay đổi kiểu JSON mà client Phase 1 đang đọc. Phân trang theo cursor tránh một số chi phí offset sâu, nhưng đòi hỏi hợp đồng API mới. Với ticket này, dùng offset và header để giữ cách đọc hiện có.

## 5. Hệ quả & đánh đổi

Truy vấn lịch sử khi bật cờ giảm dữ liệu phải materialize ở tầng persistence. Bước kiểm quyền vẫn dùng `DiagramAccess`, và tối ưu dữ liệu sơ đồ ở bước đó thuộc #11. Trang cần tổng số có thể phát thêm câu `COUNT`. Truy vấn trang và tổng số có thể quan sát hai trạng thái khác nhau nếu có snapshot mới được ghi giữa hai truy vấn.

## 6. Cách kiểm chứng

Chạy MockMvc để kiểm tra mảng, header và cấu trúc lỗi. Chạy E2E qua PostgreSQL Testcontainers với cả hai trạng thái cờ. Với cờ bật, Hibernate `StatementInspector` xác minh SELECT lịch sử gồm đúng sáu cột metadata và bỏ cột `diagram_versions.data` ở cả đường có và không có phân trang. Chạy toàn bộ suite và `ArchitectureTest` ở cả hai trạng thái cờ.
