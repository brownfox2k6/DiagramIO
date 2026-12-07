# ADR-0020: Giới hạn HTTP request body và cấu trúc JSON

- **Trạng thái:** Proposed
- **Ngày:** 2026-12-08
- **Người đề xuất / Track:** Track 3 — Security, Resiliency & Guardrails
- **QAS / ASR liên quan:** `QAS-SEC-02`, `ASR-04`
- **Ticket liên quan:** `#22`

---

## 1. Bối cảnh & Vấn đề (Context & Problem Statement)

Ở Phase 1, Spring MVC đã đọc và deserialize request PUT trước khi `DiagramData.of()` kiểm tra kích thước. Jackson có thể cấp phát bộ nhớ để dựng cây JSON trước khi Domain từ chối dữ liệu quá cỡ. Issue #22 bổ sung lớp phòng vệ trước deserialization và giới hạn độ phức tạp khi parse.

Giới hạn HTTP áp dụng cho toàn body, gồm cả các trường bao quanh `data`, whitespace và biểu diễn escape trên đường truyền. Giới hạn Domain áp dụng cho JSON của riêng `data` sau khi MVC deserialize và controller serialize lại `JsonNode`.

## 2. Bằng chứng & QAS / ASR liên quan (Evidence & Related QAS / ASR)

`ASR-04` yêu cầu chặn sớm payload và JSON độc hại. `QAS-SEC-02` đưa body chunked quá cỡ và JSON lồng sâu vào kịch bản Defense-in-Depth, đồng thời ghi payload trên 2 MB trả `413`. Cách diễn đạt ngưỡng của QAS cần được thống nhất với hợp đồng hai lớp đã triển khai. [Yêu cầu kiến trúc Phase 2](../phase2/README.md)

Baseline `C0` không ghi nhận `413` trong 12 lượt S1–S4. Kết quả đó mô tả workload baseline. Kiểm chứng giới hạn body và độ sâu dùng các ca kiểm thử riêng. [Baseline C0](../phase2/baseline-c0.md)

## 3. Phương án được chọn (Decision Outcome / Chosen Option)

- **HTTP.** `RequestSizeLimitFilter` áp dụng cho `application/json` và `application/*+json` dưới `/api/v1/**` theo quy tắc `MediaType.includes()` của converter Jackson MVC. Filter bỏ qua `OPTIONS`. Trần mặc định là 3 MiB (`3145728` byte), bind qua `diagramio.security.max-request-body-bytes`, có thể ghi đè bằng `DIAGRAMIO_MAX_REQUEST_BODY_BYTES`.
- **Đọc trước có giới hạn.** Filter từ chối ngay nếu `Content-Length` vượt trần. Với các request còn lại, reader đếm byte body thực tế theo khối tối đa 8 KiB, kể cả khi Tomcat nhận request chunked. Tại đúng trần, reader đọc thêm một lần để phân biệt EOF với byte vượt đầu tiên. Với body hợp lệ, request wrapper phát lại nguyên byte từ các khối đã giữ.
- **Thứ tự và phản hồi.** Filter đăng ký cho `REQUEST` sau Spring Security và CORS, trước Spring MVC. Khi bật Gzip, wrapper response của Gzip chạy trước Security. Filter ghi `ErrorResponse` JSON UTF-8 và dùng cơ chế đánh dấu JSON có sẵn của Gzip, giữ các header đã được thiết lập.
- **Jackson MVC.** Converter chỉ đọc dùng bản sao `ObjectMapper` với `JsonFactory` riêng. `maxNestingDepth` là giá trị nhỏ hơn giữa 200 và giới hạn nguồn, tính cả root envelope. `maxStringLength` là giá trị nhỏ hơn giữa trần HTTP đã cấu hình và giới hạn chuỗi nguồn, tính theo đơn vị chuỗi của Jackson. Converter gốc tiếp tục serialize response.
- **Domain.** `DiagramData.of()` kiểm tra tối đa 2 MiB (`2097152` byte UTF-8) trước khi parse và kiểm tra root object cùng hai mảng `nodes`, `edges`. Mapper riêng của Domain áp trần nesting 200 và string length `MAX_BYTES`, đồng thời giữ giới hạn nguồn nếu nghiêm ngặt hơn. `fromStorage()` tiếp tục bọc chuỗi đã lưu mà không parse lại.

| Điều kiện | Phản hồi |
|---|---|
| Body trong phạm vi filter vượt 3 MiB ở cấu hình mặc định | `413 Payload Too Large` với `ErrorResponse` |
| `data` vượt 2 MiB UTF-8 nhưng body trong trần HTTP | `400` với `data must not exceed 2 MB` |
| JSON sai cú pháp hoặc quá sâu, body trong trần HTTP | `400` qua xử lý lỗi hiện có |
| Request vào endpoint được bảo vệ thiếu xác thực | Spring Security có thể trả `401` trước khi filter đọc body |

**Chiến thuật SEI và mẫu thiết kế.** Áp dụng *Limit Exposure* và *Validate Input* theo Defense-in-Depth. Filter làm Gatekeeper trong ứng dụng và Servlet request wrapper phát lại body đã kiểm tra. Guardrail hiện được áp dụng khi ứng dụng chạy và có property điều chỉnh trần.

## 4. Các phương án đã cân nhắc nhưng loại (Considered & Rejected Alternatives)

- **Chỉ dựa vào `Content-Length`.** Từ chối sớm với độ dài khai báo vượt trần. Request chunked cần kiểm tra byte thực tế.
- **Chỉ kiểm tra tại Domain.** Giữ invariant 2 MiB gần nghiệp vụ. Lần parse MVC và cấp phát cây JSON đã diễn ra trước đó.
- **Chỉ dựa vào Nginx Gatekeeper.** Có thể giảm tải tại biên. Luồng gọi app trực tiếp vẫn cần guardrail và các giới hạn parser tại ứng dụng.
- **Đếm byte trong lúc Jackson parse.** Giảm nhu cầu giữ body thô. Jackson có thể đã cấp phát cây hoặc báo lỗi cú pháp trước khi đọc tới byte vượt trần.

Đọc trước có giới hạn kết hợp các lớp validation cho phép quyết định `413` trước deserialization với cả fixed-length và chunked. Đổi lại, request hợp lệ phải được đọc hết và giữ trong bộ nhớ trước khi MVC bắt đầu parse.

## 5. Hệ quả & Đánh đổi (Consequences & Trade-offs)

- Trần giới hạn số byte body giữ lại theo từng request, ngoài overhead của các khối và bản sao tạm của khối cuối. Jackson tiếp tục cấp phát khi parse, và đường PUT còn serialize rồi parse lại `data` để kiểm tra Domain. Nhiều request gần trần đồng thời hoặc trần cấu hình quá lớn có thể gây áp lực heap.
- Đọc đồng bộ giữ servlet thread trong khi client upload. Giới hạn byte không đặt deadline tổng cho upload. Với request rất lớn bị từ chối sớm, `maxSwallowSize` của Tomcat có thể ảnh hưởng việc client nhận đầy đủ `413` và JSON khi vẫn còn dữ liệu chưa đọc.
- Dữ liệu Phase 1 tiếp tục đọc được qua `fromStorage()`. Khi gửi lại để cập nhật, dữ liệu phải qua constraints hiện hành. Whitespace hoặc escaping cũng có thể đẩy body qua trần HTTP dù `data` sau chuẩn hóa vẫn dưới trần Domain.

## 6. Cách kiểm chứng & Tiêu chí nghiệm thu (Verification & Compliance)

- **Unit và kiến trúc.** `BoundedRequestBodyReaderTest`, `ReplayableRequestBodyWrapperTest`, `RequestSizeLimitFilterTest`, `JacksonReadConstraintsConfigTest`, `DiagramDataTest` và `ArchitectureTest` kiểm tra đọc theo byte, replay, nhận diện JSON, giới hạn mapper, invariant Domain và ranh giới tầng.
- **HTTP E2E.** `RequestBodyLimitE2eTest` và `RequestBodyLimitCrossCuttingE2eTest` chạy trên Embedded Tomcat với PostgreSQL Testcontainers. Các ca bao phủ fixed-length, chunked, biên 2 MiB và 3 MiB, override 256 KiB, JSON sâu hoặc sai cú pháp, `ErrorResponse`, CORS, Security và Gzip.
- **Các lần kiểm thử trước.** Full regression trước hai thay đổi cuối đạt 829/829. Lần chạy sau thay đổi filter đạt 62/62. Lần chạy sau thay đổi Jackson đạt 32/32. Cả ba lần có 0 failures, 0 errors và 0 skipped. `CrossCuttingE2eTest` đạt 23/23 trong lần kiểm chứng riêng. Các lần chạy có ca trùng nhau nên số lượt được ghi riêng.
- **Full regression trước tích hợp main.** `.\mvnw.cmd test` đạt 838/838, với 0 failures, 0 errors và 0 skipped. Maven báo `BUILD SUCCESS` sau 02:52, kết thúc lúc `2026-12-08T01:51:20+07:00`.
- **Full regression sau tích hợp main.** 872 test, 0 failures, 0 errors và 0 skipped. Maven báo `BUILD SUCCESS` sau 04:03 phút, kết thúc lúc `2026-12-08T02:36:43+07:00`.
- **Full regression sau khi tích hợp #20 và #21.** 881 test, 0 failures, 0 errors và 0 skipped. Maven báo `BUILD SUCCESS` sau 04:22 phút, kết thúc lúc `2026-12-08T02:53:51+07:00`.
- **Docker Compose.** `docker compose config --quiet` thành công. Cấu hình truyền `3145728` byte theo mặc định và `262144` byte khi ghi đè. Ứng dụng khởi động thành công qua Compose, và app, PostgreSQL, Redis đều báo `healthy`.
- **OpenAPI.** Lần kiểm chứng trước tích hợp xuất thành công tài liệu từ app chạy qua Compose và xác nhận 10 response HTTP `413` dùng schema `ErrorResponse`. [OpenAPI](../openapi.yaml)
- **Kiểm chứng tải còn mở.** Chưa có kết quả benchmark tải cho guardrail này hoặc số đo heap và servlet thread dưới tải đồng thời gần trần hay upload chậm.

### Các quyết định đang mở

1. Thống nhất cách diễn đạt `QAS-SEC-02` về payload trên 2 MB trả `413` với trần HTTP 3 MiB, invariant Domain 2 MiB và `400` cho dữ liệu không hợp lệ.
2. Xác định #22 có cần Feature Flag riêng cho ablation của #26 hay không.
3. Chốt cách tái lập `C0` bằng SHA lịch sử hoặc bằng cùng artifact với các cờ đã tắt. [Baseline C0](../phase2/baseline-c0.md)
4. Đối chiếu trần body và hợp đồng phản hồi của Nginx Gatekeeper #18 với app. [Kiến trúc Phase 2](../phase2/README.md)
5. Xác định ngưỡng cấu hình tối đa phù hợp với ngân sách heap và mức đồng thời của deployment.
