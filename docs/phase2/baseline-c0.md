# Baseline C0 trên Kaggle CPU

Ngày 2026-12-01, DiagramIO chạy đủ 12 lượt đo baseline cho S1–S4. S1–S3 không có phản hồi ngoài 2xx và k6 không bỏ lượt. S4 có p95 trung vị của luồng đọc sơ đồ hợp lệ là **1.567,06 ms**, ghi nhận **64 / 29 / 29** lượt bị bỏ, và không có HTTP 500. Kết quả này là mốc Before cho QAS-PERF-01–03, QAS-SEC-01 và lần đo ablation ở [#26](https://github.com/brownfox2k6/DiagramIO/issues/26). [Issue #6](https://github.com/brownfox2k6/DiagramIO/issues/6)

## Môi trường và cách đo

| Hạng mục | Cấu hình đã đo |
| --- | --- |
| Phiên bản app | Commit `9b92baab5499d8ee0a83403dfb63b4a249b49f90`, sau merge bộ tải v2 [#35](https://github.com/brownfox2k6/DiagramIO/pull/35) |
| Máy | Kaggle Notebook CPU, AMD EPYC 7B12, x86_64, KVM, 4 vCPU, 31 GiB RAM |
| Phần mềm | OpenJDK 21.0.12.1, PostgreSQL 16.15, k6 v2.4.0 |
| Topology | k6, một tiến trình Java và PostgreSQL trên cùng notebook. k6 gọi app trực tiếp trên loopback |
| Dữ liệu | Profile `full`, seed `42`. 101 tài khoản, 2.000 sơ đồ (500 public, 1.500 private), 6.000 phiên bản, 1.374 link chia sẻ. JSONB của sơ đồ từ 166.814 đến 1.682.121 byte theo kết quả kiểm tra của seeder |
| Feature flags | `list-projection`, `read-cache`, `share-token-cache`, `etag`, `gzip`, `rate-limiting`, `bcrypt-bulkhead` đều là `false`. Client S3 cũng tắt gửi ETag và yêu cầu Gzip |

Mỗi kịch bản chạy ba lượt, mỗi lượt 60 giây. Trước mỗi lượt, app dừng, database được khôi phục từ cùng một bản sao sau seed, chạy `ANALYZE` rồi khởi động lại app. Warm-up dùng S3 đọc trong 20 giây ở mức 5 lượt lặp/giây. Sau warm-up, bộ đếm `pg_stat_statements` của database benchmark được đặt lại. Lượt chạy thử S3 trước đó nằm ngoài 12 lượt chính thức. JFR được ghi trong các lượt S1, S3 và S4.

| Kịch bản | Mô hình tải | Cấu hình |
| --- | --- | --- |
| S1 | Đóng, tạo/sửa/snapshot/restore/chia sẻ | 4 VU, có xóa sơ đồ sau mỗi vòng nghiệp vụ |
| S2 | Mở, danh sách/tìm kiếm/lịch sử | 20 lượt lặp/giây |
| S3 | Mở, đọc sơ đồ nóng và mở share | 25 lượt lặp/giây |
| S4 | Mở, đọc hợp lệ đồng thời với tải xác thực | 12 lượt lặp hợp lệ/giây và 18 lượt lặp xác thực/giây |

Nhật ký môi trường và dữ liệu đầu vào gồm [SHA](../../benchmarks/c0/commit-sha.txt), [lscpu](../../benchmarks/c0/lscpu.txt), [RAM](../../benchmarks/c0/memory.txt), [phiên bản công cụ](../../benchmarks/c0/tool-versions.txt), [feature flags](../../benchmarks/c0/feature-flags.txt) và [kết quả seeder](../../benchmarks/c0/seed-full.json). Lần đo #26 cần ghi lại model CPU và giữ cùng SHA C0, bộ dữ liệu, cấu hình tải và cách warm-up khi tái lập baseline.

## Kết quả

Các số đo dạng `trung vị [min–max]` được tính từ ba lượt. RPS là tốc độ HTTP phía k6. Tốc độ cấu hình của mô hình mở là số lượt lặp được lên lịch mỗi giây. S1 phát nhiều HTTP request trong mỗi lượt lặp, nên RPS của S1 cần được đọc cùng mô hình tải tương ứng.

| Kịch bản | RPS | p50 (ms) | p95 (ms) | p99 (ms) | Lượt k6 bị bỏ, theo thứ tự chạy |
| --- | ---: | ---: | ---: | ---: | --- |
| S1 | 70,54 [70,37–70,90] | 31,92 [31,18–32,32] | 135,20 [134,43–139,75] | 191,42 [190,49–198,45] | 0 / 0 / 0 |
| S2 | 19,78 [19,77–19,79] | 125,64 [124,59–126,22] | 220,41 [204,86–228,77] | 347,26 [315,07–355,55] | 0 / 0 / 0 |
| S3 | 25,00 [25,00–25,01] | 18,15 [18,07–20,74] | 41,54 [40,43–42,45] | 64,76 [59,76–189,90] | 0 / 0 / 0 |
| S4 | 28,86 [28,31–28,97] | 157,21 [156,06–176,31] | 1.171,61 [1.081,13–2.216,36] | 2.158,49 [2.151,68–3.910,61] | 64 / 29 / 29 |

Riêng luồng hợp lệ S4 có p95 **1.567,06 ms [1.511,95–3.021,52]**. Tổng hợp HTTP dưới đây dùng chênh lệch counter phía app trước/sau, bỏ các request Actuator và tính cả đăng nhập khởi tạo của k6. Số lượt k6 bị bỏ chưa phát HTTP request nên không nằm trong mẫu số.

| Kịch bản | HTTP 200 | HTTP 201 | HTTP 204 | HTTP 401 | Tỷ lệ 401 gộp ba lượt |
| --- | ---: | ---: | ---: | ---: | ---: |
| S1 | 5.580 | 5.568 | 1.856 | 0 | 0% |
| S2 | 3.631 | 0 | 0 | 0 | 0% |
| S3 | 4.502 | 0 | 0 | 0 | 0% |
| S4 | 2.106 | 1.062 | 0 | 2.133 | 40,24% |

Không ghi nhận HTTP 304, 409, 413, 429, 500 hoặc 503 trong 12 lượt. 2.133 phản hồi 401 của S4 đến từ luồng xác thực, gồm đăng nhập sai và refresh token không hợp lệ. Các request đọc sơ đồ hợp lệ mà app nhận được trả 200. Các lượt k6 bị bỏ và độ trễ cao của luồng hợp lệ vẫn cần được giữ riêng khi đối chiếu #26. [Số liệu từng lượt](../../benchmarks/c0/c0-per-run.csv) · [Lượt S4 số 2](../../benchmarks/c0/S4-s0fN5j/run-2/k6-detail.json)

| Kịch bản | CPU Java trung bình (%) | CPU PostgreSQL trung bình (%) | CPU k6 cao nhất (%) | RAM Java / PostgreSQL trung vị (MiB RSS) | HikariCP active / pending ở hai snapshot | HikariCP acquire max (ms) |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| S1 | 158,97 [154,87–159,92] | 52,09 [51,46–53,31] | 128,00 [125,00–130,00] | 662,21 / 616,32 | 0 / 0 | 5,10 [4,20–7,90] |
| S2 | 116,90 [115,48–117,87] | 70,15 [69,11–70,22] | 11,80 [11,80–12,80] | 1.650,21 / 643,37 | 0 / 0 | 6,40 [3,10–8,60] |
| S3 | 110,14 [108,83–114,57] | 13,14 [12,84–13,21] | 25,70 [24,50–29,70] | 508,02 / 549,07 | 0 / 0 | 2,20 [1,60–7,20] |
| S4 | 183,13 [182,75–184,07] | 55,47 [52,87–55,91] | 17,60 [15,80–17,60] | 1.556,53 / 695,53 | 0 / 0 | 1.123,70 [1.100,70–2.403,20] |

CPU dùng `ps %CPU` của runner, với 100% tương ứng khoảng một vCPU. Đây là các mẫu tỷ lệ CPU tính trên thời gian sống của tiến trình. Cả 12 lượt qua kiểm tra CPU k6 của runner. S4 bỏ lượt dù mức CPU cao nhất của k6 chỉ 15,8–17,6% theo cách đo này. K6 có thể bỏ lượt khi VU đang chờ request hoàn tất. Các mẫu hiện có không xác định thời điểm bão hòa toàn bộ máy. Cả ba tiến trình chia sẻ cùng 4 vCPU, và chi phí phát tải S1 cao hơn rõ rệt so với các kịch bản mở. [CSV tổng hợp](../../benchmarks/c0/c0-median-min-max.csv) · [Mẫu tiến trình S4 lượt 2](../../benchmarks/c0/S4-s0fN5j/run-2/process_summary_S4.json)

HikariCP `active` và `pending` chỉ được chụp ở đầu và cuối lượt. Hai snapshot đều bằng 0 vẫn có thể bỏ sót các đợt tăng giữa lượt. `acquire_max` được đọc từ gauge thời gian lấy kết nối tại hai snapshot, đổi từ giây sang ms. S4 ghi nhận đến 2.403,20 ms ở lượt 1, đủ để đưa thời gian chờ lấy kết nối vào phân tích khi chạy lại. [Prometheus trước S4 lượt 1](../../benchmarks/c0/S4-s0fN5j/run-1/prometheus_before_S4.txt) · [Prometheus sau S4 lượt 1](../../benchmarks/c0/S4-s0fN5j/run-1/prometheus_after_S4.txt)

## Nút thắt và ticket liên quan

### S1 — Chở JSONB trên đường ghi và restore

Lượt 2 có **4.944** lần đọc sơ đồ theo ID kèm cột `data`, chiếm **33.095,82 ms** thời gian thực thi SQL cộng dồn. Có **1.236** lần ghi dữ liệu vào bảng version và **1.236** lần cập nhật sơ đồ có cột `data`. JFR của ba lượt có **997–1.036** mẫu thấy Jackson trên stack, phù hợp với chi phí xử lý JSONB lớn ở app. Tổng thời gian SQL gộp được tính qua nhiều kết nối. Số mẫu JFR cho thấy Jackson xuất hiện trong luồng xử lý, nhưng phép trích này chưa tách riêng serialize, deserialize và thời gian CPU. Dùng dấu vết SQL để đối chiếu thay đổi đường ghi ở #29 và hồ sơ Java để đối chiếu thay đổi Jackson ở #30. [SQL S1 lượt 2](../../benchmarks/c0/S1-nf3rU6/run-2/pg-stat-statements.csv) · [JFR S1 lượt 2](../../benchmarks/c0/S1-nf3rU6/run-2/cpu-profile-summary.json) · [#29](https://github.com/brownfox2k6/DiagramIO/issues/29) · [#30](https://github.com/brownfox2k6/DiagramIO/issues/30)

### S2 — Danh sách và tìm kiếm đọc cả cột dữ liệu

Lượt 2 có **243** HTTP 200 trên danh sách public, **486** câu đọc có cột `data` và **486** câu đếm cùng điều kiện. Tỷ lệ tương đương **4 câu SQL mỗi request public** ở lượt này. List theo chủ, tìm theo tiêu đề và lịch sử phiên bản đều có truy vấn chọn `data`. Riêng SQL danh sách theo chủ có **842** lần gọi và **54.413,38 ms** thực thi cộng dồn. Truy vấn tìm kiếm ghi nhận `upper(title) LIKE upper($3)`, song dữ liệu gửi kèm chưa có `EXPLAIN (ANALYZE, BUFFERS)` để xác nhận PostgreSQL chọn Seq Scan hay index scan cho tham số cụ thể. Đối chiếu index ở #7–#8 và việc bỏ cột `data` khỏi danh sách, lịch sử, kiểm quyền ở #9–#11. [SQL S2 lượt 2](../../benchmarks/c0/S2-5CfCKz/run-2/pg-stat-statements.csv) · [HTTP S2 lượt 2](../../benchmarks/c0/S2-5CfCKz/run-2/prometheus_after_S2.txt) · [#7](https://github.com/brownfox2k6/DiagramIO/issues/7) · [#8](https://github.com/brownfox2k6/DiagramIO/issues/8) · [#9](https://github.com/brownfox2k6/DiagramIO/issues/9) · [#10](https://github.com/brownfox2k6/DiagramIO/issues/10) · [#11](https://github.com/brownfox2k6/DiagramIO/issues/11)

### S3 — Lặp truy vấn PostgreSQL khi đọc cùng tập sơ đồ nóng

Tại lượt 2, **1.500 HTTP 200** đi cùng **1.500** lần tìm share token và **1.500** lần đọc sơ đồ đầy đủ. Lượt này ghi nhận 2 shared-block reads cho câu truy vấn sơ đồ, vì vậy số lần gọi SQL lặp thể hiện chi phí đọc và xử lý ngay cả khi dữ liệu phần lớn nằm trong bộ đệm. JFR ghi nhận **28–45** mẫu có Jackson trên stack qua ba lượt. Có **0 phản hồi 304** với ETag và Gzip tắt. Bộ số liệu này chưa có cặp đo kích thước phản hồi nén/chưa nén. Dùng số lần gọi SQL làm mốc cho #12–#14 và dùng cùng tập sơ đồ nóng để đo lại 304 và kích thước tải ở #15–#16. [SQL S3 lượt 2](../../benchmarks/c0/S3-MMpYPV/run-2/pg-stat-statements.csv) · [JFR S3 lượt 2](../../benchmarks/c0/S3-MMpYPV/run-2/cpu-profile-summary.json) · [#12](https://github.com/brownfox2k6/DiagramIO/issues/12) · [#13](https://github.com/brownfox2k6/DiagramIO/issues/13) · [#14](https://github.com/brownfox2k6/DiagramIO/issues/14) · [#15](https://github.com/brownfox2k6/DiagramIO/issues/15) · [#16](https://github.com/brownfox2k6/DiagramIO/issues/16)

### S4 — BCrypt và thời gian chờ khi các luồng tranh tài nguyên

Qua ba lượt, JFR đếm **4.707–4.992** mẫu có BCrypt trên stack và phương thức `BCrypt.key` đứng đầu số mẫu ở leaf frame. Lượt 1 đồng thời có p95 cao nhất cho luồng hợp lệ (**3.021,52 ms**), thời gian lấy kết nối cao nhất (**2.403,20 ms**) và số lượt bỏ nhiều nhất (**64**). Các dấu hiệu này hỗ trợ nhận định rằng chi phí xác thực và thời gian chờ trong app/DB cùng ảnh hưởng API sơ đồ. Không thể quy toàn bộ độ trễ cho BCrypt hoặc kết luận đủ 4 vCPU bão hòa dựa trên các mẫu hiện có. Khi đánh giá #19–#20, so sánh p95 của luồng hợp lệ, lỗi theo mã HTTP và lượt k6 bị bỏ ở cùng tốc độ tải, đồng thời giữ nguyên cấu hình BCrypt. [JFR S4 lượt 1](../../benchmarks/c0/S4-s0fN5j/run-1/cpu-profile-summary.json) · [k6 S4 lượt 1](../../benchmarks/c0/S4-s0fN5j/run-1/k6-detail.json) · [#19](https://github.com/brownfox2k6/DiagramIO/issues/19) · [#20](https://github.com/brownfox2k6/DiagramIO/issues/20)

## Dữ liệu bàn giao

[Dữ liệu từng lượt](../../benchmarks/c0/c0-per-run.csv) và [bảng trung vị/min–max](../../benchmarks/c0/c0-median-min-max.csv) đi kèm JSON k6, CSV tiến trình, snapshot Prometheus, `pg_stat_statements` và kết quả trích mẫu CPU theo từng lượt. Các JSON chi tiết S4 loại bỏ trường `setup_data` chứa token phiên benchmark, giữ nguyên metrics. File JFR gốc được giữ trong notebook Kaggle vì bản ghi có thể chứa cấu hình môi trường. Dữ liệu trong repo là bản trích chỉ gồm số mẫu và tên phương thức.
