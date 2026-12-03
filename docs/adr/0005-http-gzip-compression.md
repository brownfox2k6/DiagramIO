# ADR-0005: Nén phản hồi HTTP JSON bằng Gzip

- **Trạng thái:** Proposed
- **Ngày:** 2026-12-04
- **Người đề xuất / Track:** Track 2 — HTTP & Gateway
- **QAS / ASR liên quan:** `QAS-PERF-03`, `ASR-03`
- **Ticket liên quan:** [#16](https://github.com/brownfox2k6/DiagramIO/issues/16), [#18](https://github.com/brownfox2k6/DiagramIO/issues/18), [#26](https://github.com/brownfox2k6/DiagramIO/issues/26)

---

## 1. Bối cảnh & Vấn đề (Context & Problem Statement)

Phase 1 truyền phản hồi JSON dưới dạng chưa nén. Khi người dùng đọc sơ đồ, các trường trong `nodes` và `edges` lặp lại nhiều lần và có thể chiếm phần lớn số byte truyền. Issue #16 giảm dung lượng truyền với client chấp nhận Gzip, đồng thời giữ hợp đồng HTTP và quyền truy cập hiện tại. Cờ mặc định tắt để dùng cùng bản build khi so sánh với `C0`.

## 2. Bằng chứng & QAS / ASR liên quan (Evidence & Related QAS / ASR)

- `QAS-PERF-03` thuộc thuộc tính chất lượng **Performance**. Phần nghiệm thu của #16 yêu cầu giảm ít nhất 65% số byte truyền với sơ đồ JSON lớn. `ASR-03` yêu cầu giảm chi phí đọc lặp và truyền tải HTTP. Các chỉ tiêu cache, `304` và p95 toàn kịch bản S3 cần phép đo riêng. [Tài liệu Phase 2](../phase2/README.md)
- Fixture E2E đọc cùng một sơ đồ từ PostgreSQL qua cổng HTTP thật. Lượt review cuối đo body trước nén **220.939 byte**, sau nén **7.954 byte**, giảm **96,40%**. Lượt trước đo **7.956 byte** sau nén. Phép đo đếm byte body, không tính header hoặc khung truyền HTTP. Đây là kết quả trên fixture E2E, chưa có số liệu CPU, latency, throughput hay p95 của hệ thống trên Kaggle.

## 3. Phương án được chọn (Decision Outcome / Chosen Option)

- Áp dụng chiến thuật **Increase Resource Efficiency** bằng HTTP Gzip native của embedded Tomcat 10.1.40 trên Spring Boot 3.4.5. Tomcat xử lý thương lượng `Accept-Encoding` và nén `application/json`, `application/problem+json` với ngưỡng mặc định `2048B`.
- Spring MVC có thể flush JSON khi `Content-Length` chưa được xác định. Tomcat 10.1.40 bỏ qua phép so ngưỡng trong trường hợp này, nên ngay cả phản hồi health 31 byte cũng từng bị nén. Khi bật cờ, filter ở tầng `config` dùng lại bộ đệm servlet để đếm byte của JSON hữu hạn. Nếu body kết thúc dưới ngưỡng, filter đặt `Content-Length` trước commit. Khi đạt ngưỡng, Tomcat tiếp tục xử lý luồng và nén nếu client chấp nhận. Jackson serialize một lần. Streaming, `HEAD` và các phản hồi đã có độ dài giữ đường xử lý có sẵn. Với stream chưa biết độ dài, Tomcat vẫn có thể nén khi client chấp nhận Gzip. Đệm stream để áp ngưỡng sẽ trì hoãn lần flush đầu tiên. [Tài liệu HTTP Connector của Tomcat](https://tomcat.apache.org/tomcat-10.1-doc/config/http.html#Standard_Implementation)
- Cấu hình bật nén theo thứ tự `DIAGRAMIO_FEATURES_GZIP` → `FEATURE_GZIP` → `false`. Cả hai tên biến đều dẫn tới `diagramio.features.gzip`, nguồn cấu hình của `FeatureFlags.gzip()` và `server.compression.enabled`. Dùng `GZIP_MIN_RESPONSE_SIZE` để đổi ngưỡng, ví dụ `4096B`. Compose truyền cờ đã phân giải và ngưỡng vào container. Khi thay đổi biến môi trường, khởi động lại app hoặc tạo lại container để áp dụng.
- Để rollback hoặc chạy `C0`, đặt cờ hiệu lực thành `false`. Nếu đã đặt `DIAGRAMIO_FEATURES_GZIP`, tắt trực tiếp biến đó hoặc bỏ nó rồi đặt `FEATURE_GZIP=false`. `SERVER_COMPRESSION_ENABLED` ghi đè độc lập lên cấu hình native và có thể làm Tomcat khác trạng thái cờ. Vận hành và ablation dùng hai biến cờ nêu trên, đồng thời bỏ override riêng này.

## 4. Các phương án đã cân nhắc nhưng loại (Considered & Rejected Alternatives)

- **Chỉ cấu hình nén native:** Ít mã nhất nhưng E2E đã xác nhận Tomcat nén ba phản hồi JSON dưới ngưỡng khi thiếu `Content-Length`.
- **Đệm toàn bộ phản hồi hoặc tự nén ở ứng dụng:** Biết trước độ dài nhưng tăng bộ nhớ theo tổng kích thước payload và số request đồng thời. Tự nén còn lặp lại việc Tomcat xử lý thương lượng encoding và ghi body gzip.
- **Chỉ nén tại Nginx:** Phù hợp khi đã có gateway. Ở #16, app cần hỗ trợ triển khai độc lập và đo ablation qua cổng trực tiếp trước khi #18 cung cấp gateway.

## 5. Hệ quả & Đánh đổi (Consequences & Trade-offs)

- **Băng thông và độ trễ:** Body nhỏ hơn giảm số byte truyền. Mạng chậm có thể hưởng lợi về độ trễ. Khi CPU là nút thắt, chi phí nén có thể làm tăng độ trễ.
- **CPU và bộ nhớ:** Tomcat thực hiện nén. Filter chỉ thêm thao tác đếm byte, kiểm tra header và giữ lần flush của JSON hữu hạn dưới ngưỡng. Mỗi request có trạng thái riêng, và các request không dùng chung bộ đếm hay body. Ngưỡng 2 KiB nằm trong đệm mặc định 8 KiB của Tomcat. Với ngưỡng cao hơn, bộ đệm servlet đủ điều kiện có thể tăng ngay đến ngưỡng cấu hình từ lần ghi byte đầu tiên, kể cả khi body cuối cùng nhỏ. Chi phí bộ nhớ tăng theo số request đồng thời cần đệm lớn. Tomcat có thể giữ lại bộ đệm đã mở rộng để tái sử dụng. Giữ ngưỡng gần mặc định trừ khi có kết quả đo tải để chọn giá trị khác.
- **Gateway Offloading ở #18:** Khi Nginx nén tại biên, đặt cờ hiệu lực ở app thành `false` và bỏ `SERVER_COMPRESSION_ENABLED` để mỗi phản hồi chỉ được nén ở một tầng. Khi đo ablation trực tiếp app ở #26, bật cờ hiệu lực ở app và gửi tải thẳng vào cổng app để đo riêng phần Gzip.

## 6. Cách kiểm chứng & Tiêu chí nghiệm thu (Verification & Compliance)

- `FeatureConfigTest` kiểm tra mặc định, thứ tự ưu tiên hai biến, ngưỡng và MIME trong cấu hình Spring Boot.
- E2E `RANDOM_PORT` với embedded Tomcat và PostgreSQL Testcontainers kiểm tra thương lượng encoding, `Vary`, cờ tắt, health và sơ đồ dưới ngưỡng, biên ngưỡng tùy chỉnh với cả độ dài khai báo và JSON do Jackson ghi, quyền truy cập, phản hồi rỗng, `HEAD`, `204`, `304`, streaming và phản hồi đồng thời. Body sau giải nén khớp từng byte với GET thường và giữ nguyên JSON Unicode đã lưu.
- Lượt chạy `mvnw.cmd -B package` sau review ghi nhận **526 PASS, 0 FAIL, 0 SKIP**, so với **523 PASS** trước ba ca kiểm tra bổ sung. Kết quả **96,40%** trên fixture vượt ngưỡng **65%** của #16. Mục tiêu p95 tổng thể của `QAS-PERF-03` cần benchmark S3 theo kế hoạch #26.
