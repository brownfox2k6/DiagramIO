# ADR-0011: Cache phân giải X-Share-Token trên Redis & Thu hồi, đổi quyền tức thì

- **Trạng thái:** Proposed
- **Ngày:** 2026-12-06
- **Người đề xuất / Track:** Track 2 — Cache & Scale
- **QAS / ASR liên quan:** `QAS-PERF-03`, `QAS-SEC-02`
- **Ticket liên quan:** [#14](https://github.com/brownfox2k6/DiagramIO/issues/14)

---

## 1. Bối cảnh & Vấn đề (Context & Problem Statement)

Ở Baseline `C0`, mọi HTTP request mang header `X-Share-Token: <token>` đều kích hoạt `ShareTokenAuthenticationFilter` → `ShareService.resolveShareToken(token)` → truy vấn PostgreSQL `SELECT ... FROM diagram_shares WHERE share_token = ?`. Tương tự, `GET /api/v1/shares/{token}` lặp lại truy vấn này ở mỗi lượt đọc.

Khi đưa việc phân giải `X-Share-Token` lên Redis để giảm tải PostgreSQL, hệ thống đối mặt trực tiếp với **xung đột giữa Hiệu năng (Performance) và Tính tức thời phân quyền / Bảo mật (Security Immediacy — Bất biến 6)**:
1. **Thu hồi & hạ quyền tức thì xuyên bản sao:** Khi chủ sở hữu gọi `DELETE /diagrams/{id}/shares/{share_id}`, `PATCH /diagrams/{id}/shares/{share_id}` (`edit -> view`), hoặc `DELETE /diagrams/{id}`, link cũ hoặc quyền `edit` cũ không được phép còn hiệu lực ở bất kỳ bản sao `app` nào từ request kế tiếp.
2. **Bảo vệ bí mật token trên Redis & log:** Nếu dùng nguyên văn bearer `shareToken` làm Redis key hoặc log key khi lỗi, lệnh `MONITOR` / dump key Redis hoặc log lỗi có thể làm rò rỉ token chia sẻ.
3. **Chống quét token (Cache Penetration / Token Scanning):** Nếu lưu negative cache không giới hạn cho các token ngẫu nhiên không tồn tại, kẻ tấn công có thể quét hàng loạt token để làm tràn `maxmemory 128mb` và đẩy các token hợp lệ ra khỏi Redis.

## 2. Bằng chứng & QAS / ASR liên quan (Evidence & Related QAS / ASR)

- **QAS-PERF-03:** Giảm truy vấn lặp `SELECT ... FROM diagram_shares` xuống `0` trên các request `X-Share-Token` hợp lệ lặp lại, thay bằng 1 lượt đọc Redis nội bộ (nhanh hơn nhiều so với truy vấn SQL qua HikariCP pool).
- **QAS-SEC-02 (Revoke Access / Bất biến 6):** Thu hồi link hoặc hạ quyền `edit -> view` phải vô hiệu hóa quyền cũ ngay lập tức trên toàn cụm `app`.
- **Thực chứng kiểm thử (`ShareTokenCacheE2eTest`, `RedisShareTokenCacheTest`, `RedisUnavailableFallbackE2eTest`):**
  - Request `X-Share-Token` lặp lại đạt `0` câu `SELECT ... FROM diagram_shares` và tăng `diagramio_cache_requests_total{cache="share_token",result="hit"}`; trong Redis chỉ tồn tại key dạng `diagramio:share-token:<sha256>`, không lộ token gốc.
  - Mô phỏng **2 bộ `ShareService` + `ShareTokenAuthenticationFilter` độc lập** dùng chung 1 Redis Testcontainer: sau khi Instance A gọi `updateShareRole(EDIT -> VIEW)` hoặc `revokeShare`, Instance B lập tức trả `403` cho thao tác sửa hoặc `null`/`404`/`401` cho token bị thu hồi.
  - `DELETE /diagrams/{id}` thu hồi toàn bộ token liên kết qua Redis `SET` `diagramio:diagram-shares:<diagramId>`; 10 token giả liên tiếp không tạo thêm bất kỳ key nào trong `diagramio:share-token:*`; và khi Redis mất kết nối, `GET`/`PUT`/`PATCH`/`DELETE` dùng `X-Share-Token` vẫn rơi về PostgreSQL với `0` lỗi `500`.

## 3. Phương án được chọn (Decision Outcome / Chosen Option)

Áp dụng **Cache-Aside tập trung trên Redis dùng chung** cho `ShareTokenCache` (điều khiển bởi `FeatureFlags.shareTokenCache()`), kết hợp chiến thuật **Revoke Access** qua xóa khóa sau commit:

1. **Băm SHA-256 cho khóa token & TTL ngắn:**
   - Khi `shareTokenCache == true`, `ShareService.resolveShareToken` và `ShareService.getDiagramByShareToken` kiểm tra `ShareTokenCache` trước khi gọi `ShareRepository`.
   - `RedisShareTokenCache` băm `SHA-256` token để tạo khóa `diagramio:share-token:<sha256>` với TTL cấu hình được (`DIAGRAMIO_CACHE_SHARE_TOKEN_TTL_SECONDS`, mặc định `300s`).
   - Đồng thời ghi `<sha256>` vào Redis `SET` `diagramio:diagram-shares:<diagramId>` (TTL `shareTokenTtl + 1m`) để tra ngược tất cả token của một sơ đồ khi cần thu hồi hàng loạt.
2. **Thu hồi tức thì sau commit tại mọi điểm ghi/xóa:**
   - `ShareService.revokeShare`: lấy `shareToken` trước khi xóa DB, sau khi `deleteById` thành công gọi `shareTokenCache.evict(token)`.
   - `ShareService.updateShareRole`: sau khi `updateRole` cập nhật thành công trên DB, gọi `shareTokenCache.evict(token)`.
   - `DiagramService.deleteDiagram`: sau khi xóa sơ đồ, gọi `shareTokenCache.evictByDiagramId(diagramId)` để xóa đồng thời `diagramio:diagram-shares:<diagramId>` và mọi khóa `diagramio:share-token:<sha256>` thuộc sơ đồ đó.
   - Ở tầng hạ tầng, `RedisJsonCacheSupport.runAfterCommitOrNow` trì hoãn lệnh `DEL` tới callback `afterCommit` nếu đang ở trong transaction Spring đang hoạt động (tránh xóa sai khi rollback), và tuyệt đối không log `rawKey` khi lỗi.
3. **Không negative-cache token không hợp lệ & Graceful Degradation:**
   - Chỉ gọi `shareTokenCache.put` khi `shareRepository.findByShareToken` trả về bản ghi hợp lệ; token sai/ngẫu nhiên không được ghi vào Redis.
   - Mọi lỗi Redis đều được bắt trong `RedisShareTokenCache` / `RedisJsonCacheSupport`, tăng metric `result="error"` và fallback về PostgreSQL (`Optional.empty()`).

## 4. Các phương án đã cân nhắc nhưng loại (Considered & Rejected Alternatives)

### Phương án A: Cache L1 cục bộ trên từng JVM (Caffeine) cho `X-Share-Token`
- **Mô tả ngắn:** Lưu ánh xạ `token -> (diagramId, shareRole)` trong bộ nhớ heap của từng instance `app`.
- **Lý do loại:** Tốc độ tra cứu nhanh nhất nhưng phá vỡ Bất biến 6 trên cụm nhiều bản sao: khi chủ sở hữu thu hồi hoặc hạ quyền trên Instance A, Instance B vẫn tiếp tục chấp nhận token hoặc quyền `edit` cũ cho tới khi hết TTL cục bộ (hoặc phụ thuộc Redis Pub/Sub vốn có độ trễ và rủi ro mất gói tin). Redis tập trung tuy tốn 1 lượt gọi mạng nội bộ (~0.3–0.5 ms) nhưng đảm bảo tính tức thời xuyên bản sao ngay sau khi xóa.

### Phương án B: Dựa hoàn toàn vào TTL ngắn mà không xóa tường minh (Passive Expiry Only)
- **Mô tả ngắn:** Cache token với TTL ngắn (ví dụ 30–60 giây) và không gọi `evict` trong `revokeShare` / `updateShareRole` / `deleteDiagram`.
- **Lý do loại:** Tạo cửa sổ lỗ hổng phân quyền kéo dài suốt thời gian TTL còn lại — kẻ bị thu hồi vẫn đọc/sửa được sơ đồ sau khi chủ sở hữu đã nhấn thu hồi, vi phạm trực tiếp `QAS-SEC-02` và Bất biến 6.

### Phương án C: Negative Caching không giới hạn cho token không tồn tại
- **Mô tả ngắn:** Ghi giá trị sentinel (`"NULL"`) vào Redis khi `findByShareToken` trả về rỗng.
- **Lý do loại:** Khi bị tấn công dò token ngẫu nhiên (token scanning), mỗi request sai sẽ sinh một khóa mới trong Redis, nhanh chóng làm đầy `maxmemory 128mb` và đẩy các token/sơ đồ nóng hợp lệ ra khỏi bộ nhớ. Để chống lạm dụng ở biên HTTP, hệ thống dựa vào lớp Rate Limiting (`#19`) thay vì giữ rác trong Redis.

## 5. Hệ quả & Đánh đổi (Consequences & Trade-offs)

### Tích cực (Benefits)
- Triệt tiêu `SELECT ... FROM diagram_shares` trên các request hợp lệ lặp lại có `X-Share-Token` và `GET /shares/{token}`.
- Thu hồi link, hạ quyền `edit -> view`, và xóa sơ đồ có hiệu lực **ngay lập tức trên toàn bộ các bản sao `app`** dùng chung Redis.
- Key Redis được băm `SHA-256`, không lưu plaintext bearer token trên tên key hoặc log lỗi.
- Kháng tấn công làm tràn bộ nhớ Redis qua token ngẫu nhiên.

### Tiêu cực & Đánh đổi (Costs, Risks & Mitigations)
- **Đánh đổi:** Mọi endpoint thao tác chia sẻ/xóa sơ đồ (`revokeShare`, `updateShareRole`, `deleteDiagram`) mang trách nhiệm bảo mật cao — nếu có thêm luồng sửa/xóa `diagram_shares` mới trong tương lai mà quên gọi `evict`, quyền cũ có thể tồn tại tối đa bằng `shareTokenTtl`. Ngoài ra, mỗi lần `resolveShareToken` tốn 1 RTT nội bộ tới Redis (đổi lấy thu hồi xuyên node).
- **Biện pháp giảm thiểu:** Cô lập toàn bộ luồng thu hồi qua `ShareService` và `DiagramService` kèm test đa instance tự động (`ShareTokenCacheE2eTest`), giữ TTL mặc định ngắn (`300s`), và phát hiện lỗi eviction qua log `ERROR` + counter `diagramio_cache_requests_total{cache="share_token",result="error"}`.

## 6. Cách kiểm chứng & Tiêu chí nghiệm thu (Verification & Compliance)

- **Kiểm thử tự động:**
  - `RedisShareTokenCacheTest`: xác minh băm `SHA-256` cho key, quản lý Redis `SET` theo `diagramId`, `evictByDiagramId`, `afterCommit` / rollback, và graceful degradation khi Redis lỗi.
  - `ShareServiceTest` & `DiagramServiceTest`: xác minh hit/miss, không negative-cache token lạ, và thứ tự `evict` / `evictByDiagramId` chỉ chạy sau khi ghi/xóa DB thành công.
  - `ShareTokenCacheE2eTest` (Testcontainers PostgreSQL + Redis): xác nhận `0` câu `SELECT ... FROM diagram_shares` ở request thứ 2, mô phỏng 2 instance độc lập (`ShareService` + `ShareTokenAuthenticationFilter`) dùng chung Redis chứng minh thu hồi/hạ quyền tức thì, `DELETE /diagrams/{id}` thu hồi mọi token, 10 token ngẫu nhiên không ghi vào Redis.
  - `RedisUnavailableFallbackE2eTest`: xác nhận `GET`/`PUT`/`PATCH`/`DELETE` dùng `X-Share-Token` fallback về PostgreSQL bình thường với `0` lỗi `500` và tăng metric `error` khi Redis ngắt kết nối.
  - Toàn bộ suite Java 21 và `ArchitectureTest`.
- **Đo kiểm định lượng:** Theo dõi `diagramio_cache_requests_total{cache="share_token",result="hit|miss|error"}` trên `/actuator/prometheus` và độ trễ/SQL trong đợt benchmark ablation tổng hợp (`#26`).
