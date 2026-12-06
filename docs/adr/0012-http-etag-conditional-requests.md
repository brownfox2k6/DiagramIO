# ADR-0012: Hỗ trợ HTTP Conditional Request (`ETag` / `If-None-Match` -> `304 Not Modified`)

- **Trạng thái:** Proposed
- **Ngày:** 2026-12-07
- **Người đề xuất / Track:** Track 2 — HTTP & Gateway
- **QAS / ASR liên quan:** `QAS-PERF-03`, `ASR-03`
- **Ticket liên quan:** [#15](https://github.com/brownfox2k6/DiagramIO/issues/15)

---

## 1. Bối cảnh & Vấn đề (Context & Problem Statement)

Ở Baseline `C0`, mọi lần client (canvas đang mở hoặc polling) gọi `GET /api/v1/diagrams/{id}` hoặc `GET /api/v1/shares/{token}` cho một sơ đồ chưa hề thay đổi, server vẫn phải chuyển đổi `Diagram` / `SharedDiagramView` sang JSON response và truyền toàn bộ payload `data` (tới `2 MB`) qua mạng.

Việc đưa vào cơ chế HTTP Conditional Request phải bảo toàn nghiêm ngặt các bất biến của Phase 1 & 2:
1. **Kiểm quyền trước khi trả `304`:** Tuyệt đối không được rò rỉ trạng thái `304 Not Modified` cho người dùng đã mất quyền (`401`/`403`) hoặc link chia sẻ/sơ đồ đã bị thu hồi/xóa (`404`), kể cả khi client gửi lại đúng `ETag` cũ hoặc `*`.
2. **Nhạy với mọi thay đổi hiển thị:** `ETag` phải thay đổi ngay khi sơ đồ tăng `version` (qua `PUT` hoặc `restore`), đổi trạng thái công khai `isPublic`, hoặc đổi `shareRole` (`edit` <-> `view`) đối với endpoint chia sẻ.
3. **Tương thích ngược `C0`:** Khi `FeatureFlags.etag() == false` hoặc client không gửi `If-None-Match`, phản hồi giữ nguyên 100% hành vi Phase 1 (`200 OK`, không gắn `ETag` khi cờ tắt).

## 2. Bằng chứng & QAS / ASR liên quan (Evidence & Related QAS / ASR)

- **QAS-PERF-03 / ASR-03:** Áp dụng chiến thuật *Manage Event Arrival / Reduce Demand (Conditional Request)* — loại bỏ chi phí serialize và truyền tải mạng 2 MB JSON trên các lượt đọc lặp lại khi dữ liệu chưa đổi (`304 Not Modified`, body `0 byte`).
- **Thực chứng kiểm thử (`ConditionalRequestSupportTest`, `ConditionalRequestControllerTest`, `EtagConditionalRequestE2eTest`):**
  - `ConditionalRequestSupportTest`: xác minh khi `etag=true` và `If-None-Match` khớp, `ConditionalRequestSupport.respond` trả `304` + `ETag` với body rỗng và **không** gọi `Supplier` tạo DTO response (`bodySupplier` không chạy); hỗ trợ đầy đủ ETag chính xác, weak prefix `W/`, danh sách phân tách dấu phẩy, và `*`.
  - `EtagConditionalRequestE2eTest` (Testcontainers PostgreSQL): chứng minh `ETag` thay đổi sau `PUT`, `isPublic` toggle, `restore`, và `PATCH /shares/{shareId}` (`edit -> view`); các client bị thu hồi quyền hoặc thu hồi token luôn nhận `401`/`403`/`404` ngay cả khi gửi lại `ETag` hợp lệ cũ hoặc `*`.

## 3. Phương án được chọn (Decision Outcome / Chosen Option)

Đặt helper dùng chung `ConditionalRequestSupport` ở tầng `api`, tiêm `FeatureFlags` vào `DiagramController` và `PublicShareController`:

1. **Cấu trúc `ETag` suy dẫn từ metadata nghiệp vụ:**
   - `GET /api/v1/diagrams/{id}`: `"d-<id>-v<version>-<pub|priv>"`.
   - `GET /api/v1/shares/{token}`: `"s-<diagramId>-v<version>-<pub|priv>-<role>"` (gồm cả `share.role` `view`/`edit` để đổi quyền link làm đổi `ETag` ngay lập tức).
2. **Thứ tự thực thi bắt buộc (Authorize-before-304):**
   - Controller luôn gọi `diagramService.getDiagramById(id, caller)` hoặc `shareService.getDiagramByShareToken(token)` **trước tiên** (nếu không đủ quyền hoặc đã xóa/thu hồi thì văng `401`/`403`/`404` ngay tại `GlobalExceptionHandler`).
   - Chỉ sau khi nạp và kiểm quyền thành công mới gọi `ConditionalRequestSupport.respond(featureFlags, ifNoneMatch, etag, bodySupplier)`.
3. **So khớp chuẩn HTTP (`If-None-Match`) & Tắt bật theo cờ:**
   - Khi `featureFlags.etag() == false`: trả thẳng `ResponseEntity.ok(bodySupplier.get())`, không gắn `ETag` và bỏ qua `If-None-Match`.
   - Khi `featureFlags.etag() == true`: phân tách danh sách ETag ngoài dấu ngoặc kép, chuẩn hóa prefix `W/` (weak comparison theo RFC 9110 cho `If-None-Match`) và `*`. Khớp -> `304 Not Modified` kèm `ETag` và body rỗng; không khớp -> `200 OK` kèm `ETag` và JSON chuẩn Phase 1.

## 4. Các phương án đã cân nhắc nhưng loại (Considered & Rejected Alternatives)

### Phương án A: Băm MD5 / SHA-256 trên toàn bộ chuỗi JSON response (hoặc `ShallowEtagHeaderFilter`)
- **Mô tả ngắn:** Serialize `DiagramResponse` / `SharedDiagramResponse` (tới `2 MB` JSON) rồi băm nội dung để sinh `ETag`.
- **Lý do loại:** Tốn CPU để tính hash trên 2 MB JSON ở mọi request đọc, và nếu dùng filter kiểu `ShallowEtagHeaderFilter` thì server vẫn phải thực hiện toàn bộ bước map DTO và Jackson serialize 2 MB vào buffer bộ nhớ trước khi bỏ đi khi trả `304`. Vì mọi thay đổi dữ liệu và hiển thị của sơ đồ trong DiagramIO đều bắt buộc làm tăng `version` (hoặc đổi `isPublic` / `shareRole`), suy dẫn `ETag` trực tiếp từ metadata giúp chi phí sinh `ETag` gần như bằng `0` và bỏ qua hoàn toàn bước tạo DTO/serialize khi `304`.

### Phương án B: Kiểm tra `If-None-Match` ở Servlet Filter trước Controller / Domain Service
- **Mô tả ngắn:** Lưu ánh xạ hoặc so khớp `If-None-Match` ở tầng filter trước khi đi vào controller.
- **Lý do loại:** Rủi ro vi phạm nghiêm trọng bảo mật: người dùng đã bị thu hồi quyền hoặc token bị thu hồi có thể nhận `304 Not Modified` (rò rỉ thông tin sơ đồ còn tồn tại và không thay đổi) thay vì `401`/`403`/`404`. Đưa vào controller sau lời gọi `diagramService`/`shareService` bảo đảm 100% kiểm quyền trước khi so khớp `ETag`.

## 5. Hệ quả & Đánh đổi (Consequences & Trade-offs)

### Tích cực (Benefits)
- Loại bỏ hoàn toàn băng thông truyền tải payload JSON (tới `2 MB`) và chi phí Jackson serialization khi client đọc lại sơ đồ không đổi (`304 Not Modified`, `0 byte` body).
- Bảo toàn 100% kiểm quyền `DiagramAccess` / thu hồi share link trước khi trả `304`.
- Kết hợp tự nhiên với Redis Cache-Aside (`#13`, `#14`): khi cả `readCache` và `etag` bật, request `304` vừa `0` query DB `data` vừa `0` serialize JSON trả mạng.

### Tiêu cực & Đánh đổi (Costs, Risks & Mitigations)
- **Đánh đổi:** `ETag` suy dẫn từ `id`, `version`, `isPublic`, `shareRole` giả định mọi thay đổi đối với trạng thái trả về của sơ đồ đều phải làm thay đổi ít nhất một trong các trường này. Nếu tương lai thêm trường hiển thị mới thay đổi mà không tăng `version` (ví dụ sửa `title` không qua `updateDiagram` tăng `@Version`), `ETag` sẽ không tự đổi.
- **Biện pháp giảm thiểu:** Hiện tại mọi mutation trên `Diagram` (`updateDiagram` dùng `@Version`, `restore` tăng `version`) đều tăng `version`; ghi rõ bất biến này trong ADR và có test E2E bao phủ `PUT`, `isPublic`, `restore` và `PATCH /shares/{shareId}`.

## 6. Cách kiểm chứng & Tiêu chí nghiệm thu (Verification & Compliance)

- **Kiểm thử tự động:**
  - `ConditionalRequestSupportTest`: kiểm tra định dạng ETag, parser `If-None-Match` (exact, `W/`, comma-list, `*`), bỏ qua `bodySupplier` khi `304`, và hành vi khi `etag=false`.
  - `ConditionalRequestControllerTest`, `DiagramControllerTest`, `DiagramShareControllerTest`: MockMvc kiểm tra bật/tắt cờ `etag`, thứ tự kiểm quyền trước `304` (`401`/`403`/`404`), và đổi `ETag` khi đổi `shareRole`.
  - `EtagConditionalRequestE2eTest` (Testcontainers PostgreSQL): kiểm tra E2E đầy đủ cho `PUT`, `isPublic`, `restore`, `PATCH /shares/{shareId}`, từ chối `304` cho caller mất quyền/token bị thu hồi, và xác minh `/v3/api-docs`.
  - Toàn bộ suite Java 21 + Testcontainers (`ArchitectureTest`, `DiagramE2eTest`, `ShareE2eTest`, `CrossCuttingE2eTest` đều xanh).
- **Tài liệu API:** Cập nhật annotation OpenAPI trong `DiagramController`, `PublicShareController` và đồng bộ `docs/openapi.yaml`.
