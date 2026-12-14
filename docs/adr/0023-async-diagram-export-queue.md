# ADR-0023: Hàng đợi xuất sơ đồ và worker riêng

- **Trạng thái:** Accepted
- **Ngày:** Cần xác nhận ngày quyết định.
- **Người đề xuất / Track:** Cần xác nhận người đề xuất — Stretch & Gate Final.
- **QAS / ASR liên quan:** Cần xác nhận mã áp dụng cho #28.
- **Ticket liên quan:** [#28](https://github.com/brownfox2k6/DiagramIO/issues/28)

---

## 1. Bối cảnh & Vấn đề (Context & Problem Statement)

Xuất sơ đồ nặng trong request HTTP giữ luồng Tomcat và có thể làm tăng p95 của API đọc/sửa. Ứng dụng đã dùng PostgreSQL làm nguồn dữ liệu chính và Redis cho cache/rate limit. Định dạng xuất Phase 2 gồm JSON, SVG và PNG.

## 2. Bằng chứng & QAS / ASR liên quan (Evidence & Related QAS / ASR)

Kịch bản S5 của #28 so sánh cùng tải đọc/sửa giữa lượt đối chứng và lượt có thêm tải xuất. Ngưỡng p95 tăng tối đa 20% cho từng luồng thuộc phép đo S5 của #28. Kết quả Windows và Kaggle được trình bày riêng ở mục 6. [Kịch bản S5](../../loadtest/k6/s5_async_export_isolation.js) · [Báo cáo Kaggle #28](../../benchmarks/issue-28/kaggle-j10eblem/report.md)

[Đặc tả Phase 2](../phase2/README.md) xếp #28 vào Stretch & Gate Final và liên hệ chiến thuật **Introduce Concurrency** với **Queue-Based Load Leveling** và **Competing Consumers** cho tải xuất. Mã QAS/ASR áp dụng trực tiếp cho ADR này cần được nhóm xác nhận.

## 3. Phương án được chọn (Decision Outcome / Chosen Option)

Áp dụng **Queue-Based Load Leveling**. API kiểm tra `Permission.VIEW`, lưu snapshot và tác vụ `PENDING` trong một bản ghi, rồi trả `202 Accepted`. Client poll URL trạng thái và tải tệp bằng URL riêng sau khi tác vụ hoàn thành. Quyền xem được kiểm tra lại ở cả hai bước đọc. Export sử dụng truy vấn token chia sẻ trực tiếp, nên token đã thu hồi không thể lấy quyền từ cache. Tác vụ tạo lúc sơ đồ còn riêng tư áp dụng quyền xem lịch sử nếu sơ đồ được công khai sau đó. Kết quả tải xuống chỉ dành cho request hiện tại với `Cache-Control: no-store`.

Dùng PostgreSQL qua các port `ExportQueuePort` và `ExportJobRepository`. Worker ở profile `export-worker` chạy JVM riêng, tắt web server. Nhiều worker có thể cạnh tranh nhận một tác vụ bằng `FOR UPDATE SKIP LOCKED`. Claim có lease hai phút và số lần thử làm điều kiện ghi kết quả, nên kết quả muộn của worker cũ không ghi đè lần thử mới. Khi kết xuất lỗi, worker thực thi tối đa ba lần, với hai khoảng chờ 2 và 4 giây. Nếu một worker dừng giữa lượt, worker khác có thể nhận lại khi lease hết. Tác vụ đã dùng hết số lần thử chuyển sang `FAILED`. Kết quả được ghi cùng trạng thái `COMPLETED`.

Giới hạn 64 tác vụ trên toàn hệ thống và 4 MiB mỗi kết quả. Mỗi tác vụ chờ giữ một snapshot tối đa 4 MiB, tính theo biểu diễn đã lưu của JSONB. Kết quả tồn tại 10 phút kể từ khi hoàn thành. Tác vụ chưa hoàn thành hết hạn sau 15 phút từ lúc tạo. Worker dọn dữ liệu định kỳ, và xóa sơ đồ sẽ xóa các tác vụ đi kèm. API trả `503` khi hết chỗ. Ứng dụng kiểm tra hạn ở đường truy cập ngay cả giữa hai lượt dọn. PostgreSQL vẫn cần khoảng trống cho WAL, TOAST và vacuum.

PNG và SVG hiển thị vị trí node, liên kết và nhãn UML/ERD cơ bản. Bộ kết xuất giới hạn ảnh PNG tối đa 2.048 pixel mỗi cạnh và giới hạn độ phức tạp sau khi đọc dữ liệu. JSON giữ nguyên cấu trúc dữ liệu và thêm định dạng dễ đọc.

## 4. Các phương án đã cân nhắc nhưng loại (Considered & Rejected Alternatives)

- **Redis Streams:** có consumer groups và cơ chế lấy lại message bị treo. Redis hiện được cấu hình làm cache có thể eviction và không bật persistence. Để dùng như hàng đợi bền vững cần cấu hình riêng và xử lý tính nhất quán khi cập nhật PostgreSQL.
- **RabbitMQ:** có ack/nack và dead-letter queue. Cần thêm dịch vụ cùng cơ chế đồng bộ enqueue với job status trong PostgreSQL, chẳng hạn transactional outbox.

## 5. Hệ quả & Đánh đổi (Consequences & Trade-offs)

- **PostgreSQL:** insert duy nhất giữ enqueue và trạng thái nhất quán, tận dụng hạ tầng có sẵn. Worker chia sẻ PostgreSQL, nên tải DB và p95 của API chính vẫn cần đo. Giới hạn số tác vụ và CPU của worker giúp kiểm soát tải.

Client cần poll, dung lượng tạm có hạn và ảnh export là bản giản lược dành cho backend. Khi cần lưu lâu hoặc tăng tải xuất, có thể thay adapter lưu kết quả và giữ nguyên hợp đồng tra cứu.

## 6. Cách kiểm chứng & Tiêu chí nghiệm thu (Verification & Compliance)

Chạy test API và worker từ `./mvnw test`. Chạy k6 hai lượt với cùng cấu hình API và cùng tải đọc/sửa. Lượt thứ hai thêm tác vụ xuất nặng. Ghi riêng p95 đọc, p95 sửa, tỷ lệ thành công và số lượt bị bỏ. Ngưỡng mặc định của bài k6 là p95 mỗi luồng tăng tối đa 20% so với lượt đối chứng. Đây là ngưỡng của phép đo #28, có thể truyền lại qua môi trường để đối chiếu điều kiện chạy.

[Hướng dẫn benchmark](../../loadtest/README.md)

### Phép đo cục bộ

Chạy trên Windows với API và worker ở hai JVM riêng, PostgreSQL 16.6 và k6 2.4.0. Mỗi lượt kéo dài 60 giây. Lượt hỗn hợp gửi hai lô xuất mỗi 10 giây, mỗi lô gồm ba yêu cầu JSON, SVG và PNG song song, rồi poll và tải từng kết quả.

Lượt đối chứng ở 12 vòng đọc/sửa mỗi giây bị k6 bỏ hai vòng nên không dùng làm đối chứng cho lượt hỗn hợp. Ở tải 8 vòng/giây, kết quả là:

| Lượt | p95 đọc (ms) | p95 sửa (ms) | Vòng bị k6 bỏ | Tác vụ xuất tải được |
| --- | ---: | ---: | ---: | ---: |
| Đối chứng | 147,47 | 212,66 | 0 | — |
| Cùng tải xuất | 625,18 | 266,42 | 2 | 36/36 |

Lượt hỗn hợp có p95 đọc tăng 323,9% và p95 sửa tăng 25,3%. Cả hai vượt ngưỡng 20% của kịch bản. Các vòng đọc/sửa đã thực sự chạy đều thành công.

Trong lần thử lại ở cùng tải, worker được ghim vào một CPU logic và đặt ưu tiên thấp hơn. k6 bỏ hai vòng ngay ở lượt đối chứng, với p95 đọc 480,44 ms và p95 sửa 367,33 ms. Do lượt đối chứng không hợp lệ, kịch bản dừng trước lượt hỗn hợp. Kết quả cục bộ chưa xác nhận tiêu chí ổn định p95 của #28.

### Phép đo Kaggle

Một cặp đo trong cùng phiên Kaggle CPU 4 vCPU, từ gói mã nguồn của nhánh 28-async-diagram-export trên nền commit 6ce3494a070f22f5ce3f6b9e02bbe8ef133ccf10. Mỗi lượt chạy 60 giây ở 8 vòng đọc/sửa mỗi giây. Lượt hỗn hợp thêm 2 lô xuất mỗi 10 giây, mỗi lô gửi đồng thời JSON, SVG và PNG.

| Chỉ số | Đối chứng | Có tải xuất | Thay đổi |
| --- | ---: | ---: | ---: |
| p95 đọc | 9,76 ms | 7,12 ms | -27,02% |
| p95 sửa | 22,37 ms | 19,18 ms | -14,28% |
| Tỷ lệ đọc/sửa thành công | 100% | 100% | — |
| Vòng k6 bỏ | 0 | 0 | — |

Cả 39 tác vụ xuất đều hoàn tất và tải được. Cặp đo Kaggle đạt ngưỡng p95 tăng tối đa 20% cho cả hai luồng. Số liệu chỉ phản ánh điều kiện của cặp đo này. File bằng chứng là `issue28-bench-j10eblem-results.zip`, gồm `baseline.json`, `mixed.json` và `report.md`.

[Báo cáo Kaggle](../../benchmarks/issue-28/kaggle-j10eblem/report.md) · [Đối chứng](../../benchmarks/issue-28/kaggle-j10eblem/baseline.json) · [Tải hỗn hợp](../../benchmarks/issue-28/kaggle-j10eblem/mixed.json)
