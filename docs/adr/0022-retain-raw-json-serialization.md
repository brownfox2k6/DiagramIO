# ADR-0022: Giữ đường ghi raw JSON hiện tại cho phản hồi sơ đồ

- **Trạng thái:** Proposed
- **Ngày:** 2026-12-09
- **Người đề xuất / Track:** Nhóm DiagramIO trong Issue #30 / Track 1 — Data
- **QAS / ASR liên quan:** `QAS-PERF-01`, `QAS-PERF-03`, `ASR-01`
- **Ticket liên quan:** [#30](https://github.com/brownfox2k6/DiagramIO/issues/30)

## 1. Bối cảnh & Vấn đề

Issue #30 khảo sát chiến thuật *Reduce Computational Overhead* cho thuộc tính chất lượng **Performance**. Mục tiêu là giảm CPU, allocation và áp lực GC khi ghi phản hồi chứa dữ liệu sơ đồ lớn. Hợp đồng Phase 1 yêu cầu `data` là JSON object, giữ giá trị, UTF-8 và hành vi phản hồi hiện hữu.

Cả bốn DTO Phase 1 — [DiagramResponse](../../src/main/java/com/diagramio/api/diagram/dto/DiagramResponse.java), [SharedDiagramResponse](../../src/main/java/com/diagramio/api/share/dto/SharedDiagramResponse.java), [DiagramVersionResponse](../../src/main/java/com/diagramio/api/version/dto/DiagramVersionResponse.java) và [RestoreVersionResponse](../../src/main/java/com/diagramio/api/version/dto/RestoreVersionResponse.java) — đã dùng `@JsonRawValue`. `String` là kiểu trong DTO Java. Trên HTTP, Jackson ghi `data` thành JSON object qua `RawSerializer` và `writeRawValue(String)`. Đường UTF-8 hiện tại mã hóa theo từng đoạn bằng buffer có thể tái sử dụng. [DiagramData.fromStorage()](../../src/main/java/com/diagramio/domain/diagram/DiagramData.java) bọc chuỗi đọc về mà không parse lại. Chi phí được khảo sát nằm ở bước ghi và mã hóa sau khi đã nhận được JSON dạng text.

Seam thử nghiệm nằm ở thuộc tính DTO tại tầng API. Hợp đồng HTTP là interface kiểm chứng, gồm metadata và `backupVersion` lồng nhau. Kiến trúc giữ hướng phụ thuộc `api → domain ← infrastructure` với `config` lắp ghép. Validation `DiagramData.of()`, converter chỉ đọc, giới hạn request body và các lớp bảo mật hiện hành của #22 tiếp tục được áp dụng ở đường vào. Dữ liệu legacy tiếp tục đọc được theo ngữ nghĩa của `fromStorage()`. [ADR-0001](0001-layered-modular-monolith-api-gateway-shared-redis.md) · [ADR-0020](0020-http-request-body-limits.md) · [ArchitectureTest](../../src/test/java/com/diagramio/ArchitectureTest.java)

## 2. Bằng chứng & QAS / ASR liên quan

- **QAS-PERF-01** đặt mục tiêu giảm ít nhất 30% CPU serialize JSON trên workload đại diện và giữ các bất biến nghiệp vụ. **ASR-01** yêu cầu tránh nạp, truyền và xử lý JSONB thừa. **QAS-PERF-03** đánh giá p95 S3 ở cấp HTTP và áp dụng cho cả nhóm chiến thuật đọc nóng. Microbenchmark chỉ đo đóng góp tiềm năng của đường ghi. [Yêu cầu kiến trúc Phase 2](../phase2/README.md)
- Baseline lịch sử tại `9b92baa` ghi nhận `UTF8JsonGenerator._writeRawSegment` trong profile S3. Hai đợt prototype dùng base `58da677` cộng với mã thử nghiệm, mỗi đợt có baseline A riêng. [Baseline lịch sử](../phase2/baseline-c0.md) · [Profile S3](../../benchmarks/c0/S3-MMpYPV/run-2/cpu-profile-summary.json)

### Phương pháp thực nghiệm

Hai đợt đo dùng Windows 11 x64, Intel Core i7-11850H, 16 CPU logic JVM nhìn thấy, Temurin OpenJDK `21.0.13.1+2`, Spring Boot `3.4.5`, Jackson `2.18.3`, G1GC và heap `-Xms256m -Xmx256m`. Mỗi biến thể có ba JVM độc lập. Mỗi workload có ba batch warm-up và năm batch đo, 96 op/batch cho payload lớn và 12.000 op/batch cho payload nhỏ. Thứ tự các biến thể được luân phiên giữa các fork.

Mỗi đợt giữ cùng fixture, mapper Boot, DTO và sink đếm byte. Mix-in test-only chỉ thay đường ghi trường `data` của biến thể thử nghiệm. Harness dùng `MappingJackson2HttpMessageConverter` trên đường `UTF8JsonGenerator`, kiểm byte parity trước vùng đo và tính cả chi phí kiểm surrogate, encode, cấp phát, copy, ghi và flush trong vùng đo. Thu thread CPU time, wall-clock time, thread allocation, throughput của harness và GC count/time toàn JVM trong các batch. Tổng allocation là lượng byte cấp phát trong cửa sổ đo, còn live heap là lượng bộ nhớ còn sống. Op/s của harness chỉ mô tả hiệu năng converter với counting sink. [Phương pháp và hiện vật](../../benchmarks/issue30/README.md)

Ma trận có payload nhỏ và dữ liệu 0,5 / 1 / 2 MiB theo byte UTF-8 cho ASCII thuần, tiếng Việt và hỗn hợp. Đợt A/D thêm fixture UML gần seed gồm node, edge và một label tiếng Việt kèm emoji mỗi 32 node thường. Byte thuộc các ký tự ngoài ASCII lần lượt là 364 / 728 / 1.456, khoảng **0,0694%** ở cả ba kích thước. Đây là các fixture tổng hợp chưa có trọng số từ production.

### Kết quả

Tỷ lệ giảm CPU dùng `100 × (CPU_A − CPU_ứng_viên) / CPU_A` với A của **cùng đợt, cùng nhóm và cùng kích thước**. Bảng ghi khoảng phần trăm trên ba kích thước lớn. Số âm là regression.

| Đợt | Ứng viên | ASCII thuần | Tiếng Việt | Hỗn hợp | Gần seed |
|---|---|---:|---:|---:|---:|
| A/B/C | B | −125,37% đến −77,78% | −126,09% đến −82,69% | −173,68% đến −146,91% | — |
| A/B/C | C | +81,82% đến +83,33% | −108,70% đến −78,85% | −157,89% đến −142,50% | — |
| A/D | D | +90,91% đến +92,16% | −117,65% đến −94,12% | −171,43% đến −163,33% | −16,67% đến −7,14% |

Ở 2 MiB, mỗi ô ghi **CPU µs/op · allocation byte/op · op/s · GC lần/ms**. Số liệu là trung vị giữa ba fork, làm tròn cho bảng. GC dùng tổng trên năm batch đo mỗi fork. Hai CSV tổng hợp lưu cả wall time, output byte/op và min–max.

| Đợt và nhóm | A trong cùng đợt | B | C hoặc D |
|---|---|---|---|
| A/B/C · ASCII | 2.181,0 · 1.816 · 436 · 0/0 | 4.915,4 · 4.299.424 · 198 · 19/36 | C · 390,6 · 2.099.032 · 2.125 · 19/24 |
| A/B/C · Tiếng Việt | 2.864,6 · 1.816 · 341 · 0/0 | 6.412,8 · 4.299.424 · 150 · 18/35 | C · 5.794,3 · 7.723.760 · 159 · 60/95 |
| A/B/C · Hỗn hợp | 2.636,7 · 2.210 · 378 · 0/0 | 6.510,4 · 4.299.802 · 142 · 18/32 | C · 6.738,3 · 8.260.290 · 142 · 60/89 |
| A/D · ASCII | 1.660,2 · 1.816 · 596 · 0/0 | — | D · 130,2 · 18.568 · 6.685 · 0/0 |
| A/D · Tiếng Việt | 2.246,1 · 1.816 · 442 · 0/0 | — | D · 4.882,8 · 34.984 · 199 · 0/0 |
| A/D · Hỗn hợp | 1.888,0 · 1.816 · 525 · 0/0 | — | D · 5.013,0 · 43.216 · 199 · 1/1 |
| A/D · Gần seed | 1.562,5 · 2.210 · 650 · 0/0 | — | D · 1.822,9 · 18.938 · 551 · 0/0 |

B và C dựng mảng UTF-8 cỡ payload và có thể cấp thêm mảng trung gian. D dùng scratch 8 KiB byte và cửa sổ 4.096 đơn vị UTF-16. Các mảng độ dài chính xác cho khối gần đầy được tái sử dụng trong một operation, còn khối cuối có thể cần một bản sao. Kích thước mảng bị chặn theo khối, trong khi tổng allocation/op vẫn cao hơn C0. D còn có chi phí kiểm surrogate, chép vào cửa sổ và mã hóa Unicode. Microbenchmark chưa phân bổ CPU riêng cho từng thao tác. [CSV A/B/C](../../benchmarks/issue30/abc/summary.csv) · [CSV A/D](../../benchmarks/issue30/ad/summary.csv) · [ChunkedUtf8](../../src/test/java/com/diagramio/issue30/ChunkedUtf8.java)

Các prototype ghi cùng byte UTF-8 với A cho cùng DTO và fixture hợp lệ. Đợt A/B/C pass **24/24** ca. Tập kiểm thử cuối pass **44/44** ca, gồm JSON object và metadata của bốn DTO, độ sâu legacy, biên Unicode, fallback và lỗi I/O. [Correctness A/B/C](../../benchmarks/issue30/abc/green-correctness.txt) · [Correctness cuối](../../benchmarks/issue30/ad/green-correctness.txt)

## 3. Phương án được chọn

**A — Giữ C0.** Đề xuất giữ module ghi phản hồi hiện hành và converter Jackson. Đường này đã tránh parse lại JSON và tái sử dụng buffer, đồng thời giữ chi phí thấp hơn B/C/D trên các fixture có Unicode. Phương án A bảo toàn hợp đồng Phase 1, quyền truy cập, validation của #22 và cách đọc dữ liệu legacy. Bước này chỉ bổ sung tài liệu và bằng chứng thực nghiệm.

*Reduce Computational Overhead* là chiến thuật đã khảo sát. Chưa áp dụng pattern mới vào production. Feature Flag OFF/ON và đường production tối ưu trong yêu cầu ban đầu vẫn chưa được triển khai vì chưa có ứng viên đạt tiêu chí để bật. `DiagramData` và validation hiện có giữ nguyên.

## 4. Các phương án đã cân nhắc nhưng loại

- **B — `SerializedString`.** Ghi raw qua `writeRawValue(SerializableString)` bảo toàn vị trí JSON value. Một instance mới mỗi op phải mã hóa và có thể gộp các đoạn byte trước khi ghi. B tốn CPU và allocation hơn A ở cả chín cấu hình lớn.
- **C — JDK UTF-8 toàn payload.** `String.getBytes(UTF_8)` cho lợi ích CPU lớn trên ASCII thuần, đồng thời cấp mảng byte cỡ payload. Với Unicode, cấp phát tăng mạnh và CPU regression. Kiểm surrogate trước khi ghi và fallback về C0 bảo toàn hành vi lỗi. Chi phí này đã tính vào phép đo.
- **D — Chunked UTF-8.** Dùng `CharsetEncoder` và buffer giới hạn, ghi khối đầu bằng `writeRawValue(SerializableString)` rồi nối các khối bằng `writeRaw(SerializableString)`. D tránh mảng cỡ toàn payload lớn và giảm CPU với ASCII thuần. D tăng allocation so với C0, cần kiểm soát vòng đời buffer và ranh giới surrogate, đồng thời regression với tiếng Việt, hỗn hợp và gần seed.
- **E — Adaptive ASCII Fast Path, tạm hoãn.** Ứng viên nghiên cứu có thể phân loại payload lớn trước khi ghi, dùng đường tối ưu cho ASCII thuần và fallback về C0 cho Unicode. E chưa có implementation hay benchmark. Payload gần như toàn ASCII nhưng chứa một ký tự Unicode vẫn đi fallback nếu E chỉ nhận ASCII thuần. Nếu ký tự đó ở cuối, việc phân loại có thể đọc gần hết payload trước khi C0 ghi. Kết quả của D trên ASCII chưa đo chi phí này và chưa chứng minh E đạt QAS.

## 5. Hệ quả & Đánh đổi

Giữ A bảo toàn JSON contract, security và validation, đồng thời tránh đưa thêm allocation/GC, regression Unicode hoặc độ phức tạp serializer vào production. Bằng chứng đã lưu giúp lần sau kiểm tra giả thuyết mới dựa trên cùng hợp đồng và tránh lặp lại các biến thể đã đo.

Lợi thế ASCII của D vẫn chưa được khai thác. Chưa chứng minh giảm ít nhất 30% CPU serialize JSON trên workload đại diện, chưa đo HTTP p95 OFF/ON, và chưa hoàn thành đường production tối ưu của #30. Giữ C0 duy trì baseline.

## 6. Cách kiểm chứng & Tiêu chí nghiệm thu

Bằng chứng hiện có xác nhận correctness ở seam ghi response và các đánh đổi của prototype. Số liệu được tái tính từ từng batch và dùng A riêng của từng đợt. Issue #30 vẫn cần trưởng nhóm duyệt quyết định phạm vi trước khi chốt. [Hướng dẫn tái lập và hiện vật](../../benchmarks/issue30/README.md)

Chỉ xem xét lại E khi có đủ các điều kiện sau.

1. Xác định tỷ trọng response có `data` ASCII thuần theo kích thước payload, và tỷ trọng CPU serialize của nhóm đó trong C0.
2. Thống nhất ngân sách allocation/response và GC có thể chấp nhận.
3. Đo toàn bộ chi phí phân loại, fast path và fallback. Bao phủ Unicode xuất hiện sớm, giữa và gần cuối payload.
4. Đo OFF/ON từ cùng build, môi trường và workload. Đánh giá ngưỡng QAS-PERF-01 trên workload đại diện đã thống nhất trước khi đo.
5. Bảo toàn JSON contract và security. Nếu tích hợp ứng viên sau này, chạy HTTP benchmark S3 và các regression test cần thiết cho DTO, auth, ETag/Gzip, `ArchitectureTest` và guardrail của #22.
