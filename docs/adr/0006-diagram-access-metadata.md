# ADR-0006 — Kiểm quyền bằng metadata sơ đồ

- **Trạng thái:** Proposed
- **Ngày:** 2026-12-04
- **Track:** Track 1 — Data
- **QAS / ASR:** `QAS-PERF-02`, `ASR-01`, `ASR-06`
- **Ticket:** [#11](https://github.com/brownfox2k6/DiagramIO/issues/11)

## 1. Bối cảnh & vấn đề

Xóa sơ đồ, quản lý link chia sẻ và đọc lịch sử đều kiểm tra quyền trên sơ đồ. Đường C0 nạp toàn bộ entity cho bước này dù chỉ cần ID, chủ sở hữu và trạng thái công khai.

## 2. Bằng chứng & QAS / ASR liên quan

Lượt S2 số 2 của C0 có 179 lần đọc sơ đồ đầy đủ theo ID, tương ứng 179 request lịch sử phiên bản trong lượt đo. Truy vấn này chọn cả cột JSONB `data`. [SQL của lượt đo](../../benchmarks/c0/S2-5CfCKz/run-2/pg-stat-statements.csv)

## 3. Phương án được chọn

Khi `listProjection` bật, `DiagramAccess.requireAccess` đọc `DiagramMetadata` từ ba cột `id`, `owner_id`, `is_public`. Cả hai đường đọc vẫn dùng cùng logic `Caller` và thứ tự lỗi 404, 401, 403. Khi cờ tắt, các thao tác dùng đường C0. Các thao tác cần nội dung, gồm đọc sơ đồ, cập nhật, lưu snapshot và restore, tiếp tục lấy entity đầy đủ. Đọc chi tiết phiên bản vẫn trả JSONB của snapshot được chọn.

Khi cờ bật, xóa sơ đồ dùng một câu DELETE có điều kiện theo ID và chủ sở hữu. PostgreSQL xóa link và snapshot liên quan bằng các khóa ngoại `ON DELETE CASCADE` hiện có.

## 4. Các phương án đã cân nhắc

Đánh dấu JSONB là lazy vẫn giữ quyền phụ thuộc vào entity và có thể cần bytecode enhancement. Với xóa sơ đồ, `JpaRepository.deleteById` còn có thể đọc lại entity trước khi xóa. Projection tường minh và câu DELETE trực tiếp giúp kiểm chứng hai đường SQL độc lập.

## 5. Hệ quả & đánh đổi

Repository thêm một phép đọc metadata và một phép xóa có điều kiện. Câu DELETE trực tiếp không dùng optimistic locking của JPA. Endpoint xóa không nhận version từ client và phép xóa vẫn ràng buộc chủ sở hữu tại thời điểm ghi. Bước xác thực tồn tại và quyền vẫn nằm ở domain để giữ mã lỗi hiện có.

## 6. Cách kiểm chứng

Chạy `DiagramAccessTest` trên cả hai đường đọc. Dùng PostgreSQL Testcontainers và `StatementInspector` để xác minh câu truy vấn gồm đúng ba cột cho xóa, lịch sử và bốn thao tác quản lý share. Xác minh đường C0 vẫn đọc entity khi cờ tắt và chạy toàn bộ suite ở cả hai trạng thái cờ.

Trong bài đo SQL tự động, bật cờ đưa DELETE sơ đồ từ 3 câu SQL xuống 2 và giảm số SELECT chứa `data` từ 2 xuống 0. GET và POST share giữ số câu SQL và giảm từ 1 SELECT chứa `data` xuống 0. GET danh sách phiên bản giữ 2 câu SQL và giảm từ 2 SELECT chứa `data` xuống 0 nhờ projection của #10 cho bảng phiên bản và projection của #11 cho bảng sơ đồ.
