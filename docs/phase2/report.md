# Báo cáo đánh giá kiến trúc DiagramIO Phase 2

## 1. Tổng quan và mục tiêu

DiagramIO cung cấp REST API để lưu trữ, chỉnh sửa, chia sẻ và quản lý phiên bản sơ đồ UML, ERD. Phase 2 tập trung giảm chi phí xử lý sơ đồ có payload JSONB lớn, bảo vệ tài nguyên khi có tải xác thực cao và duy trì dịch vụ khi một bản sao ứng dụng dừng. Các cải tiến phải bảo toàn hợp đồng API Phase 1 và các bất biến nghiệp vụ, gồm kiểm quyền tập trung, optimistic locking, khôi phục phiên bản nguyên tử và thu hồi quyền chia sẻ. [Yêu cầu Phase 2](README.md) · [OpenAPI](../openapi.yaml)

Kiến trúc được chọn là **Layered Modular Monolith**. Mỗi bản sao Spring Boot tổ chức mã theo ba tầng API, domain và infrastructure. Nginx Gateway điều phối request tới các bản sao, xử lý nén ở biên trong cấu hình Gateway và cô lập các dịch vụ dữ liệu khỏi cổng công khai. PostgreSQL lưu trạng thái nghiệp vụ và thực hiện các giao dịch cần tính nguyên tử. Redis dùng chung phục vụ cache sơ đồ, cache share token và bộ đếm Rate Limiting. [ADR-0001 về lựa chọn kiến trúc](../adr/0001-layered-modular-monolith-api-gateway-shared-redis.md)

Phạm vi đánh giá gồm bốn nhóm thay đổi.

- Về **hiệu năng**, hệ thống dùng projection, phân trang và chỉ mục B-tree/GIN ở đường đọc danh sách, giảm truyền JSONB trên đường ghi, đồng thời áp dụng cache, ETag và gzip cho dữ liệu đọc lặp.
- Về **bảo mật**, Rate Limiting và BCrypt Bulkhead bảo vệ tài nguyên xác thực. Các thay đổi khác tập trung vào thu hồi quyền chia sẻ, xử lý refresh token replay, giới hạn đầu vào và kiểm tra bí mật khi khởi động production.
- Về **khả dụng và mở rộng**, hệ thống dùng Gateway để định tuyến tới nhiều bản sao ứng dụng không trạng thái, hỗ trợ graceful shutdown và fallback khi Redis gián đoạn.
- Về **triển khai và quan sát**, feature flags điều khiển các chiến thuật, metrics và probes cung cấp dữ liệu giám sát, còn workflow CI định nghĩa các bước kiểm thử hồi quy và kiểm tra đóng gói.

Issue #27 tổng hợp phép so sánh Before/After theo cùng phiên đo, đối chiếu bằng chứng với tám Quality Attribute Scenarios (QAS) xác định ở Issue #1 và ghi rõ giới hạn của mỗi kết luận. Phần đánh giá sử dụng số đo hệ thống, kết quả kiểm thử đã lưu và bằng chứng từ mã nguồn theo đúng phạm vi của từng nguồn. [Lộ trình, bất biến và bảng QAS](README.md) · [Benchmark #26](final-benchmark-issue-26.md)

## 2. Phạm vi, nguồn dữ liệu và phương pháp thực nghiệm

### 2.1. Nguồn dữ liệu

| Nguồn | Phạm vi phép đo | Cách sử dụng trong báo cáo |
| --- | --- | --- |
| **Issue #6** | Baseline lịch sử tại `9b92baa` trên Kaggle CPU, AMD EPYC 7B12, 4 vCPU và 31 GiB RAM. S1–S4 có ba lượt mỗi kịch bản, 60 giây mỗi lượt. | Mô tả các nút thắt ban đầu và độ biến động giữa các lượt. Dùng C0 của #26 làm mốc Before khi tính mức thay đổi của benchmark chính. [Baseline #6](baseline-c0.md) · [Số liệu từng lượt](../../benchmarks/c0/c0-per-run.csv) |
| **Issue #26** | Benchmark chính tại `63c436a`, gồm 28 lượt S1–S4 và một lượt failover S3 riêng. | Đối chiếu Before/After, các biến thể Gateway và phần bằng chứng thực nghiệm của QAS trong cùng phiên Kaggle. [Báo cáo #26](final-benchmark-issue-26.md) · [Tổng hợp từng lượt](../../benchmarks/final/20261212T093045Z/summary.csv) |
| **Issue #28** | Phép đo riêng của Async Export sau #26. Cặp đo Kaggle dùng gói mã nguồn nhánh xuất bất đồng bộ trên nền `6ce3494`, so sánh luồng đọc/sửa có và không có tải xuất. ADR ghi riêng các lượt trên Windows. | Đánh giá tác động của tải xuất trong điều kiện #28. [Cặp đo Kaggle](../../benchmarks/issue-28/kaggle-j10eblem/report.md) · [ADR-0023](../adr/0023-async-diagram-export-queue.md) |
| **Issue #30** | Microbenchmark trên Windows, từ base `58da677` cộng mã thử nghiệm. Phép đo dùng fixture qua Jackson converter và bộ đếm byte. | Giải thích quyết định giữ đường serialize hiện tại. Số đo converter được trình bày riêng với độ trễ HTTP trên Kaggle. [Hiện vật #30](../../benchmarks/issue30/README.md) · [ADR-0022](../adr/0022-retain-raw-json-serialization.md) |

Mã nguồn được dùng để đối chiếu khi lập báo cáo ở HEAD `e012f84`, đã tích hợp Async Export từ #28. Chưa có lần chạy lại đầy đủ S1–S4 trên HEAD này. Các so sánh định lượng chính dùng hai cấu hình trong cùng phiên #26, cùng workload và cùng phương pháp thu thập. Kết quả ở phiên khác được dùng làm bối cảnh lịch sử hoặc bằng chứng cho cơ chế cụ thể. Bằng chứng kiểm thử cục bộ trước bàn giao được ghi riêng tại mục 10.3.

Các đường dẫn **trong bộ hiện vật #26** dưới đây tính từ thư mục `benchmarks/final/20261212T093045Z` của phiên `20261212T093045Z`, SHA `63c436abd0a914b0ca62524b2cc3141e8345d835`. Repository lưu metadata, CSV tổng hợp và một số hiện vật HTTP/failover. Chuỗi mẫu HTTP, số liệu tiến trình, SQL và các snapshot Prometheus đầy đủ nằm trong bộ hiện vật ngoài repository. [SHA phiên đo](../../benchmarks/final/20261212T093045Z/commit.txt) · [Bảng đối chiếu](../../benchmarks/final/20261212T093045Z/comparisons.csv)

### 2.2. Môi trường thực nghiệm

| Thành phần | Cấu hình ghi nhận |
| --- | --- |
| Host | Kaggle Notebook CPU x86_64, Intel Xeon @ 2,20 GHz, 4 vCPU, 31 GiB RAM |
| Java | OpenJDK 21.0.12.1 |
| PostgreSQL | 16.16 |
| Redis | 7.0.15 |
| Nginx | 1.24.0 |
| k6 | 2.4.0 |
| Python điều phối | 3.13.18 |

Docker không khả dụng trong phiên đo. App chạy từ JAR trong một hoặc hai JVM. PostgreSQL, Redis, Nginx ở các lượt Gateway và k6 chạy dưới dạng tiến trình trên cùng host. k6 gửi request qua loopback tới cổng app hoặc cổng Nginx, tùy cấu hình. JVM thứ hai của Gateway-N dùng chung ngân sách CPU, RAM và tài nguyên dữ liệu với JVM thứ nhất. [CPU](../../benchmarks/final/20261212T093045Z/lscpu.txt) · [RAM](../../benchmarks/final/20261212T093045Z/memory.txt) · [Phiên bản công cụ và `JAR_SHA256`](../../benchmarks/final/20261212T093045Z/tool-versions.json) · [Môi trường #26](final-benchmark-issue-26.md)

### 2.3. Phương pháp kiểm soát benchmark

1. **Dữ liệu đầu vào.** Báo cáo phiên #26 ghi dataset `full` với seed `42`. Theo tài liệu seeder, profile này dự kiến sinh 100 tài khoản, 2.000 sơ đồ và 6.000 phiên bản, với payload sơ đồ khoảng 100 KB–1,5 MB. Đây là quy mô của profile. Số dòng thực tế trong snapshot #26 và số share link chưa được xác minh độc lập từ hiện vật đã bàn giao. [Tài liệu seeder và bộ tải](../../loadtest/README.md) · [Phương pháp #26](final-benchmark-issue-26.md)
2. **Trạng thái trước lượt chạy.** Quy trình mô tả việc dùng cùng một JAR và khôi phục từ một snapshot PostgreSQL sau khi seed. Notebook dự kiến khôi phục snapshot bằng `pg_restore`, điều chỉnh bộ chỉ mục cho C0, chạy `ANALYZE` và làm sạch Redis bằng `FLUSHDB` trên database thử nghiệm. File `tool-versions.json` ghi một SHA-256 của JAR cho cả phiên. Từng thư mục lượt chạy lưu cấu hình và số đo của lượt tương ứng. [Phiên bản công cụ](../../benchmarks/final/20261212T093045Z/tool-versions.json) · [Phương pháp #26](final-benchmark-issue-26.md)
3. **Warm-up và mốc đếm.** Notebook mô tả warm-up bằng S3 trong 20 giây ở 5 vòng/giây. Sau warm-up, quy trình gọi `pg_stat_statements_reset()` và lấy snapshot Prometheus `before`, rồi thu snapshot `after` và số liệu SQL sau lượt đo. Redis được làm sạch trước warm-up, vì vậy dữ liệu cache được warm-up nạp có thể còn khi bắt đầu lượt chính. [Phương pháp #26](final-benchmark-issue-26.md) · Hiện vật theo lượt `<cấu hình>/<Sx>/run-1/pg-stat-statements.csv` và `prometheus_{before,after}_<port>.txt`.
4. **Thời lượng và số lần lặp.** Mỗi cặp cấu hình–kịch bản có một lượt chính, thời lượng tải cấu hình là 60 giây. Bảy cấu hình nhân bốn kịch bản cho tổng 28 lượt chính. Lượt S3 failover của Gateway-N dùng hai bản sao và dừng một JVM bằng SIGTERM native. Lượt này nằm ngoài ma trận chính. [Danh sách 28 lượt](../../benchmarks/final/20261212T093045Z/summary.csv) · [Phương pháp failover](final-benchmark-issue-26.md#failover-c4-gateway-n)

Metadata, tóm tắt k6 và CSV ghi nhận môi trường, cấu hình và kết quả theo từng lượt. Trình tự seed, khôi phục, warm-up và reset được mô tả trong báo cáo phiên đo và trong notebook bàn giao, lần lượt ở cell 7 và cell 9. Mức xác nhận của notebook được nêu ở mục 2.7.

### 2.4. Ma trận cấu hình C0–C4

Các cột cờ trong bảng là tên trong `matrix.json`. Cột `GZIP` ghi cờ nén của **ứng dụng**, còn cột vị trí gzip ghi tầng thực hiện nén khi client yêu cầu và phản hồi đủ điều kiện.

| Cấu hình | `LIST_PROJECTION` | `WRITE_OPTIMIZATION` | `READ_CACHE` | `SHARE_TOKEN_CACHE` | `ETAG` | `GZIP` | `RATE_LIMITING` | `BCRYPT_BULKHEAD` | Bộ chỉ mục | Vị trí gzip | JVM | Nginx |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | ---: | --- |
| C0 | Tắt | Tắt | Tắt | Tắt | Tắt | Tắt | Tắt | Tắt | Baseline V1 | Không nén | 1 | Không |
| C1 | Bật | Bật | Tắt | Tắt | Tắt | Tắt | Tắt | Tắt | V4/V5 | Không nén | 1 | Không |
| C2 | Bật | Bật | Bật | Bật | Bật | Bật | Tắt | Tắt | V4/V5 | App | 1 | Không |
| C3 | Bật | Bật | Bật | Bật | Bật | Bật | Bật | Bật | V4/V5 | App | 1 | Không |
| C4 Direct | Bật | Bật | Bật | Bật | Bật | Bật | Bật | Bật | V4/V5 | App | 1 | Không |
| C4 Gateway-1 | Bật | Bật | Bật | Bật | Bật | Tắt | Bật | Bật | V4/V5 | Nginx | 1 | Có |
| C4 Gateway-N | Bật | Bật | Bật | Bật | Bật | Tắt | Bật | Bật | V4/V5 | Nginx | 2 | Có |

C0 là **baseline tái dựng trên mã nguồn #26**. Quy trình bỏ bốn chỉ mục bổ sung của V4 và chỉ mục GIN của V5, rồi tạo lại `idx_diagrams_owner` trên `diagrams(owner_id)` như V1. C0 vẫn dùng schema và các hành vi luôn bật của commit đo, gồm thay đổi V6. Các cấu hình còn lại giữ bộ chỉ mục V4/V5. C3 và C4 Direct có cùng cờ, bộ chỉ mục và topology gọi thẳng một JVM. Thu thập hai lượt riêng cho hai nhãn này giúp giữ mốc Direct của nhóm so sánh Gateway. Chênh lệch giữa chúng thuộc biến động giữa lượt cùng cấu hình. [Ma trận cờ](../../benchmarks/final/20261212T093045Z/matrix.json) · [Chỉ mục V4](../../src/main/resources/db/migration/V4__add_btree_indexes.sql) · [Chỉ mục V5](../../src/main/resources/db/migration/V5__add_pg_trgm_title_index.sql) · [Cấu hình #26](final-benchmark-issue-26.md)

### 2.5. Workload S1–S4

| Kịch bản | Mục đích và workload thực tế | Mô hình và tải đích | Thời lượng |
| --- | --- | --- | --- |
| **S1** | Hồi quy đường ghi Phase 1. Một vòng hoàn chỉnh tạo sơ đồ, PUT, lưu snapshot, restore, tạo link và mở link, rồi xóa sơ đồ để dọn dữ liệu. | Closed, `constant-vus`, 4 VU. VU bắt đầu vòng kế tiếp khi hoàn thành vòng trước. | 60 giây |
| **S2** | Đo danh sách theo chủ, tìm theo tiêu đề, danh sách công khai và lịch sử phiên bản. Ba nhánh danh sách/tìm kiếm gọi trang đầu, `size=20`. Nhánh lịch sử gọi API **không phân trang**. | Open, `constant-arrival-rate`, 20 vòng/giây. | 60 giây |
| **S3** | Đọc lặp sơ đồ nóng qua API diagram với `X-Share-Token` và qua API mở share link. C0/C1 tắt yêu cầu ETag/gzip phía client. C2 trở đi bật, gửi `If-None-Match` khi đã có ETag và yêu cầu gzip. | Open, `constant-arrival-rate`, 25 vòng/giây. | 60 giây |
| **S4** | Chạy đồng thời `legit` và `auth_flood`. Luồng hợp lệ chỉ gọi GET danh sách, chi tiết hoặc danh sách công khai, nên phạm vi đo chỉ bao phủ **đọc** trong yêu cầu đọc/ghi của QAS. Auth flood gọi login, register và refresh token. | Open, hai executor `constant-arrival-rate`, tương ứng 12 vòng hợp lệ/giây và 18 vòng flood/giây. | 60 giây |

Arrival rate là số vòng được lên lịch mỗi giây. Một vòng S1 hoàn chỉnh phát bảy request nghiệp vụ, tính cả bước dọn dữ liệu. Request đăng nhập trong `setup()`, nếu có, được nhận diện bằng việc thiếu nhãn scenario trong `http-metrics.csv` hoặc nhãn `unlabeled` trong bảng status. Số liệu theo luồng nghiệp vụ sử dụng nhãn scenario và nhóm traffic tương ứng. [Script S1](../../loadtest/k6/s1_regression_closed.js) · [Script S2](../../loadtest/k6/s2_list_search_open.js) · [Script S3](../../loadtest/k6/s3_hot_read_open.js) · [Script S4](../../loadtest/k6/s4_mixed_auth_flood_open.js) · [Tải đích của phiên #26](final-benchmark-issue-26.md)

### 2.6. Chỉ số và quy ước tính toán

| Chỉ số | Quy ước và nguồn |
| --- | --- |
| **HTTP RPS** | Tốc độ request do k6 tính từ `http_reqs.rate`, lưu tại `throughput.rps` trong `k6_S*_summary.json` và cột `rps` trong `summary.csv`. Chỉ số tổng gồm các phản hồi từ chối và có thể gồm request setup. RPS được làm tròn đến hai chữ số thập phân khi lưu. |
| **p50, p95, p99 HTTP tổng thể** | Độ trễ tại các phân vị 50%, 95%, 99% của `http_req_duration`, đơn vị ms. Khi tính từ `http-metrics.csv`, sắp xếp mẫu tăng dần, đặt chỉ số `i = (n − 1) × p` với `p` là phân vị dạng tỷ lệ, rồi nội suy tuyến tính giữa hai mẫu kề chỉ số đó. Đối chiếu giá trị làm tròn với `latencyMs.p50/p95/p99`. |
| **Legit p95 S4** | Lọc `http_req_duration` theo `traffic_group=legit`. Dùng **nearest rank** như hiện vật, lấy mẫu thứ `ceil(0,95 × n)` trong dãy tăng dần đánh số từ 1. Đối chiếu `http-status-by-scenario.json: legit_p95_ms` và cột tương ứng trong `summary.csv`. |
| **Dropped iterations** | Số vòng k6 đã lên lịch nhưng không khởi chạy, đọc từ `droppedIterations` hoặc cột `dropped`. Các vòng này nằm ngoài tập HTTP request đã gửi. |
| **Thay đổi Before/After** | Tính `100 × (After − Before) / Before` cho cùng chỉ số và kịch bản. Dấu âm biểu thị chỉ số giảm. Với overhead, delta tuyệt đối là `Gateway − Direct` và mẫu số của delta tương đối là `Direct`. Ưu tiên độ chính xác của mẫu gốc khi có, sau đó mới làm tròn để trình bày. |
| **Prometheus** | Với counter, lấy `after − before` theo cùng series và cổng JVM rồi cộng các replica tham gia. Áp dụng delta cho từng bucket của histogram khi xét phân vị nội bộ ứng dụng. Tỷ lệ cache hit tính bằng `hit / (hit + miss)`. Gauge ở hai snapshot ghi trạng thái tại hai thời điểm. |
| **SQL** | Lấy tổng các cột `calls` và `total_exec_time` trong `pg-stat-statements.csv`. `calls` gộp nhiều loại câu lệnh. Chỉ quy thành số SELECT của một endpoint khi có bằng chứng tách được truy vấn đó. `total_exec_time` là ms cộng dồn qua các lần thực thi. |
| **CPU/RAM và byte HTTP** | `process_summary_S*.json` ghi CPU và RSS của tiến trình, gồm `avgCpuPct` và `avgRssMb`. RSS là bộ nhớ cư trú do hệ điều hành ghi nhận, còn `used_memory` Redis là số byte theo allocator của Redis. Tổng `data_received`/`data_sent` trong `http-metrics.csv` là lưu lượng HTTP của lượt đo. Byte response body cần được đo trên body, còn byte JSONB giữa JVM và PostgreSQL cần phép đo ở kết nối DB. |

Với raw #26, đường dẫn chuẩn cho các trường trên là `<cấu hình>/<Sx>/run-1/<tên-file>` trong phiên ghi tại mục 2.1. Kết quả theo ứng dụng và theo client được giữ cùng đơn vị nhưng ghi rõ nguồn đo, chẳng hạn histogram nội bộ ứng dụng và percentile HTTP phía k6. [Cách k6 ghi summary](../../loadtest/k6/lib/common.js) · [Summary #26](../../benchmarks/final/20261212T093045Z/summary.csv) · [Ví dụ status và legit p95](../../benchmarks/final/20261212T093045Z/C3/S4/run-1/http-status-by-scenario.json)

### 2.7. Giới hạn phạm vi bằng chứng

- **Độ lặp và khả năng quy kết.** Một lượt cho mỗi cấu hình–kịch bản cho phép mô tả kết quả trong phiên này. Chưa có ước lượng biến động giữa các lần chạy lặp. C0→C1 thay đồng thời projection, Write Optimization và chỉ mục. Direct→Gateway thay đồng thời đường định tuyến và vị trí nén. Vì vậy, các chênh lệch đo được thuộc về cặp cấu hình tương ứng. [Ma trận và kết quả từng lượt](final-benchmark-issue-26.md)
- **Cạnh tranh tài nguyên.** k6 chia sẻ 4 vCPU với hệ thống được đo. Trường `_k6CpuCheck.k6NotSaturated` trong `process_summary_S1.json` bằng `false` ở C0, C2, C3 và C4-Direct. Đây là cảnh báo dựa trên CPU đỉnh của k6 so với ngưỡng host hoặc JVM. Cần tính đến khả năng load generator ảnh hưởng kết quả S1. [Quy tắc kiểm tra CPU của runner](../../loadtest/scripts/run_benchmark.py) · Hiện vật phiên `20261212T093045Z`, `<cấu hình>/S1/run-1/process_summary_S1.json`.
- **Notebook bàn giao.** Bản `diagramio-issue-26-kaggle.ipynb` lưu `AssertionError` tại cell 5, dòng 19, ở bước đối chiếu SHA-256. Digest kỳ vọng trong cell có 62 ký tự hex, trong khi SHA-256 dạng hex có 64. Các cell chạy benchmark phía sau thiếu execution count và output đã lưu. Kết quả #26 được đối chiếu từ CSV/JSON bàn giao. Hình thức lưu notebook hiện tại chưa xác nhận chuỗi thực thi hoàn chỉnh hoặc một lần tái lập thành công.
- **Bàn giao raw evidence.** Repository có các CSV tổng hợp và một số hiện vật đối chiếu, nhưng vị trí lưu chung và quyền truy cập bộ raw đầy đủ chưa được xác nhận. Các trích dẫn raw dùng ID phiên, SHA và đường dẫn trong bộ hiện vật để nhóm có thể liên kết tới đúng file khi thống nhất điểm lưu.
- **Phạm vi phiên bản và failover.** S1–S4 của #26 gắn với `63c436a`. Mã sau #28 tại `e012f84` và lượt #28 có phạm vi riêng. Thử nghiệm failover của #26 dùng SIGTERM native trên Kaggle. Việc dừng container bằng `docker stop` và thời gian drain request cần bằng chứng riêng. [Báo cáo failover #26](final-benchmark-issue-26.md#failover-c4-gateway-n) · [ADR-0023](../adr/0023-async-diagram-export-queue.md)

## 3. Kết quả benchmark Before/After

Hai bảng chính sử dụng 28 lượt của Issue #26 tại commit `63c436a`, phiên `20261212T093045Z`. C0 của cùng phiên là mốc Before. Mỗi ô là kết quả của một lượt đo theo phương pháp ở mục 2. [SHA phiên đo](../../benchmarks/final/20261212T093045Z/commit.txt) · [Bảng tổng hợp #26](../../benchmarks/final/20261212T093045Z/summary.csv)

### 3.1. Thông lượng HTTP (RPS)

Đơn vị là HTTP request/giây. Các ô trích cột `rps` của `summary.csv`, trình bày với hai chữ số thập phân. [Dữ liệu RPS](../../benchmarks/final/20261212T093045Z/summary.csv)

| Cấu hình | S1 | S2 | S3 | S4 |
| --- | ---: | ---: | ---: | ---: |
| C0 | 51,02 | 16,57 | 25,01 | 22,73 |
| C1 | 78,14 | 19,71 | 25,00 | 29,62 |
| C2 | 61,72 | 19,71 | 25,01 | 29,62 |
| C3 | 67,79 | 19,55 | 25,01 | 29,60 |
| C4 Direct | 58,51 | 19,69 | 25,00 | 29,56 |
| C4 Gateway-1 | 64,73 | 19,69 | 25,01 | 29,56 |
| C4 Gateway-N | 51,41 | 19,56 | 25,01 | 29,38 |

S1 dùng mô hình đóng với 4 VU. Khi thời gian hoàn thành một vòng thay đổi, số vòng và số request phát được mỗi giây cũng thay đổi. S2–S4 dùng mô hình mở với tốc độ lên lịch vòng đã định. RPS gần mức tải đưa vào cho thấy tốc độ phục vụ ở điểm tải đã thử. Để xác định công suất tối đa cần đo thêm ở các mức tải khác. Ở S4, RPS tổng tính cả phản hồi của luồng flood, gồm các request bị từ chối. [Mô hình tải và kết quả theo lượt](final-benchmark-issue-26.md)

### 3.2. Độ trễ p95

Đơn vị là mili giây (ms). Các ô trích cột `p95_ms` của `summary.csv`. S4 ở bảng này là p95 HTTP tổng thể. p95 của riêng luồng hợp lệ được lưu ở cột `legit_p95_ms` để phân tích riêng. [Dữ liệu p95](../../benchmarks/final/20261212T093045Z/summary.csv)

| Cấu hình | S1 | S2 | S3 | S4 |
| --- | ---: | ---: | ---: | ---: |
| C0 | 189,09 | 3.975,05 | 49,80 | 4.790,02 |
| C1 | 122,88 | 11,71 | 48,95 | 118,26 |
| C2 | 144,71 | 13,87 | 32,15 | 116,23 |
| C3 | 139,42 | 16,66 | 39,11 | 31,71 |
| C4 Direct | 156,38 | 14,40 | 32,61 | 35,03 |
| C4 Gateway-1 | 143,87 | 14,44 | 46,88 | 40,40 |
| C4 Gateway-N | 179,01 | 18,43 | 45,57 | 65,14 |

### 3.3. Biểu đồ Before/After

Các biểu đồ dùng đúng các giá trị hiển thị trong mục 3.1 và 3.2. Số ký tự trong một thanh bằng giá trị chia cho thang đo của biểu đồ, làm tròn đến số nguyên gần nhất với phần lẻ 0,5 làm tròn lên. Thanh bắt đầu sau dấu `|`. Nếu giá trị nhỏ hơn nửa đơn vị của thang đo, thanh trống và số đo vẫn được ghi bên trái. Hai biểu đồ phóng to chỉ hiển thị C1–C4 để thấy chênh lệch giữa các cấu hình này. [Nguồn số liệu biểu đồ](../../benchmarks/final/20261212T093045Z/summary.csv)

**S1 — p95 HTTP tổng thể.** Mỗi ký tự `█` tương ứng 5 ms.

```text
C0                 189,09 ms |██████████████████████████████████████
C1                 122,88 ms |█████████████████████████
C2                 144,71 ms |█████████████████████████████
C3                 139,42 ms |████████████████████████████
C4 Direct          156,38 ms |███████████████████████████████
C4 Gateway-1       143,87 ms |█████████████████████████████
C4 Gateway-N       179,01 ms |████████████████████████████████████
```

**S2 — p95 HTTP tổng thể, toàn dải.** Mỗi ký tự `█` tương ứng 100 ms.

```text
C0               3.975,05 ms |████████████████████████████████████████
C1                  11,71 ms |
C2                  13,87 ms |
C3                  16,66 ms |
C4 Direct           14,40 ms |
C4 Gateway-1        14,44 ms |
C4 Gateway-N        18,43 ms |
```

**S2 — p95 HTTP tổng thể, phóng to C1–C4.** Mỗi ký tự `█` tương ứng 0,5 ms.

```text
C1                  11,71 ms |███████████████████████
C2                  13,87 ms |████████████████████████████
C3                  16,66 ms |█████████████████████████████████
C4 Direct           14,40 ms |█████████████████████████████
C4 Gateway-1        14,44 ms |█████████████████████████████
C4 Gateway-N        18,43 ms |█████████████████████████████████████
```

**S3 — p95 HTTP tổng thể.** Mỗi ký tự `█` tương ứng 2 ms.

```text
C0                  49,80 ms |█████████████████████████
C1                  48,95 ms |████████████████████████
C2                  32,15 ms |████████████████
C3                  39,11 ms |████████████████████
C4 Direct           32,61 ms |████████████████
C4 Gateway-1        46,88 ms |███████████████████████
C4 Gateway-N        45,57 ms |███████████████████████
```

**S4 — p95 HTTP tổng thể, toàn dải.** Mỗi ký tự `█` tương ứng 125 ms.

```text
C0               4.790,02 ms |██████████████████████████████████████
C1                 118,26 ms |█
C2                 116,23 ms |█
C3                  31,71 ms |
C4 Direct           35,03 ms |
C4 Gateway-1        40,40 ms |
C4 Gateway-N        65,14 ms |█
```

**S4 — p95 HTTP tổng thể, phóng to C1–C4.** Mỗi ký tự `█` tương ứng 3 ms.

```text
C1                 118,26 ms |███████████████████████████████████████
C2                 116,23 ms |███████████████████████████████████████
C3                  31,71 ms |███████████
C4 Direct           35,03 ms |████████████
C4 Gateway-1        40,40 ms |█████████████
C4 Gateway-N        65,14 ms |██████████████████████
```

**S1 — Thông lượng HTTP.** Mỗi ký tự `█` tương ứng 2 request/giây.

```text
C0                  51,02 request/giây |██████████████████████████
C1                  78,14 request/giây |███████████████████████████████████████
C2                  61,72 request/giây |███████████████████████████████
C3                  67,79 request/giây |██████████████████████████████████
C4 Direct           58,51 request/giây |█████████████████████████████
C4 Gateway-1        64,73 request/giây |████████████████████████████████
C4 Gateway-N        51,41 request/giây |██████████████████████████
```

### 3.4. Dropped iterations và tính đúng đắn của phản hồi

| Lượt chính | Dropped iterations | Phạm vi |
| --- | ---: | --- |
| C0/S2 | 173 | Kịch bản danh sách, tìm kiếm và lịch sử phiên bản. |
| C0/S4 | 380 | 281 lượt của luồng hợp lệ và 99 lượt của luồng auth flood. |
| 26 lượt chính còn lại | 0 | Các cặp cấu hình–kịch bản còn lại trong ma trận. |

Dropped iterations đếm vòng đã được lên lịch nhưng k6 chưa khởi chạy. Các vòng này chưa phát HTTP request nên được báo riêng với những request đã gửi và nhận lỗi. Tổng lượt bỏ lấy từ cột `dropped` trong `summary.csv`. Phân nhóm C0/S4 lấy từ raw của phiên `20261212T093045Z` tại `C0/S4/run-1/http-metrics.csv`, cộng `metric_value` của `dropped_iterations` theo nhãn `scenario` là `legit_diagram_traffic` và `auth_flood`. [Tổng lượt bỏ](../../benchmarks/final/20261212T093045Z/summary.csv)

Cả 28 lượt chính ghi nhận **0 HTTP 500** và **0 lỗi transport/gateway được theo dõi** (mã 0, 502 hoặc 504). Phản hồi HTTP 429 của luồng auth flood là hành vi từ chối dự kiến và được giữ trong phân bố mã phản hồi. Chẳng hạn, C3/S4 ghi nhận 1.021 phản hồi 429 ở nhóm `auth_flood`. Mã thoát runner và số đếm HTTP chỉ xác nhận các tín hiệu được lưu trong hiện vật. Chưa có đủ kết quả chi tiết của toàn bộ k6 checks để xác nhận từng kiểm tra. [Báo cáo #26](final-benchmark-issue-26.md) · [Phân bố status C3/S4](../../benchmarks/final/20261212T093045Z/C3/S4/run-1/http-status-by-scenario.json)

### 3.5. Tổng hợp quan sát

Ở S1, C1 đạt RPS cao nhất trong các lượt đo, tăng từ 51,02 lên 78,14 HTTP request/giây so với C0, đồng thời p95 giảm từ 189,09 xuống 122,88 ms. S2 và S4 có p95 C0 ở mức nhiều giây và thấp hơn rõ rệt ở các cấu hình về sau. Hai lượt C0 này cũng là hai lượt duy nhất có dropped iterations. Ở S3, RPS duy trì quanh 25 trong khi p95 thay đổi giữa các cấu hình. Các chênh lệch phản ánh kết quả của từng cấu hình tổng thể trong phiên đo. [Bảng tổng hợp #26](../../benchmarks/final/20261212T093045Z/summary.csv)

## 4. Phân tích kết quả S1–S4

Các số đo hệ thống trong mục này thuộc Issue #26 tại `63c436a`, phiên `20261212T093045Z`. Sau đây, đường dẫn raw được ghi tương đối với thư mục hiện vật của phiên ở mục 2.1. Kết quả fixture ghi trong ADR được dùng để giải thích cơ chế. Các assertion trong mã test mô tả điều kiện cần kiểm chứng và được dẫn riêng. [Số liệu phiên #26](../../benchmarks/final/20261212T093045Z/summary.csv)

### 4.1. S1 — PostgreSQL Write Optimization

Ở cùng 4 VU, C0→C1 tăng **53,16% RPS** và giảm **35,02% p95**. C1 bật đồng thời Write Optimization, List Projection và bộ chỉ mục V4/V5. Mức thay đổi HTTP phản ánh cả cấu hình C1. [So sánh C0→C1](../../benchmarks/final/20261212T093045Z/comparisons.csv) · [Ma trận phiên đo](../../benchmarks/final/20261212T093045Z/matrix.json)

| Chỉ số chọn lọc | C0 | C1 |
| --- | ---: | ---: |
| Vòng nghiệp vụ hoàn chỉnh suy ra | 447 | 681 |
| Tổng SQL calls | 10.332 | 14.404 |
| SQL calls/vòng | 23,114 | 21,151 |
| Thời gian thực thi SQL cộng dồn (ms) | 64.785,18 | 50.095,57 |
| Thời gian thực thi SQL/vòng (ms) | 144,93 | 73,56 |

Số vòng được suy ra bằng cách lấy số request mang nhãn `S1` chia cho bảy request của một vòng hoàn chỉnh, gồm cả bước dọn dữ liệu. Bốn request đăng nhập `setup` mỗi lượt được tách khỏi mẫu số. Tử số SQL lấy tổng `calls` và `total_exec_time`, bao gồm SQL setup trong cửa sổ đo. C1 hoàn thành nhiều vòng hơn, do đó tổng calls tăng trong khi calls/vòng và thời gian SQL cộng dồn/vòng đều giảm. Nguồn raw tại `{C0,C1}/S1/run-1/http-status-by-scenario.json` (trường `statuses[].requests` theo `scenario`) và `pg-stat-statements.csv` (các cột `calls`, `total_exec_time`). [Các bước của S1](../../loadtest/k6/s1_regression_closed.js)

Khi bật Write Optimization, PUT đọc metadata để kiểm quyền và đối chiếu version. Câu `UPDATE` có điều kiện theo ID và version kỳ vọng, cập nhật JSONB mới và tăng version trong cùng câu lệnh. Điều kiện phiên bản tại thời điểm ghi duy trì optimistic locking và dẫn tới `409 Conflict` khi phát hiện version cũ hoặc ghi cạnh tranh. Snapshot sao chép `data` trong PostgreSQL bằng `INSERT ... SELECT`. Restore giữ khóa dòng và thực hiện cả bản sao lưu lẫn cập nhật từ snapshot trong một giao dịch. `RETURNING` đưa dữ liệu cần cho phản hồi về JVM, còn bản sao lưu của restore chỉ cần trả metadata. [ADR-0016](../adr/0016-postgresql-write-path-optimization.md) · [Mã đường PUT](../../src/main/java/com/diagramio/domain/diagram/DiagramService.java) · [Mã snapshot và restore](../../src/main/java/com/diagramio/domain/version/DiagramVersionService.java)

| Thao tác trong fixture PostgreSQL 15 | Write Optimization tắt | Write Optimization bật |
| --- | ---: | ---: |
| PUT với Bearer token | 3 SQL | 2 SQL |
| Tạo snapshot | 4 SQL | 4 SQL |
| Restore | 6 SQL | 6 SQL |

Đây là kết quả lịch sử dùng `StatementInspector` ghi trong ADR-0016. Lợi ích ở snapshot và restore nằm ở việc bỏ truyền vòng JSONB qua JVM dù số câu giữ nguyên. Mã test có assertion cho PUT stale, ghi đồng thời và dữ liệu sau restore. S1 chưa kiểm chứng đầy đủ các bất biến này dưới tải. [Kết quả fixture](../adr/0016-postgresql-write-path-optimization.md) · [Assertion trong WriteOptimizationEnabledE2eTest](../../src/test/java/com/diagramio/e2e/WriteOptimizationEnabledE2eTest.java)

Trong cặp C0→C1, C0 bị gắn cờ `_k6CpuCheck.k6NotSaturated=false` trong `C0/S1/run-1/process_summary_S1.json`. Chưa có phép đo byte JSONB qua JDBC hoặc CPU riêng của serialization trong #26. Microbenchmark #30 chạy riêng trên Windows tại seam của Jackson converter. Ứng viên UTF-8 theo khối giảm CPU với ASCII thuần, nhưng tăng allocation và có regression trên fixture gần seed có Unicode. Nhóm giữ cơ chế serialization JSON hiện tại, trong đó Jackson dùng `@JsonRawValue` để ghi trường `data` từ chuỗi JSON đã có. Kết quả converter chưa xác nhận mức giảm CPU serialization trên workload Kaggle. [ADR-0022](../adr/0022-retain-raw-json-serialization.md) · [Hiện vật microbenchmark #30](../../benchmarks/issue30/README.md)

### 4.2. S2 — Projection, Pagination và Index

C0→C1 giảm **99,71% p95**, từ **3.975,05 xuống 11,71 ms**, tại cùng tải đích 20 vòng/giây. Dropped iterations giảm **173→0**, nên số GET được phát trong hai lượt khác nhau. [So sánh p95](../../benchmarks/final/20261212T093045Z/comparisons.csv) · [Dropped iterations](../../benchmarks/final/20261212T093045Z/summary.csv)

| Chỉ số chọn lọc | C0 | C1 |
| --- | ---: | ---: |
| GET mang nhãn S2 | 1.028 | 1.201 |
| Tổng SQL calls | 3.552 | 2.582 |
| SQL calls/GET | 3,455 | 2,150 |
| Thời gian thực thi SQL cộng dồn (ms) | 691.186,57 | 202,24 |
| Thời gian thực thi SQL/GET (ms) | 672,360 | 0,168 |

Mẫu số là số GET nghiệp vụ mang nhãn `S2`. Mỗi lượt có thêm 10 request đăng nhập setup ngoài mẫu số. Tử số vẫn gồm SQL setup và mọi SQL được ghi nhận trong lượt. `total_exec_time` là thời gian cộng dồn qua các lần thực thi PostgreSQL. Tỷ lệ trên mỗi GET cho thấy chi phí SQL tổng hợp của workload, gồm nhiều endpoint và loại câu lệnh. Nguồn raw tại `{C0,C1}/S2/run-1/http-status-by-scenario.json` (trường `statuses[].requests` theo `scenario`) và `pg-stat-statements.csv` (các cột `calls`, `total_exec_time`).

Projection lấy metadata thay cho entity chứa JSONB khi danh sách và đường kiểm quyền chỉ cần thông tin tóm tắt. Danh sách sơ đồ phân trang giữ truy vấn lấy trang và `COUNT` riêng để trả tổng số phần tử. Trong phạm vi các endpoint danh sách sơ đồ được đo ở fixture ADR-0004, số câu SQL giảm **3→2** và số câu đọc `data` giảm **2→0**. Script S2 dùng trang đầu cho danh sách/tìm kiếm và gọi version history **không phân trang**. Tỷ lệ của S2 chưa đo chi phí `COUNT` ở nhánh lịch sử có phân trang. [ADR-0004](../adr/0004-cqrs-lite-diagram-list-projection.md) · [ADR-0005](../adr/0005-version-history-projection-and-pagination.md) · [ADR-0006](../adr/0006-diagram-access-metadata.md) · [Script S2](../../loadtest/k6/s2_list_search_open.js)

| Truy vấn trong fixture PostgreSQL 15.20 | Trước | Sau |
| --- | --- | --- |
| Danh sách sơ đồ public, B-tree partial index | `Seq Scan` và sort, 0,127 ms | `Index Scan`, 0,018 ms |
| Tìm tiêu đề ASCII, GIN `pg_trgm` | `Seq Scan`, 0,478 ms | `Bitmap Index Scan` và đọc heap, 0,038 ms |
| Tìm tiêu đề tiếng Việt, GIN `pg_trgm` | `Seq Scan`, 0,581 ms | `Bitmap Index Scan` và đọc heap, 0,032 ms |

B-tree hỗ trợ lọc theo chủ sở hữu hoặc điều kiện public và thứ tự phân trang. GIN theo `LOWER(title)` hỗ trợ tìm theo chuỗi con. Các execution plan và thời gian trong bảng được ghi tại fixture. Bộ dữ liệu #26 chưa có đủ `EXPLAIN ANALYZE` cho toàn bộ truy vấn đích. C0→C1 thay đổi cả bộ chỉ mục và các đường ứng dụng, nên chênh lệch S2 được báo ở cấp cấu hình. [ADR-0007, fixture B-tree](../adr/0007-btree-indexes-for-diagram-lists-and-shares.md) · [ADR-0008, fixture GIN](../adr/0008-pg-trgm-gin-index-for-title-search.md)

### 4.3. S3 — Redis Cache, ETag và Gzip

C1→C2 bổ sung đồng thời hai cache Redis, ETag và gzip trên app. p95 giảm **34,34%** khi tính từ các mẫu chưa làm tròn. So với C0, C2 giảm **35,45%**, từ **49,796903 xuống 32,145720 ms** trước khi làm tròn cho bảng. Thông lượng quan sát duy trì quanh tải đích 25 vòng/giây. [Summary #26](../../benchmarks/final/20261212T093045Z/summary.csv) · Raw `{C0,C1,C2}/S3/run-1/http-metrics.csv`, nội suy p95 trên mẫu `http_req_duration`.

| Chỉ số chọn lọc | C0 | C1 | C2 |
| --- | ---: | ---: | ---: |
| Tổng SQL calls | 3.003 | 3.001 | 33 |
| Hit cache sơ đồ | — | — | 1.486/1.501 (99,00%) |
| Hit cache share token | — | — | 1.486/1.501 (99,00%) |
| HTTP `304` | 0 | 0 | 1.199 |
| `data_received` phía k6 (byte) | 1.400.630.212 | 1.400.461.433 | 234.299.874 |
| RSS Redis trung bình (MiB) | 12,97 | 12,97 | 35,98 |

Các cột SQL, HTTP `304`, byte và RSS lần lượt lấy từ `pg-stat-statements.csv` (tổng `calls`), `k6_S3_summary.json` (`statusCodes.304`), `http-metrics.csv` (tổng `metric_value` của `data_received`) và `process_summary_S3.json` (`redis.avgRssMb`) trong `{C0,C1,C2}/S3/run-1/`. Dấu gạch ngang ở hai dòng cache chỉ cấu hình tắt cache.

Cache-aside kiểm tra Redis trước, truy vấn lại PostgreSQL khi miss và xóa mục liên quan sau khi giao dịch ghi commit. C2 có 1.486 hit và 15 miss trên từng cache, tính từ delta `diagramio_cache_requests_total` theo nhãn `cache` và `result`. Đây là số lần đọc cache thành công. HTTP `304` được quyết định sau khi kiểm quyền và so khớp `If-None-Match`, với body rỗng khi ETag khớp. Tổng SQL calls giảm mạnh khi đường đọc nóng được cache phục vụ. Raw SQL gộp chưa xác định riêng số SELECT của từng endpoint. [ADR-0010](../adr/0010-redis-cache-aside-and-after-commit-eviction.md) · [ADR-0011](../adr/0011-redis-share-token-cache-and-immediate-revocation.md) · [ADR-0012](../adr/0012-http-etag-conditional-requests.md) · Raw `C2/S3/run-1/prometheus_{before,after}_8081.txt`.

Trên cùng snapshot Prometheus, delta histogram `http_server_requests_seconds_bucket{status="304"}` cho thấy **1.041/1.199** mẫu ở hoặc dưới **22,37 ms** và **1.171/1.199** ở hoặc dưới **27,96 ms**. Hai bucket kẹp hạng p95. Khoảng p95 nội bộ là **(22,37; 27,96] ms** khi trình bày cận theo hai chữ số thập phân. Kết quả vượt ngưỡng nội bộ **15 ms** trong yêu cầu. Request `304` vẫn đi qua xử lý HTTP, phân giải quyền và đọc trạng thái trước khi bỏ phần tạo response body. [Ngưỡng PERF-03](README.md) · [Thứ tự xử lý ETag](../adr/0012-http-etag-conditional-requests.md)

C0→C2 giảm **83,27%** tổng `data_received`. Con số này bao gồm lưu lượng HTTP của lượt hỗn hợp `200`/`304` và phản ánh cả ETag lẫn gzip. Phép đo gzip riêng trong fixture ADR-0013 giữ nguyên nội dung phản hồi, giảm response body từ **220.939 xuống 7.954 byte** (**96,40%**). RSS Redis tăng từ **12,97 lên 35,98 MiB** ở C1→C2, tương đương **177,41%** theo số đã làm tròn trong process summary hoặc **177,39%** khi lấy trung bình các mẫu `rss_mb` trước khi làm tròn. RSS phản ánh bộ nhớ cư trú của tiến trình Redis. Phần dung lượng riêng của mục cache cần một phép đo khác. Cặp lượt hiện có chưa cô lập đóng góp latency hoặc byte của từng chiến thuật. [Fixture Gzip](../adr/0013-http-gzip-compression.md) · Raw `{C1,C2}/S3/run-1/process_metrics_S3.csv`, `service=redis`.

### 4.4. S4 — Rate Limiting và BCrypt Bulkhead

p95 luồng hợp lệ giảm từ **5.681,45 xuống 32,94 ms** ở C0→C3, tương đương **99,42%**. So sánh C2→C3 trên cùng nền đã bật cache, ETag và gzip cho mức giảm **11,37%**, từ **37,17 xuống 32,94 ms**. Hai tỷ lệ dùng `legit_p95_ms` chưa làm tròn. C3 có **721 GET hợp lệ trả HTTP 200** và **0 dropped iterations**. [So sánh legit p95](../../benchmarks/final/20261212T093045Z/comparisons.csv) · [Phân bố status C3/S4](../../benchmarks/final/20261212T093045Z/C3/S4/run-1/http-status-by-scenario.json) · [Dropped iterations](../../benchmarks/final/20261212T093045Z/summary.csv)

| Chỉ số chọn lọc | C0 | C2 | C3 |
| --- | ---: | ---: | ---: |
| GET hợp lệ trả `200` | 440 | 721 | 721 |
| Auth flood nhận `429` / request flood đã gửi | 0/982 | 0/1.081 | 1.021/1.080 |
| Dropped iterations | 380 | 0 | 0 |
| Tổng SQL calls | 3.691 | 3.183 | 1.139 |
| Thời gian thực thi SQL cộng dồn (ms) | 643.188,08 | 212,32 | 104,49 |
| CPU JVM trung bình (%) | 197,39 | 171,08 | 129,03 |

Trong raw `{C0,C2,C3}/S4/run-1/`, các số request lấy từ `http-status-by-scenario.json` theo `traffic_group` và `status`, bỏ các dòng `unlabeled` khi đếm flood. Dropped lấy từ `k6_S4_summary.json: droppedIterations`. SQL lấy từ tổng các cột `calls` và `total_exec_time` của `pg-stat-statements.csv`. CPU lấy từ `process_summary_S4.json: java.avgCpuPct`.

Ở C3, **1.021/1.080** request flood nhận `429`, tức **94,54%**. Tổng delta `diagramio_ratelimit_requests_total{result="rejected"}` cũng bằng 1.021. Bộ lọc giới hạn theo IP và endpoint từ chối request vượt ngưỡng trước khi tới xử lý nghiệp vụ xác thực. Vì vậy, một phần lớn flood đi qua nhánh ít tốn tài nguyên hơn. C2→C3 ghi nhận tổng SQL calls giảm **64,22%** và CPU JVM trung bình giảm **24,58%**, trong khi số GET hợp lệ thành công giữ nguyên. Hai lượt có phân bố xử lý khác nhau và C3 bật đồng thời cả Rate Limiting lẫn Bulkhead. Các tỷ lệ trên chưa tách được hiệu quả CPU riêng của từng chiến thuật. [ADR-0017](../adr/0017-redis-distributed-auth-rate-limiting.md) · Raw `C3/S4/run-1/prometheus_{before,after}_8081.txt`.

BCrypt giữ strength **10**. Bulkhead dùng semaphore để giới hạn các phép băm đang chạy trong một JVM và có thể trả `503` khi hết thời gian chờ permit. Trong S4, `diagramio_bcrypt_shedded_total` không tăng và không ghi nhận `503`. Lượt đo vì vậy xác nhận rejection của Rate Limiting, còn nhánh Bulkhead bão hòa chưa được quan sát dưới tải S4. Test riêng có assertion về `429` kèm `Retry-After` và `503` khi Bulkhead bão hòa. Đây là điều kiện ghi trong test, chưa phải kết quả kiểm tra header/body của #26. Luồng hợp lệ của S4 chỉ có GET, nên kết quả p95 trên chưa bao phủ ghi sơ đồ khi xảy ra flood. [Cấu hình BCrypt](../../src/main/java/com/diagramio/config/AuthConfig.java) · [ADR-0018](../adr/0018-bcrypt-bulkhead-load-shedding.md) · [Assertion Rate Limiter](../../src/test/java/com/diagramio/e2e/AuthRateLimitEnabledE2eTest.java) · [Assertion Bulkhead](../../src/test/java/com/diagramio/e2e/BCryptBulkheadE2eTest.java) · [Script S4](../../loadtest/k6/s4_mixed_auth_flood_open.js)

## 5. Gateway Overhead và Availability

### 5.1. Gateway Overhead — Direct và Gateway-1

Trong benchmark #26, **C4 Direct** gọi thẳng một JVM và bật gzip tại app. **C4 Gateway-1** đi qua Nginx tới một JVM. **C4 Gateway-N** đi qua Nginx tới hai JVM. Hai cấu hình Gateway tắt gzip tại app và bật nén ở Nginx. Các tiến trình chạy trên cùng host Kaggle của phiên `20261212T093045Z` tại `63c436a`. [Ma trận #26](../../benchmarks/final/20261212T093045Z/matrix.json) · [Mô tả triển khai](final-benchmark-issue-26.md)

Δ tuyệt đối là `Gateway − Direct`, tính bằng ms. Δ tương đối là `100 × (Gateway − Direct) / Direct`. Tính cả hai từ percentile nội suy trên mẫu `http_req_duration` chưa làm tròn, sau đó trình bày hai chữ số thập phân. Đối với từng percentile, tiêu chí overhead của QAS-SCALE-01 đạt nếu mức tăng **≤5 ms HOẶC ≤10%**. Δ âm biểu thị Gateway có độ trễ thấp hơn trong cặp lượt đo tương ứng. [Ngưỡng QAS-SCALE-01](README.md) · Raw `{C4-Direct,C4-Gateway-1}/<Sx>/run-1/http-metrics.csv`.

| Kịch bản | Percentile | Direct (ms) | Gateway-1 (ms) | Δ (ms) | Δ (%) | Điều kiện overhead |
| --- | --- | ---: | ---: | ---: | ---: | --- |
| S1 | p50 | 35,58 | 32,97 | −2,61 | −7,34% | Đạt |
| S1 | p95 | 156,38 | 143,87 | −12,50 | −7,99% | Đạt |
| S2 | p50 | 7,21 | 7,45 | +0,24 | +3,38% | Đạt |
| S2 | p95 | 14,40 | 14,44 | +0,04 | +0,28% | Đạt |
| S3 | p50 | 15,75 | 21,22 | +5,46 | +34,68% | Không đạt |
| S3 | p95 | 32,61 | 46,88 | +14,28 | +43,78% | Không đạt |
| S4 | p50 | 3,63 | 3,89 | +0,26 | +7,16% | Đạt |
| S4 | p95 | 35,03 | 40,40 | +5,37 | +15,32% | Không đạt |

Gateway-1 vượt cả hai vế ở **p50 và p95 của S3** và **p95 của S4**. Ví dụ, p95 S3 tăng **14,28 ms**, tương đương **43,78%** khi tính trước khi làm tròn. CSV đối chiếu lưu **43,76%** vì dùng hai giá trị đã làm tròn là `32,61` và `46,88` ms. [CSV đối chiếu #26](../../benchmarks/final/20261212T093045Z/comparisons.csv)

Cặp Direct→Gateway-1 thay đổi cả đường định tuyến lẫn vị trí nén. Phép đo phản ánh chênh lệch đầu cuối giữa hai cấu hình triển khai. Để đo riêng chi phí proxy cần giữ vị trí và cấu hình nén cố định. Trong S3, tổng `data_received` phía k6 giảm từ **234.299.598 xuống 8.318.576 byte**, tương đương **96,45%**, trong khi p95 tăng. Đây là đánh đổi giữa tổng byte HTTP trong lượt và độ trễ quan sát được. Phép đo chưa tách riêng kích thước body, chi phí nén và chi phí proxy. [Cấu hình Gateway Offloading](../adr/0015-nginx-api-gateway-routing-offloading-gatekeeper.md) · Raw `{C4-Direct,C4-Gateway-1}/S3/run-1/http-metrics.csv`, tổng `metric_value` tại `metric_name=data_received`.

### 5.2. Gateway-1 và Gateway-N

Bảng ghi cặp giá trị **Gateway-1 → Gateway-N**. RPS và latency lần lượt lấy từ `throughput.rps` và `latencyMs` của `k6_S*_summary.json`. [Dữ liệu RPS và p95](../../benchmarks/final/20261212T093045Z/summary.csv) · Raw `{C4-Gateway-1,C4-Gateway-N}/<Sx>/run-1/k6_S*_summary.json`.

| Kịch bản | RPS (request/giây) | p50 (ms) | p95 (ms) | p99 (ms) |
| --- | ---: | ---: | ---: | ---: |
| S1 | 64,73 → 51,41 | 32,97 → 42,33 | 143,87 → 179,01 | 219,49 → 281,66 |
| S2 | 19,69 → 19,56 | 7,45 → 9,13 | 14,44 → 18,43 | 45,30 → 111,43 |
| S3 | 25,01 → 25,01 | 21,22 → 21,19 | 46,88 → 45,57 | 71,37 → 68,24 |
| S4 | 29,56 → 29,38 | 3,89 → 5,00 | 40,40 → 65,14 | 162,44 → 434,24 |

Trong S1 closed, VU chỉ bắt đầu vòng mới sau khi vòng trước hoàn tất. Lượt Gateway-N có p95 cao hơn và RPS thấp hơn Gateway-1. Với S2–S4 open, RPS dao động ít do tải đích cố định, trong khi độ trễ vẫn thay đổi. S3 giữ 25,01 RPS và có p95 thấp hơn nhẹ ở Gateway-N. S2 và S4 có p99 cao hơn ở Gateway-N. Các số này mô tả hiệu năng tại tải đã thử trên một host. Trong S4, RPS bao gồm cả phản hồi từ chối. [Mô hình tải và so sánh Gateway](final-benchmark-issue-26.md)

Đối chiếu Gateway-N với Direct theo cùng phương pháp tính từ mẫu chưa làm tròn và cùng điều kiện **≤5 ms HOẶC ≤10%** ở mục 5.1. Nguồn raw là `{C4-Direct,C4-Gateway-N}/<Sx>/run-1/http-metrics.csv`, các mẫu `http_req_duration`.

| Kịch bản | Δ p50 (ms) | Δ p50 (%) | Điều kiện p50 | Δ p95 (ms) | Δ p95 (%) | Điều kiện p95 |
| --- | ---: | ---: | --- | ---: | ---: | --- |
| S1 | +6,76 | +18,99% | Không đạt | +22,63 | +14,47% | Không đạt |
| S2 | +1,93 | +26,72% | Đạt | +4,03 | +27,99% | Đạt |
| S3 | +5,44 | +34,51% | Không đạt | +12,96 | +39,74% | Không đạt |
| S4 | +1,37 | +37,86% | Đạt | +30,11 | +85,94% | Không đạt |

Ở S2, cả hai percentile đạt theo vế tuyệt đối dù mức tăng tương đối vượt 10%. p50 của S4 cũng đạt theo vế tuyệt đối. p50 và p95 của S1, S3 cùng p95 của S4 vượt cả hai vế.

S3 là ví dụ về chi phí tài nguyên khi hai cấu hình Gateway có cùng RPS quan sát. Bảng dưới lấy `avgCpuPct` và `avgRssMb` của từng nhóm tiến trình trong `{C4-Gateway-1,C4-Gateway-N}/S3/run-1/process_summary_S3.json`. Nhóm `java` cộng tài nguyên của các JVM tại từng mẫu trước khi lấy trung bình.

| Tiến trình | CPU trung bình Gateway-1 → Gateway-N (%) | RSS trung bình Gateway-1 → Gateway-N (MiB) |
| --- | ---: | ---: |
| JVM | 147,90 → 202,62 | 781,76 → 1.244,30 |
| Nginx | 6,02 → 5,17 | 27,03 → 27,17 |
| PostgreSQL | 0,53 → 0,42 | 482,10 → 574,41 |
| Redis | 0,30 → 0,30 | 36,20 → 35,94 |

RSS JVM trung bình tăng **59,17%**, lấy chênh lệch chia cho RSS Gateway-1. Hai JVM vẫn chia sẻ **4 vCPU** với cơ sở dữ liệu, Redis, Nginx và k6. Chênh lệch đo được mô tả việc thêm một replica trong cùng ngân sách host. Khả năng mở rộng khi bổ sung máy hoặc tăng phần tài nguyên cấp cho ứng dụng cần phép đo riêng. [Môi trường thực nghiệm #26](final-benchmark-issue-26.md)

### 5.3. Availability — JVM Failover

Lượt failover S3 riêng chạy qua Nginx tới hai JVM trên Kaggle. Khi đang phát tải, quy trình gửi **SIGTERM native** tới một JVM và tiếp tục lấy mẫu tiến trình, ghi nhận phản hồi HTTP và thăm dò readiness qua Gateway. Trong mục này, các đường dẫn raw của lượt failover đều nằm dưới `C4-Gateway-N/S3/failover/` của phiên `20261212T093045Z`. [Phương pháp thử failover](final-benchmark-issue-26.md#failover-c4-gateway-n)

| Chỉ số | Kết quả | Hiện vật và trường |
| --- | --- | --- |
| HTTP request và RPS | **1.500 request**, **25,00 RPS** | [k6 summary](../../benchmarks/final/20261212T093045Z/C4-Gateway-N/S3/failover/k6_S3_summary.json), `throughput.totalRequests` và `throughput.rps` |
| Phân bố HTTP | **302 HTTP 200**, **1.198 HTTP 304** | Raw `http-status-by-scenario.json`, `statuses[].status` và `requests` |
| p50 / p95 / p99 | **20,74 / 44,54 / 67,36 ms** | k6 summary, `latencyMs.p50/p95/p99` |
| Dropped và lỗi quan sát | **0** dropped iterations, **0** lỗi HTTP và **0** lỗi transport/gateway được ghi nhận | k6 summary, `droppedIterations` và `statusCodes`. [Validation](../../benchmarks/final/20261212T093045Z/C4-Gateway-N/S3/failover/validation.json), `http_500` và `transport_or_gateway_errors` |
| Readiness qua Nginx | **30/30 probe `UP`** | [Failover JSON](../../benchmarks/final/20261212T093045Z/C4-Gateway-N/S3/failover/failover.json), `probes[].readiness` |
| HTTP từ mẫu đầu tiên chỉ còn một JVM | **972 phản hồi hợp lệ**, gồm **73 HTTP 200** và **899 HTTP 304** | Raw `process_metrics_S3.csv`, `timestamp_utc` tại mẫu đầu tiên `service=java`, `proc_count=1`. Đếm `http_reqs` theo `timestamp` và `status` trong `http-metrics.csv` từ mốc này |
| Kiểm tra toàn vẹn sau lượt | Cả ba bộ đếm bằng **0** | [Integrity JSON](../../benchmarks/final/20261212T093045Z/C4-Gateway-N/S3/failover/integrity.json), `diagrams_invalid`, `versions_invalid` và `duplicate_versions` |

**Timeline.** SIGTERM được gửi khoảng 20 giây sau khi bắt đầu đo theo báo cáo #26. Probe gắn mốc `0,000 s` sau tín hiệu vẫn ghi `UP` và chưa ghi mã thoát. Probe kế tiếp gắn mốc **1,012 s** là lần đầu ghi nhận JVM đã thoát với mã **143**, trong khi Gateway vẫn `UP`. Mốc thời gian trong JSON được lấy khi bắt đầu probe. Mã thoát được quan sát sau khi đọc readiness. Do đó, **1,012 s là mốc của probe**, còn thời điểm Nginx chuyển request và thời điểm hoàn tất drain chưa được định vị. [Báo cáo #26](final-benchmark-issue-26.md#failover-c4-gateway-n) · [Các trường thời gian và mã thoát](../../benchmarks/final/20261212T093045Z/C4-Gateway-N/S3/failover/failover.json)

Theo mẫu tiến trình, lúc **18:36:29,853448** vẫn còn hai JVM và lúc **18:36:30,863143** là mẫu đầu tiên chỉ còn một JVM, theo giờ Việt Nam ngày 12/12/2026. Đối chiếu timestamp với dữ liệu HTTP cho thấy 972 phản hồi hợp lệ từ mốc mẫu thứ hai đến hết lượt. Kết quả xác nhận Gateway tiếp tục nhận và trả lời request khi còn một bản sao trong lượt S3 đã thử. Raw `process_metrics_S3.csv` lưu thời gian theo UTC và `http-metrics.csv` ghi timestamp theo epoch mili giây.

ADR-0015 ghi nhận phép thử lịch sử riêng qua Docker, trong đó `docker kill` một container app và phục hồi phản hồi `200` sau **2.304 ms**. Phép thử #26 dùng tín hiệu native và có cách quan sát khác. Hai kết quả được trình bày theo từng môi trường. Chưa có bằng chứng `docker stop` dưới tải trong #26. [Kết quả Docker lịch sử](../adr/0015-nginx-api-gateway-routing-offloading-gatekeeper.md) · [Phạm vi thử nghiệm #26](final-benchmark-issue-26.md#failover-c4-gateway-n)

### 5.4. Redis Fallback và Graceful Shutdown

Cache sơ đồ và cache share token xử lý lỗi đọc Redis như một lần miss để đường nghiệp vụ truy vấn PostgreSQL. Adapter ghi nhận lỗi qua metric. Rate Limiting dùng **fail-open** khi Redis không khả dụng, cho phép request xác thực tiếp tục và tăng bộ đếm lỗi. Cách này duy trì khả năng xử lý xác thực trong lúc lớp giới hạn tần suất dùng Redis bị gián đoạn. [ADR-0009 về hạ tầng Redis](../adr/0009-redis-cache-infrastructure-and-conditional-readiness.md) · [ADR-0010 về cache sơ đồ](../adr/0010-redis-cache-aside-and-after-commit-eviction.md) · [ADR-0011 về cache share token](../adr/0011-redis-share-token-cache-and-immediate-revocation.md) · [ADR-0017 về Rate Limiting](../adr/0017-redis-distributed-auth-rate-limiting.md)

Readiness kiểm tra PostgreSQL và thêm Redis PING khi ít nhất một trong ba cờ `readCache`, `shareTokenCache` hoặc `rateLimiting` bật. Khi cả ba cờ tắt, Redis indicator bỏ qua PING. Test fixture có assertion cho cache fallback, Rate Limiting fail-open, readiness trả `503 DOWN` và liveness giữ `200 UP` khi Redis không kết nối được. Các assertion này mô tả hành vi kỳ vọng của fixture. Lượt S3 failover chỉ dừng JVM và để Redis tiếp tục chạy. [Mã readiness indicator](../../src/main/java/com/diagramio/infrastructure/cache/RedisReadinessHealthIndicator.java) · [Fixture Redis cache](../../src/test/java/com/diagramio/e2e/RedisUnavailableFallbackE2eTest.java) · [Fixture Rate Limiting](../../src/test/java/com/diagramio/e2e/AuthRateLimitRedisUnavailableE2eTest.java)

Thời gian **150 ms** là cấu hình mặc định cho cả Redis connect timeout và command timeout qua `REDIS_TIMEOUT`. Thời gian fallback của request còn phụ thuộc loại lỗi, thời gian chờ kết nối và truy vấn PostgreSQL tiếp theo. Chưa có phép đo xác nhận fallback **dưới 100 ms** khi ngắt Redis giữa lúc có tải. [Cấu hình Redis](../../src/main/resources/application.yml) · [Ngưỡng QAS-AVAIL-01](README.md)

App cấu hình `server.shutdown: graceful` và mặc định **30 giây cho mỗi phase shutdown** qua `SHUTDOWN_TIMEOUT`. Docker Compose cho container app **35 giây** dừng trước khi buộc ngắt. Các giá trị này là giới hạn cấu hình. Failover #26 xác nhận dịch vụ vẫn phản hồi với một JVM còn sống, còn request đang xử lý trên JVM nhận SIGTERM chưa được theo dõi tới khi hoàn tất. Chưa xác nhận thời gian drain thực tế **không quá 30 giây**. [Cấu hình Spring Boot](../../src/main/resources/application.yml) · [Cấu hình Compose](../../docker-compose.yml) · [Ngưỡng QAS-AVAIL-01](README.md)

## 6. Đối chiếu kết quả với 8 QAS

### 6.1. Phương pháp đánh giá

Ngưỡng và phạm vi từng tiêu chí lấy theo hợp đồng Phase 2. Đánh giá trên từng dòng có hiệu lực trong phạm vi ghi ở dòng đó. Kết luận cấp QAS xét toàn bộ tiêu chí bắt buộc. Nếu bằng chứng xác định ít nhất một tiêu chí bắt buộc không đạt, kết luận cấp QAS là **Chưa đạt mục tiêu**. [Hợp đồng tám QAS](README.md)

| Trạng thái | Cách áp dụng |
| --- | --- |
| **Đạt yêu cầu** | Bằng chứng xác nhận tiêu chí đạt trong phạm vi đã nêu. Một QAS chỉ đạt toàn bộ khi đủ bằng chứng cho mọi tiêu chí bắt buộc. |
| **Đạt một phần** | Một phần yêu cầu đã được xác nhận. Phần còn lại thiếu bằng chứng hoặc chưa được kiểm chứng trong đúng điều kiện yêu cầu. |
| **Chưa đạt mục tiêu** | Bằng chứng cho thấy ít nhất một tiêu chí bắt buộc không đạt ngưỡng hoặc hành vi yêu cầu. |
| **Chưa đủ bằng chứng** | Chưa đủ dữ liệu để xác định tiêu chí đạt hay không đạt. |

Bằng chứng gồm thực đo **#26 tại `63c436a`**, kết quả lịch sử đã lưu, mã nguồn và cấu hình trên nền `e012f84`, assertion đã rà soát và kết quả kiểm thử cục bộ ngày **15/12/2026** trên working tree Issue #27. Assertion mô tả hành vi được kiểm tra. Kết quả thực thi xác nhận các ca trong phạm vi lượt chạy được ghi nhận. Kết luận dưới tải và trạng thái GitHub Actions cần bằng chứng riêng ở đúng môi trường. [SHA #26](../../benchmarks/final/20261212T093045Z/commit.txt) · [Kết quả thực đo](final-benchmark-issue-26.md) · [Kiểm thử trước bàn giao](#103-kiểm-thử-cục-bộ-trước-bàn-giao)

### 6.2. Bảng tổng hợp tám QAS

| QAS | Kết luận | Bằng chứng chính | Khoảng trống quyết định |
| --- | --- | --- | --- |
| QAS-PERF-01 | **Đạt một phần** | S1 cải thiện RPS và p95. Fixture PUT giảm SQL. Xem mục 4.1. | Thiếu xác nhận đầy đủ tỷ lệ lỗi và bất biến dưới tải, byte JSONB qua JDBC và CPU riêng của serialization. |
| QAS-PERF-02 | **Đạt một phần** | S2 p95 giảm 99,71%. Fixture xác nhận projection, SQL danh sách và execution plan đã thử. Xem mục 4.2. | Chưa có execution plan đầy đủ trên dataset #26. Nhánh version history trong S2 chạy không phân trang. |
| QAS-PERF-03 | **Chưa đạt mục tiêu** | Đạt hit rate từng cache. p95 nội bộ `304` vượt ngưỡng và p95 tổng S3 chỉ giảm 35,45%. Xem mục 4.3. | Hai ngưỡng latency không đạt. Còn thiếu số SELECT riêng tương ứng với từng cache. |
| QAS-SEC-01 | **Đạt một phần** | Rate Limiting từ chối flood, p95 luồng đọc hợp lệ giảm. Xem mục 4.4. | Chưa kích hoạt Bulkhead shedding, chưa đo luồng ghi hợp lệ và chưa ghi đủ header/body của phản hồi từ chối. |
| QAS-SEC-02 | **Chưa đạt mục tiêu** | Hợp đồng toàn body trên 2 MB trả `413` khác trần HTTP 3 MiB và lỗi `400` khi riêng `data` vượt 2 MiB. [ADR-0020](../adr/0020-http-request-body-limits.md) | Giới hạn body không đạt hợp đồng. Thu hồi xuyên hai JVM và startup production với image bàn giao cần xác nhận riêng. |
| QAS-AVAIL-01 | **Đạt một phần** | S3 tiếp tục phục vụ sau SIGTERM native tới một JVM, với 30/30 probe `UP`. Xem mục 5.3–5.4. | Chưa đo thời gian chuyển mạch, drain và Redis fallback khi ngắt Redis dưới tải. |
| QAS-SCALE-01 | **Chưa đạt mục tiêu** | Có topology nhiều replica và E2E lịch sử qua Gateway. Một số percentile vượt cả hai vế overhead. Xem mục 5.1–5.2. | Ngưỡng overhead không đạt. Lượt E2E cục bộ chạy trực tiếp vào app. Qua Gateway mới xác nhận HTTP 200 khi xuất YAML ở working tree Issue #27. |
| QAS-DEPLOY-01 | **Đạt một phần** | Lượt cục bộ đạt **964/964** test toàn suite và **269/269** test trong nhóm E2E chạy với tám thuộc tính JVM đặt `false`. Hai image build được, ba cấu hình Compose kiểm tra hợp lệ. Xem mục 10.3. | Chưa chứng minh tái lập chính xác C0, bảo mật telemetry đầy đủ hay GitHub Actions thành công ở SHA nghiệm thu. |

Kết quả đánh giá cho thấy các chiến thuật kiến trúc đã mang lại những cải thiện đáng kể về hiệu năng, bảo mật và khả dụng so với baseline. Tuy nhiên, một số tiêu chí vẫn cần tiếp tục tối ưu hoặc bổ sung bằng chứng thực nghiệm để đáp ứng đầy đủ các mục tiêu chất lượng đã đề ra.

### 6.3. Đối chiếu chi tiết

#### QAS-PERF-01 — Hiệu năng đường ghi

| Tiêu chí | Ngưỡng yêu cầu | Kết quả và bằng chứng | Phạm vi xác minh | Đánh giá |
| --- | --- | --- | --- | --- |
| Tỷ lệ lỗi | **0,0%** | S1 ghi nhận status nghiệp vụ kỳ vọng, 0 `500`, 0 lỗi transport/gateway được theo dõi và 0 dropped. Summary thiếu `http_req_failed` và kết quả đầy đủ của `checks`. Xem mục 3.4. [Summary #26](../../benchmarks/final/20261212T093045Z/summary.csv) | Thực đo #26 S1 | **Đạt một phần** |
| Optimistic locking | Bảo toàn **100%** bất biến `409` | Mã cập nhật có điều kiện theo version. Test có assertion PUT stale và PUT cạnh tranh trên cùng version. S1 chưa kiểm chứng đầy đủ tình huống này dưới tải. [Test Write Optimization](../../src/test/java/com/diagramio/e2e/WriteOptimizationEnabledE2eTest.java) | Mã nguồn và assertion | **Đạt một phần** |
| Atomic restore | Bảo toàn **100%** bất biến restore nguyên tử | Backup và ghi đè trong một giao dịch có khóa dòng. Có assertion về trạng thái sau restore và restore đồng thời. Kiểm tra toàn vẹn cuối lượt chưa xác nhận rollback khi lỗi giữa hai bước. [ADR-0016](../adr/0016-postgresql-write-path-optimization.md) · [Test đồng thời](../../src/test/java/com/diagramio/infrastructure/WriteOptimizationConcurrencyTest.java) | Thiết kế, assertion và kiểm tra cuối lượt #26 | **Đạt một phần** |
| SQL mỗi PUT | Giảm số câu SQL | Fixture PUT Bearer giảm **3→2 SQL**. Số SQL/vòng ở mục 4.1 gộp cả vòng nghiệp vụ. [ADR-0016](../adr/0016-postgresql-write-path-optimization.md) | Kết quả fixture PostgreSQL | **Đạt yêu cầu** |
| Hướng truyền JSONB | Một chiều với PUT, snapshot và restore | PUT bỏ lần đọc `data` cũ. Snapshot/restore sao chép trong PostgreSQL rồi trả dữ liệu cần cho phản hồi. Backup của restore chỉ trả metadata. [ADR-0016](../adr/0016-postgresql-write-path-optimization.md) | Mã và fixture đường thành công khi tối ưu bật | **Đạt yêu cầu** |
| Byte JSONB qua JDBC | Giảm **≥50%** giữa JVM và DB | Đã xác định số SQL và đường đi của payload. Chưa đo byte JDBC trước/sau theo thao tác. Xem mục 4.1. [ADR-0016](../adr/0016-postgresql-write-path-optimization.md) | Thiếu phép đo trong #26 | **Chưa đủ bằng chứng** |
| CPU serialization | Giảm **≥30%** | #30 giữ cơ chế hiện tại. Microbenchmark Windows cho kết quả khác nhau theo payload và chưa xác nhận mức giảm trên workload đại diện. [ADR-0022](../adr/0022-retain-raw-json-serialization.md) | Microbenchmark lịch sử; #26 chỉ có CPU toàn JVM | **Chưa đủ bằng chứng** |
| RPS và p95 | Cả hai cải thiện rõ so với C0 | C0→C1 tăng **53,16% RPS**, giảm **35,02% p95**. Xem mục 4.1 về các thay đổi đồng thời và tải của k6. [Comparisons #26](../../benchmarks/final/20261212T093045Z/comparisons.csv) | Thực đo #26 S1, cùng 4 VU | **Đạt yêu cầu** |

#### QAS-PERF-02 — Hiệu năng danh sách, tìm kiếm và lịch sử

| Tiêu chí | Ngưỡng yêu cầu | Kết quả và bằng chứng | Phạm vi xác minh | Đánh giá |
| --- | --- | --- | --- | --- |
| Đọc JSONB ở danh sách và kiểm quyền metadata | **0 lần** đọc `data` | Fixture danh sách khi bật projection có 0 SQL đọc `data`. Đường kiểm quyền metadata và projection lịch sử lấy các cột cần thiết. [ADR-0004](../adr/0004-cqrs-lite-diagram-list-projection.md) · [ADR-0005](../adr/0005-version-history-projection-and-pagination.md) · [ADR-0006](../adr/0006-diagram-access-metadata.md) | Fixture danh sách và mã metadata/projection | **Đạt yêu cầu** |
| SQL phân trang danh sách | Từ tối đa 4 xuống **≤2 SQL** | Fixture danh sách sơ đồ đã thử giảm **3→2 SQL**, gồm projection và `COUNT`. S2 chưa đo nhánh lịch sử có phân trang. Xem mục 4.2. [ADR-0004](../adr/0004-cqrs-lite-diagram-list-projection.md) · [Script S2](../../loadtest/k6/s2_list_search_open.js) | Fixture danh sách sơ đồ | **Đạt yêu cầu** |
| Execution plan B-tree và GIN | `Index Scan`/`Bitmap Index Scan`, **0 `Seq Scan`** trên truy vấn đích | Fixture B-tree và tìm kiếm GIN ASCII/tiếng Việt có plan đạt. Chưa có plan đầy đủ trên dữ liệu #26. Xem mục 4.2. [ADR-0007](../adr/0007-btree-indexes-for-diagram-lists-and-shares.md) · [ADR-0008](../adr/0008-pg-trgm-gin-index-for-title-search.md) | Fixture PostgreSQL 15.20 | **Đạt một phần** |
| p95 tại cùng arrival rate | Giảm **≥60%** so với C0 | C0→C1 giảm **99,71%** tại cùng tải đích 20 vòng/giây. Dropped **173→0**, nên số vòng thực phát khác nhau. [Comparisons #26](../../benchmarks/final/20261212T093045Z/comparisons.csv) · [Summary #26](../../benchmarks/final/20261212T093045Z/summary.csv) | Thực đo #26 S2 | **Đạt yêu cầu** |

#### QAS-PERF-03 — Hiệu năng đọc sơ đồ nóng

| Tiêu chí | Ngưỡng yêu cầu | Kết quả và bằng chứng | Phạm vi xác minh | Đánh giá |
| --- | --- | --- | --- | --- |
| Hit Redis | **≥80%** cho từng cache sơ đồ và share token | C2 có **1.486 hit/1.501 lần tra**, tức **99,00%** cho mỗi cache. Xem mục 4.3. Raw `C2/S3/run-1/prometheus_{before,after}_8081.txt`, `diagramio_cache_requests_total`. | Thực đo #26 S3, C2 | **Đạt yêu cầu** |
| SELECT tương ứng | Giảm **≥80%** cho các đường đọc dùng cache | Tổng SQL calls C0→C2 giảm **3.003→33**. `pg-stat-statements.csv` gộp các loại SQL nên chưa tách số SELECT từng đường đọc. Xem mục 4.3. | Thực đo #26 S3, tổng SQL | **Chưa đủ bằng chứng** |
| Kiểm quyền, ETag và body | Kiểm quyền trước khi trả `304` nếu ETag khớp, body **0 B** | C2 ghi nhận **1.199 HTTP `304`**. Mã và assertion xác nhận kiểm quyền trước khi so ETag và bỏ tạo body khi trả `304`. Xem mục 4.3. [ADR-0012](../adr/0012-http-etag-conditional-requests.md) · [Test ETag](../../src/test/java/com/diagramio/e2e/EtagConditionalRequestE2eTest.java) | Status #26 và cơ chế trong mã/test | **Đạt yêu cầu** |
| p95 nội bộ của `304` | **<15 ms** | C2 có p95 trong khoảng **(22,37; 27,96] ms** theo hai bucket kề. Xem mục 4.3. Raw `C2/S3/run-1/prometheus_{before,after}_8081.txt`, `http_server_requests_seconds_bucket{status="304"}`. | Thực đo histogram ứng dụng #26 S3 | **Chưa đạt mục tiêu** |
| Gzip cho JSON lớn | Giảm **≥65%** dung lượng truyền | Cùng response body trong fixture giảm **96,40%**. `data_received` ở #26 còn phụ thuộc tỷ lệ `200`/`304` và dữ liệu HTTP cả lượt. [ADR-0013](../adr/0013-http-gzip-compression.md) | Fixture gzip cùng nội dung | **Đạt yêu cầu** |
| p95 tổng S3 | Giảm **≥50%** so với C0 | C0→C2 giảm **35,45%**, tính từ mẫu chưa làm tròn. Xem mục 4.3 và raw `{C0,C2}/S3/run-1/http-metrics.csv`, `http_req_duration`. | Thực đo #26 S3 | **Chưa đạt mục tiêu** |

#### QAS-SEC-01 — Bảo vệ dịch vụ khi tranh chấp tài nguyên

| Tiêu chí | Ngưỡng yêu cầu | Kết quả và bằng chứng | Phạm vi xác minh | Đánh giá |
| --- | --- | --- | --- | --- |
| Từ chối auth flood | `429` khi vượt ngưỡng Rate Limiter | C3 có **1.021/1.080** request flood nhận `429`, khớp **1.021** rejection theo counter. Xem mục 4.4. [HTTP status C3/S4](../../benchmarks/final/20261212T093045Z/C3/S4/run-1/http-status-by-scenario.json) | Thực đo #26 S4 | **Đạt yêu cầu** |
| Bulkhead khi bão hòa | `503` khi Bulkhead đầy | Không có `503`, counter shedding không tăng. Test riêng có assertion cho `503` khi hết permit. [ADR-0018](../adr/0018-bcrypt-bulkhead-load-shedding.md) · [Test Bulkhead](../../src/test/java/com/diagramio/e2e/BCryptBulkheadE2eTest.java) | Assertion; S4 chưa kích hoạt shedding | **Chưa đủ bằng chứng** |
| Định dạng từ chối | `Retry-After` và JSON `ErrorResponse` trên `429`/`503` | Mã và test mô tả hai trường hợp. Hiện vật S4 chưa lưu đủ header/body để kiểm tra dưới tải. [Test Rate Limiter](../../src/test/java/com/diagramio/e2e/AuthRateLimitEnabledE2eTest.java) · [Test Bulkhead](../../src/test/java/com/diagramio/e2e/BCryptBulkheadE2eTest.java) | Mã nguồn và assertion | **Đạt một phần** |
| Lỗi máy chủ | **0 HTTP `500`**, gồm traffic hợp lệ | C3/S4 ghi 0 `500`. `429` là phản hồi bảo vệ dự kiến và vẫn nằm trong phân bố status. [Summary #26](../../benchmarks/final/20261212T093045Z/summary.csv) · [Status C3/S4](../../benchmarks/final/20261212T093045Z/C3/S4/run-1/http-status-by-scenario.json) | Request thực phát trong #26 S4 | **Đạt yêu cầu** |
| Độ mạnh BCrypt | Giữ nguyên strength | Encoder giữ **strength 10** khi bật Bulkhead. [Cấu hình BCrypt](../../src/main/java/com/diagramio/config/AuthConfig.java) · [ADR-0018](../adr/0018-bcrypt-bulkhead-load-shedding.md) | Mã triển khai | **Đạt yêu cầu** |
| Luồng đọc và ghi hợp lệ | p95 ổn định, tránh mức nhiều giây/timeout như C0, **0% `500`** | Legit p95 C0→C3 **5.681,45→32,94 ms**. C3 phục vụ **721 GET hợp lệ** và không có `500`. Script legit chỉ đọc. Xem mục 4.4. [Comparisons #26](../../benchmarks/final/20261212T093045Z/comparisons.csv) · [Script S4](../../loadtest/k6/s4_mixed_auth_flood_open.js) | Thực đo #26 S4, chỉ nhánh đọc | **Đạt một phần** |

Hợp đồng QAS-SEC-01 mô tả giới hạn đối với IP/tài khoản vượt ngưỡng. Rate Limiter hiện tại dùng khóa Redis theo **endpoint và IP nguồn**, không có bộ đếm riêng theo tài khoản. Kết quả S4 xác nhận hành vi từ chối trong phạm vi khóa đã triển khai. [Hợp đồng QAS-SEC-01](README.md) · [Mã Rate Limiter](../../src/main/java/com/diagramio/infrastructure/security/RedisAuthRateLimiter.java)

#### QAS-SEC-02 — Thu hồi quyền, replay và phòng thủ chiều sâu

| Tiêu chí | Ngưỡng yêu cầu | Kết quả và bằng chứng | Phạm vi xác minh | Đánh giá |
| --- | --- | --- | --- | --- |
| Revoke và downgrade share token xuyên replica | **100%** từ request kế tiếp trên mọi node, `404`/`403` | Cache dùng chung được xóa sau commit. Fixture dùng hai bộ service/filter trên cùng Redis, có `404` khi mở link đã thu hồi và `403` khi sửa sau downgrade. Token qua header trên sơ đồ private có thể cho `401` khi caller vô danh. Nếu eviction lỗi, mục cũ có thể tồn tại tới TTL mặc định **300 s**. [ADR-0011](../adr/0011-redis-share-token-cache-and-immediate-revocation.md) · [Fixture share cache](../../src/test/java/com/diagramio/e2e/ShareTokenCacheE2eTest.java) | Cơ chế và fixture, chưa kiểm chứng đủ trên hai JVM thật | **Đạt một phần** |
| Refresh token replay | `401` và vô hiệu hóa **100%** refresh token còn lại cùng family trong một giao dịch | Khóa dòng gốc để tuần tự hóa, thu hồi family và commit trước khi trả lỗi. Test có assertion cho replay và hai request dùng cùng token, trong đó token kế nhiệm cũng bị vô hiệu hóa. [ADR-0019](../adr/0019-refresh-token-family-revocation.md) · [AuthE2eTest](../../src/test/java/com/diagramio/e2e/AuthE2eTest.java) | Mã triển khai và `AuthE2eTest` đạt **41/41** trong lượt cục bộ mục 10.3 | **Đạt yêu cầu** |
| Giới hạn toàn body, kể cả chunked | **>2 MB** trả `413` | Nginx và Spring mặc định **3 MiB = 3.145.728 B** cho toàn body. App kiểm `Content-Length` và đếm byte thực tế với chunked. Riêng `data` vượt **2 MiB = 2.097.152 B** khi toàn body còn dưới trần HTTP trả **`400`**. Cấu hình và fixture hiện tại khác ngưỡng `413` của QAS. [ADR-0020](../adr/0020-http-request-body-limits.md) · [Nginx](../../nginx/nginx.conf) | Mã/cấu hình mặc định và fixture fixed-length/chunked | **Chưa đạt mục tiêu** |
| JSON lồng sâu | Chặn JSON lồng sâu theo kịch bản QAS | Jackson MVC và domain áp dụng giới hạn độ sâu tối đa **200**. JSON quá sâu trong body hợp lệ về kích thước trả `400`. Hợp đồng mô tả kích thích này mà chưa ấn định độ sâu riêng. [ADR-0020](../adr/0020-http-request-body-limits.md) · [Test body limit](../../src/test/java/com/diagramio/e2e/RequestBodyLimitE2eTest.java) | Mã và fixture API lịch sử | **Đạt yêu cầu** |
| Mật khẩu quá dài | **>72 byte UTF-8** trả `400`/`401`, **0 `500`** | Validator đếm byte UTF-8. ADR ghi các ca biên 72/73 byte gồm Unicode. Các ca vượt trần ở đăng ký, đăng nhập và đổi mật khẩu trả `400`. [ADR-0014](../adr/0014-bcrypt-password-utf8-byte-limit.md) | Kết quả lịch sử #25 | **Đạt yêu cầu** |
| JWT secret production | Profile `prod` thiếu/yếu secret phải fail-fast **100%** | Initializer chạy trước khi tạo bean, từ chối thiếu, rỗng, dưới **32 byte UTF-8** hoặc trùng giá trị mẫu. Bộ test cục bộ có ca kiểm tra các giá trị bị từ chối và thông báo lỗi không tiết lộ giá trị bí mật. `compose config --quiet` với biến giả chỉ xác nhận cấu hình hợp lệ. Chưa kiểm chứng startup production với image bàn giao. [ADR-0021](../adr/0021-production-profiles-and-secret-validation.md) · [Test startup](../../src/test/java/com/diagramio/config/StartupSecretValidatorTest.java) | Mã và kiểm thử cục bộ theo quy tắc validator; chưa xác nhận startup image prod | **Đạt một phần** |

#### QAS-AVAIL-01 — Failover và Redis fallback

| Tiêu chí | Ngưỡng yêu cầu | Kết quả và bằng chứng | Phạm vi xác minh | Đánh giá |
| --- | --- | --- | --- | --- |
| Chuyển sang replica sống | Nginx chuyển hướng **≤5 s** | `docker kill` lịch sử phục hồi `200` sau **2.304 ms**. Trong #26, **1,012 s** là mốc probe đầu tiên ghi JVM đã thoát và Gateway vẫn `UP`. Thời điểm chuyển mạch chưa được đo chính xác. Xem mục 5.3. [ADR-0015](../adr/0015-nginx-api-gateway-routing-offloading-gatekeeper.md) · [Failover #26](final-benchmark-issue-26.md#failover-c4-gateway-n) | Docker lịch sử và SIGTERM native #26 | **Đạt một phần** |
| Drain khi nhận SIGTERM | **≤30 s** | Spring cấu hình **30 s mỗi phase**, Compose cho app **35 s**. Thiếu timestamp hoàn tất request trên JVM nhận tín hiệu. Xem mục 5.4. [Cấu hình app](../../src/main/resources/application.yml) · [Compose](../../docker-compose.yml) | Cấu hình; chưa đo drain | **Chưa đủ bằng chứng** |
| Lỗi và duy trì dịch vụ | Tỷ lệ lỗi chuyển mạch **≤0,5%**, **0** sập toàn cục | **1.500** request đều trả `200`/`304`, 0 dropped, 0 lỗi transport/gateway quan sát. Có **972** phản hồi hợp lệ từ mẫu đầu tiên chỉ còn một JVM và **30/30** probe `UP`. Xem mục 5.3. [Hiện vật failover #26](final-benchmark-issue-26.md#failover-c4-gateway-n) | Thực đo #26 S3, mất một JVM native | **Đạt yêu cầu** |
| Redis fallback | Về PostgreSQL trong **<100 ms**, **0% `500`** | Có cache fallback và Rate Limiting fail-open với metric lỗi, cùng fixture khi Redis không truy cập được. **150 ms** là connect/command timeout mặc định. Chưa có độ trễ thực đo khi ngắt Redis dưới tải. [ADR-0009](../adr/0009-redis-cache-infrastructure-and-conditional-readiness.md) · [Fixture fallback](../../src/test/java/com/diagramio/e2e/RedisUnavailableFallbackE2eTest.java) | Mã/cấu hình và assertion; #26 chỉ dừng JVM | **Đạt một phần** |
| Readiness khi Redis lỗi | Phản ánh đúng khi tính năng Redis bật | Có assertion readiness `503 DOWN` và liveness `200 UP`. Indicator bỏ Redis PING khi cả ba cờ dùng Redis tắt. Xem mục 5.4. [Readiness indicator](../../src/main/java/com/diagramio/infrastructure/cache/RedisReadinessHealthIndicator.java) · [Fixture Redis](../../src/test/java/com/diagramio/e2e/RedisUnavailableFallbackE2eTest.java) | Mã và assertion; chưa có outage dưới tải tại HEAD | **Đạt một phần** |

#### QAS-SCALE-01 — Gatekeeper và Gateway overhead

| Tiêu chí | Ngưỡng yêu cầu | Kết quả và bằng chứng | Phạm vi xác minh | Đánh giá |
| --- | --- | --- | --- | --- |
| Topology, Offloading và Gatekeeper | So sánh 1 app Direct với Gateway 1 app và N app. Nginx giới hạn body, nén ở biên và chuyển forwarded headers. | #26 có Direct, Gateway-1 và Gateway-N với **1/1/2 JVM**. Gateway nén tại Nginx. Cấu hình Nginx giới hạn body và chuyển forwarded headers. [Ma trận #26](../../benchmarks/final/20261212T093045Z/matrix.json) · [Nginx](../../nginx/nginx.conf) | Topology #26 và cấu hình triển khai | **Đạt yêu cầu** |
| Cô lập cổng dữ liệu | **0 port** PostgreSQL/Redis lộ ra host ngoài ở triển khai chuẩn | Compose chuẩn dùng mạng nội bộ cho DB/Redis. Override dev mới publish cổng DB/Redis. ADR ghi kiểm tra Gatekeeper. [Compose chuẩn](../../docker-compose.yml) · [Compose dev](../../docker-compose.dev.yml) · [ADR-0015](../adr/0015-nginx-api-gateway-routing-offloading-gatekeeper.md) | Cấu hình chuẩn và kiểm tra lịch sử | **Đạt yêu cầu** |
| `shareUrl` | Trỏ đúng địa chỉ ngoài của Gateway | ADR ghi URL có đúng địa chỉ/cổng ngoài và truy cập qua Gateway trả `200`. [ADR-0015](../adr/0015-nginx-api-gateway-routing-offloading-gatekeeper.md) | Kết quả lịch sử qua Gateway | **Đạt yêu cầu** |
| Phase 1 E2E qua Gateway | **100%** bộ E2E Phase 1 đạt | ADR ghi **262/262** test qua Gateway với hai app và một số cờ ON. Lượt **269/269** ở mục 10.3 gọi trực tiếp app. HTTP `200` khi xuất OpenAPI qua Gateway chỉ bổ sung bằng chứng cho đường tài liệu API. [ADR-0015](../adr/0015-nginx-api-gateway-routing-offloading-gatekeeper.md) | Kết quả lịch sử; chưa chạy lại đủ bộ qua Gateway trên working tree Issue #27 | **Đạt yêu cầu** |
| Overhead p50/p95 | Báo cáo Direct so với Gateway. Từng percentile **≤5 ms HOẶC ≤10%** | Gateway-1 trượt p50/p95 S3 và p95 S4. Riêng p95 S3 tăng **14,28 ms / 43,78%** từ mẫu chưa làm tròn. Gateway-N trượt p50/p95 ở S1 và S3, cùng p95 ở S4. Xem mục 5.1–5.2. Raw `C4-*/<Sx>/run-1/http-metrics.csv`, `http_req_duration`. | Thực đo #26 localhost Kaggle, từng percentile | **Chưa đạt mục tiêu** |

#### QAS-DEPLOY-01 — Feature flags, observability và CI

| Tiêu chí | Ngưỡng yêu cầu | Kết quả và bằng chứng | Phạm vi xác minh | Đánh giá |
| --- | --- | --- | --- | --- |
| Điều khiển tám chiến thuật | Bật/tắt từng cờ qua biến môi trường, không sửa mã | Tám cờ ở mục 2.4 mặc định OFF và có biến môi trường trong Compose. Full suite cục bộ bao gồm `FeatureConfigTest`, với kiểm tra mặc định và bật từng cờ độc lập. [Cấu hình app](../../src/main/resources/application.yml) · [Compose](../../docker-compose.yml) · [Test binding](../../src/test/java/com/diagramio/config/FeatureConfigTest.java) | Mã/cấu hình và full suite cục bộ | **Đạt yêu cầu** |
| Tái lập C0 khi OFF | Tắt toàn bộ cờ phải tái lập **chính xác hành vi C0** | Cờ OFF chọn đường thực thi tương ứng. C0 #26 còn dùng bộ chỉ mục baseline chuẩn bị riêng. Tắt cờ trên bản hiện tại giữ migrations, các hành vi luôn bật và mã Async Export. Lượt **269/269** xác nhận tương thích của nhóm E2E đã chạy. Chưa có đối chiếu cấu hình và hành vi với C0. [Định nghĩa C0](final-benchmark-issue-26.md) · [ADR-0023](../adr/0023-async-diagram-export-queue.md) | C0 #26 so với mã/cấu hình HEAD | **Đạt một phần** |
| Phase 1 E2E khi OFF | **100%** test Phase 1 đạt khi tám cờ OFF | **269/269** test đạt trên bảy lớp Phase 1 và `ObservabilityE2eTest`, với tám thuộc tính JVM `diagramio.features.*` đặt `false`. Các lớp và kết quả chi tiết được ghi ở mục 10.3. | Trực tiếp app cục bộ trên working tree Issue #27, trong phạm vi các lớp đã chạy | **Đạt yêu cầu** |
| Probes và Prometheus độc lập với cờ | Prometheus và liveness/readiness hoạt động khi OFF. Có HTTP p95/p99, HikariCP, JVM và metrics Redis khi áp dụng. | `ObservabilityE2eTest` đạt **5/5** trong lượt OFF, bao phủ health, liveness/readiness, histogram HTTP, HikariCP, JVM/CPU và cấu hình percentile. Khi tắt ba cờ Redis, readiness bỏ Redis PING. Series theo tính năng có thể vắng khi cờ OFF. [Cấu hình Actuator](../../src/main/resources/application.yml) · [ADR-0009](../adr/0009-redis-cache-infrastructure-and-conditional-readiness.md) · [Test observability](../../src/test/java/com/diagramio/e2e/ObservabilityE2eTest.java) | Kết quả trực tiếp app khi OFF và mã cấu hình. Còn thiếu đối chiếu theo tổ hợp cờ và môi trường triển khai | **Đạt một phần** |
| Bảo mật telemetry | Không lộ thông tin nhạy cảm | Health ẩn details/components. Nginx cho qua ba đường health và chặn Prometheus từ ngoài. Handler lỗi ghi request URI, nên cần kiểm thêm log khi URL chứa token chia sẻ. Chưa kiểm chứng đầy đủ dữ liệu nhạy cảm trong metric, phản hồi và log. [Cấu hình app](../../src/main/resources/application.yml) · [Nginx](../../nginx/nginx.conf) · [Handler](../../src/main/java/com/diagramio/api/GlobalExceptionHandler.java) | Cấu hình và rà soát mã; chưa xác nhận rò rỉ thực tế | **Đạt một phần** |
| CI và đóng gói trước merge | **100%** các tầng kiểm thử và đóng gói Docker thành công | Tại máy cục bộ, full suite **964/964** đạt, build app và export worker thành công, ba cấu hình Compose trả mã `0`. Workflow GitHub dùng Java 21, chạy Maven test, build image mặc định và kiểm tra Compose. Workflow chưa có bước build riêng target worker. Chưa có kết quả GitHub Actions hoặc bằng chứng về điều kiện chặn merge theo SHA nghiệm thu. [CI](../../.github/workflows/ci.yml) · [Dockerfile](../../Dockerfile) · [Kiểm thử cục bộ](#103-kiểm-thử-cục-bộ-trước-bàn-giao) | Kiểm thử và đóng gói cục bộ. Trạng thái CI còn mở | **Chưa đủ bằng chứng** |

## 7. Trade-offs và các phương án kiến trúc không được chọn

### 7.1. Trade-offs của các chiến thuật kiến trúc

Bảng phân biệt **số liệu thực đo #26** tại `63c436a`, **kết quả fixture lịch sử** và **hệ quả suy ra từ thiết kế**. Các chi phí suy ra được ghi cùng giới hạn bằng chứng khi chưa có phép đo riêng.

| Chiến thuật | Thuộc tính chất lượng được cải thiện | Chi phí/rủi ro đánh đổi | Bằng chứng | QAS/ADR liên quan |
| --- | --- | --- | --- | --- |
| Layered Modular Monolith | Dễ duy trì ranh giới ba tầng, kiểm quyền tập trung và giao dịch ACID cho restore. | Các module trong một bản sao chia sẻ tài nguyên JVM và vòng đời phát hành. Khi nhân bản app, toàn bộ module cùng được nhân bản. | Hệ quả thiết kế. #26 dùng topology này. Chi phí so với tách dịch vụ chưa được đo đối chứng. | Nền chung của 8 QAS. [ADR-0001](../adr/0001-layered-modular-monolith-api-gateway-shared-redis.md) |
| List Projection và Pagination | Giảm dữ liệu phải đọc cho danh sách và kiểm quyền, giữ hợp đồng phân trang của client. | Offset sâu và truy vấn `COUNT` vẫn tốn công xử lý. Trang và tổng số có thể thấy hai trạng thái khác nhau nếu có ghi đồng thời. | Fixture xác nhận bỏ đọc `data` ở danh sách đã thử. Mục 4.2 ghi kết quả S2 của cả cấu hình. | PERF-02. [ADR-0004](../adr/0004-cqrs-lite-diagram-list-projection.md) · [ADR-0005](../adr/0005-version-history-projection-and-pagination.md) · [ADR-0006](../adr/0006-diagram-access-metadata.md) |
| B-tree và GIN Index | Tăng hiệu quả lọc, sắp thứ tự và tìm chuỗi con theo tiêu đề. | Duy trì chỉ mục tốn công ghi và dung lượng. Hiệu quả GIN phụ thuộc đặc điểm chuỗi tìm kiếm. | Fixture ghi nhận `Index Scan` hoặc `Bitmap Index Scan` ở các truy vấn đã thử. Chi phí ghi, lưu trữ và WAL của từng chỉ mục chưa đo riêng. | PERF-02. [ADR-0007](../adr/0007-btree-indexes-for-diagram-lists-and-shares.md) · [ADR-0008](../adr/0008-pg-trgm-gin-index-for-title-search.md) |
| PostgreSQL Write Optimization | Bớt SQL ở PUT và tránh chuyển vòng JSONB qua JVM khi sao chép snapshot/restore. | SQL chuyên biệt tăng phụ thuộc PostgreSQL. Điều kiện version, khóa dòng và giao dịch cần được giữ đúng khi thay đổi adapter. | Fixture xác nhận PUT giảm số SQL. Mục 4.1 ghi SQL/vòng của S1. Chưa đo riêng thời gian giữ khóa và số byte qua JDBC. | PERF-01. [ADR-0016](../adr/0016-postgresql-write-path-optimization.md) |
| Redis Diagram Cache và Share Token Cache | Giảm truy vấn đọc lặp và chia sẻ trạng thái cache giữa replica. | Tăng bộ nhớ cư trú, thêm một phụ thuộc mạng. Xóa cache thất bại sau commit có thể để lại dữ liệu hoặc quyền cũ. | #26 ghi nhận hit rate cao và RSS Redis tăng. Nguy cơ quyền cũ là hệ quả thiết kế của nhánh lỗi eviction, chưa được định lượng trong S3. | PERF-03, SEC-02, AVAIL-01. [ADR-0009](../adr/0009-redis-cache-infrastructure-and-conditional-readiness.md) · [ADR-0010](../adr/0010-redis-cache-aside-and-after-commit-eviction.md) · [ADR-0011](../adr/0011-redis-share-token-cache-and-immediate-revocation.md) |
| ETag | Bỏ tạo và truyền body cho biểu diễn chưa đổi. | Kiểm quyền và đọc trạng thái vẫn thực hiện trước `304`. Các thay đổi ảnh hưởng biểu diễn phải làm validator đổi tương ứng. | #26 đo số `304` và histogram nội bộ. Chi phí CPU tiết kiệm riêng của ETag chưa được tách. | PERF-03, SEC-02. [ADR-0012](../adr/0012-http-etag-conditional-requests.md) |
| Gzip tại app và Nginx | Giảm byte truyền cho JSON lớn, cho phép dời xử lý nén ra Gateway khi triển khai cụm. | Dùng CPU ở tầng nén và có chi phí đệm theo cấu hình. Đổi tầng nén làm thay đổi phân bổ tài nguyên. | Fixture gzip đo cùng một body. #26 đo cả đường HTTP khi đổi topology và vị trí nén, nên chưa phân tách CPU nén. | PERF-03, SCALE-01. [ADR-0013](../adr/0013-http-gzip-compression.md) · [ADR-0015](../adr/0015-nginx-api-gateway-routing-offloading-gatekeeper.md) |
| Rate Limiting | Chặn sớm request vượt ngưỡng để dành tài nguyên cho luồng nghiệp vụ hợp lệ. | Client chung IP và endpoint chia sẻ hạn mức. Fail-open giữ khả năng xác thực khi Redis lỗi nhưng giảm khả năng chặn flood. | #26 xác nhận `429` khớp counter rejection. Ảnh hưởng tới client chung IP và hành vi khi Redis lỗi dưới tải chưa được đo riêng. | SEC-01, AVAIL-01. [ADR-0017](../adr/0017-redis-distributed-auth-rate-limiting.md) |
| BCrypt Bulkhead | Giới hạn số phép băm đồng thời trên mỗi JVM và giữ nguyên BCrypt strength 10. | Request hợp lệ có thể phải chờ permit hoặc nhận `503`. Tăng replica cũng tăng tổng số permit trên host. | Thiết kế và assertion kiểm tra nhánh `503`. Lượt S4 chưa phát sinh shedding. | SEC-01. [ADR-0018](../adr/0018-bcrypt-bulkhead-load-shedding.md) |
| Gateway Routing và Offloading | Điều phối lưu lượng, cô lập cổng DB/Redis, xử lý nén và forwarded headers tại biên. | Thêm chặng proxy và một thành phần dùng chung phải vận hành. Retry request ghi cần tránh thực hiện lặp thao tác. | #26 đo chênh lệch đầu cuối của topology Direct/Gateway. Chi phí riêng của proxy chưa được cô lập. | SCALE-01, AVAIL-01. [ADR-0015](../adr/0015-nginx-api-gateway-routing-offloading-gatekeeper.md) |
| Replication và Graceful Shutdown | Duy trì phục vụ khi một JVM dừng, cho request đang xử lý cơ hội hoàn tất khi shutdown. | Mỗi JVM thêm RSS và pool kết nối vào DB. Mất host hoặc dịch vụ dữ liệu dùng chung có thể ảnh hưởng nhiều replica. | #26 quan sát replica còn lại tiếp tục phục vụ. Thời gian drain và scale-out trên nhiều máy chưa được đo. | AVAIL-01, SCALE-01. [ADR-0001](../adr/0001-layered-modular-monolith-api-gateway-shared-redis.md) · [Cấu hình shutdown](../../src/main/resources/application.yml) |
| Feature Flags và Observability | Điều khiển đường thực thi và rollback theo chiến thuật. Probes và metrics hỗ trợ đo và chẩn đoán. | Tăng số nhánh và tổ hợp cấu hình cần kiểm thử. Histogram có chi phí bộ nhớ theo bucket và cardinality. | Cấu hình, test binding và lượt E2E trực tiếp app ở mục 10.3 bổ sung bằng chứng cho vận hành khi OFF. Chi phí telemetry chưa đo riêng và chưa xác nhận đủ hành vi C0 khi OFF. | DEPLOY-01. [ADR-0002](../adr/0002-actuator-prometheus-observability.md) · [Test binding](../../src/test/java/com/diagramio/config/FeatureConfigTest.java) |

### 7.2. Các đánh đổi có bằng chứng định lượng

**Hiệu năng và chi phí PostgreSQL.** S1 và S2 cải thiện khi C1 bật đồng thời projection, Write Optimization và bộ chỉ mục V4/V5. Mức giảm p95 là **35,02%** ở S1 và **99,71%** ở S2, cùng phạm vi cấu hình ở mục 4.1–4.2. Fixture giải thích lợi ích của từng đường truy vấn đã thử. Chi phí cập nhật chỉ mục, dung lượng index và WAL ở đường ghi chưa được đo riêng. [So sánh #26](../../benchmarks/final/20261212T093045Z/comparisons.csv) · [ADR B-tree](../adr/0007-btree-indexes-for-diagram-lists-and-shares.md) · [ADR GIN](../adr/0008-pg-trgm-gin-index-for-title-search.md)

**Hiệu năng, bộ nhớ và tính nhất quán.** Trong S3, C0→C2 giảm tổng SQL calls **98,90%** từ **3.003 xuống 33**, và C2 đạt hit rate khoảng **99%** cho từng cache. Đây là tổng SQL, gồm nhiều loại câu lệnh. Mức giảm tải đọc đi cùng RSS Redis trung bình tăng **177,39%** ở C1→C2 khi lấy trung bình các mẫu `rss_mb` trước khi làm tròn. RSS đo bộ nhớ cư trú của tiến trình; `used_memory` phản ánh bộ nhớ theo allocator của Redis. TTL mặc định **300 giây** giới hạn thời gian mục cũ còn tồn tại khi eviction thất bại. Yêu cầu thu hồi quyền ở request kế tiếp vẫn phụ thuộc việc xóa đúng mục cache. Xem mục 4.3. [ADR-0010](../adr/0010-redis-cache-aside-and-after-commit-eviction.md) · [ADR-0011](../adr/0011-redis-share-token-cache-and-immediate-revocation.md) · Raw phiên `20261212T093045Z`, `{C1,C2}/S3/run-1/process_metrics_S3.csv`, `service=redis`.

**Băng thông và độ trễ.** S3 Direct→Gateway-1 giảm **96,45%** `data_received`, trong khi p95 tăng **14,28 ms**, tương đương **43,78%**. Số byte tính cho cả lượt HTTP. Thay đổi đường định tuyến cùng lúc với vị trí gzip khiến phép đo phản ánh đánh đổi đầu cuối giữa hai cấu hình. Chi phí riêng của proxy và nén chưa được cô lập. Xem phép tính trên mẫu chưa làm tròn ở mục 5.1. Raw phiên `20261212T093045Z`, `{C4-Direct,C4-Gateway-1}/S3/run-1/http-metrics.csv`, `data_received` và `http_req_duration`.

**Bảo mật và khả dụng.** Ở S4, C3 từ chối **94,54%** auth flood, và legit p95 C2→C3 giảm **11,37%**. Chặn trước bước xác thực bảo vệ tài nguyên cho đường đọc hợp lệ đã thử. Hạn mức theo endpoint và IP có thể ảnh hưởng nhiều client hợp lệ cùng IP. Khi Redis lỗi, fail-open ưu tiên giữ đường xác thực khả dụng và tạm giảm khả năng chặn flood. Hai chiến thuật được bật cùng lúc ở C3, và S4 chưa phát sinh Bulkhead shedding. Xem mục 4.4. [Phân bố HTTP C3/S4](../../benchmarks/final/20261212T093045Z/C3/S4/run-1/http-status-by-scenario.json) · [Comparisons #26](../../benchmarks/final/20261212T093045Z/comparisons.csv) · [ADR-0017](../adr/0017-redis-distributed-auth-rate-limiting.md)

**Khả dụng và tài nguyên.** Lượt failover S3 cho thấy dịch vụ tiếp tục phục vụ khi mất một JVM. Duy trì nhiều replica cùng phục vụ làm tăng chi phí tài nguyên. Trong lượt S3 chính, Gateway-1→Gateway-N tăng RSS JVM trung bình **59,17%**, từ **781,76 lên 1.244,30 MiB**. Hai replica chia sẻ host **4 vCPU**. Phạm vi đo xác nhận hành vi khi mất một tiến trình trên host, còn scale-out sang nhiều máy cần phép đo riêng. Xem mục 5.2–5.3. [Hiện vật failover](final-benchmark-issue-26.md#failover-c4-gateway-n) · Raw phiên `20261212T093045Z`, `{C4-Gateway-1,C4-Gateway-N}/S3/run-1/process_summary_S3.json`, `java.avgRssMb`.

**Khả năng triển khai và độ phức tạp.** Feature flags cho phép thay đổi đường thực thi hoặc rollback từng chiến thuật trên cùng bản build. Đổi lại, các cặp ON/OFF và tổ hợp cờ làm tăng phạm vi kiểm thử. Cấu hình, test binding và lượt chạy trực tiếp app với tám thuộc tính JVM đặt `false` được ghi ở mục 10.3. Chi phí hồi quy chưa được định lượng. Tắt toàn bộ cờ vẫn cần đối chiếu hành vi với C0, do C0 của #26 còn phụ thuộc bộ chỉ mục và topology. Xem mục 2.4 và QAS-DEPLOY-01 trong mục 6.3. [Định nghĩa C0 của #26](final-benchmark-issue-26.md) · [Test binding cờ](../../src/test/java/com/diagramio/config/FeatureConfigTest.java)

### 7.3. Các phương án kiến trúc không được chọn

Lý do không chọn trong bảng lấy từ ADR-0001 và gắn với workload, hợp đồng API và ngân sách tài nguyên của DiagramIO Phase 2. Lợi ích tiềm năng và điều kiện xem xét lại là nhận định phân tích bổ sung. [ADR-0001, các phương án đã cân nhắc](../adr/0001-layered-modular-monolith-api-gateway-shared-redis.md)

| Phương án | Lợi ích tiềm năng | Chi phí và lý do không chọn | Giải pháp hiện tại | Điều kiện xem xét lại |
| --- | --- | --- | --- | --- |
| Microservices | Triển khai và mở rộng riêng từng miền, cô lập tải phát sinh ở một chức năng. | Theo ADR-0001, tách Auth, Diagram, Version và Share với DB riêng làm kiểm quyền qua ranh giới mạng và tăng độ phức tạp để bảo toàn giao dịch restore. Nhiều JVM cùng hạ tầng điều phối tiêu tốn thêm tài nguyên trên host 4 vCPU. | Layered Modular Monolith với kiểm quyền tập trung và restore trong một giao dịch PostgreSQL. | Có nhu cầu mở rộng hoặc phát hành độc lập đã đo được, ranh giới dữ liệu rõ và cơ chế bảo toàn các bất biến xuyên miền. |
| Event Sourcing | Lưu lịch sử ở cấp sự kiện, hỗ trợ audit, replay và dựng lại mô hình đọc. | Theo ADR-0001, API hiện dùng PUT toàn trạng thái có version và lưu snapshot. Projection bất đồng bộ làm tăng độ phức tạp và có thể ảnh hưởng đọc sau ghi hoặc tính chính xác của ETag. | Giữ trạng thái hiện hành và snapshot trong PostgreSQL, dùng projection metadata và sao chép JSONB trong DB. | Audit ở cấp thao tác hoặc replay trở thành yêu cầu cốt lõi, đồng thời có giải pháp giữ semantics đọc sau ghi, restore và ETag. |
| Database Sharding | Phân tán tải ghi và dung lượng khi một primary chạm giới hạn. | Theo ADR-0001, shard theo chủ sở hữu làm truy vấn danh sách public phải đọc nhiều shard. Shard theo diagram làm phân tán danh sách theo chủ. Tra cứu bằng share token còn cần xác định shard trước. Chi phí đó chưa phù hợp quy mô mục tiêu. | Một PostgreSQL primary với B-tree/GIN, projection, cache và pool kết nối theo bản sao. | Bằng chứng cho thấy giới hạn ghi hoặc lưu trữ của primary sau tối ưu, và có khóa shard phù hợp cùng phương án cho danh sách public và share link. |
| Sidecar | Chuẩn hóa proxy, TLS hoặc telemetry sát từng replica, đặc biệt khi có nhiều runtime. | Theo ADR-0001, thêm proxy cạnh mỗi app Java đồng nhất trên một host Compose làm tăng số tiến trình, thêm chặng loopback và cạnh tranh tài nguyên. | Nginx xử lý các chức năng biên dùng chung. Actuator, Bulkhead và adapter Redis chạy trong app. | Có nhiều runtime hoặc yêu cầu chính sách liên dịch vụ theo workload, cùng phép đo cho thấy ngân sách vận hành và độ trễ đáp ứng được. |

### 7.4. Rủi ro kiến trúc còn tồn tại

| Rủi ro | Biện pháp hiện có | Đề xuất cải tiến hoặc kiểm chứng tiếp |
| --- | --- | --- |
| Quyền chia sẻ cũ khi xóa cache thất bại | Redis dùng chung và xóa cache sau commit. TTL giới hạn thời gian tồn tại của mục cache cũ, còn metric lỗi hỗ trợ phát hiện sự cố eviction. [ADR-0011](../adr/0011-redis-share-token-cache-and-immediate-revocation.md) | Kiểm thử request kế tiếp qua hai JVM sau revoke/downgrade, kể cả khi thao tác xóa cache thất bại. Đánh giá cơ chế thử lại việc xóa và đo thời gian quyền cũ còn hiệu lực. |
| Redis outage dồn tải đọc về PostgreSQL | Cache fallback đọc DB, Rate Limiting fail-open có metric lỗi, readiness kiểm tra Redis theo cờ. [ADR-0009](../adr/0009-redis-cache-infrastructure-and-conditional-readiness.md) · [ADR-0017](../adr/0017-redis-distributed-auth-rate-limiting.md) | Đo khi ngắt Redis giữa lúc có tải. Theo dõi latency fallback, lỗi HTTP, mức sử dụng pool DB và áp lực lên BCrypt trong cùng cửa sổ. |
| Lỗi tại thành phần hạ tầng dùng chung | Nginx điều phối giữa các replica app và cô lập cổng dữ liệu. PostgreSQL primary giữ giao dịch nghiệp vụ. Lượt #26 xác nhận phạm vi mất một JVM. [ADR-0001](../adr/0001-layered-modular-monolith-api-gateway-shared-redis.md) · [Failover #26](final-benchmark-issue-26.md#failover-c4-gateway-n) | Đánh giá riêng sự cố Gateway, primary và host. Nếu yêu cầu khả dụng mở rộng sang các lớp này, kiểm chứng topology với vùng lỗi độc lập trước khi nghiệm thu. |
| CPU, RSS và kết nối DB khi tăng replica | Có giới hạn pool HikariCP theo ứng dụng và cấu hình graceful shutdown. Mục 5.2 ghi RSS và CPU của lần thêm JVM trên cùng host. [Cấu hình app](../../src/main/resources/application.yml) · [Compose](../../docker-compose.yml) | Lập ngân sách kết nối DB theo tổng số replica. Đo CPU/RSS, thời gian chờ pool và năng lực phục vụ trong các lượt trên nhiều host. |
| Giới hạn HTTP body khác hợp đồng SEC-02 | Nginx và Spring giới hạn toàn HTTP body ở **3 MiB** theo mặc định. Domain giới hạn `data` **2 MiB**, trả `400` khi vượt riêng trần này trong body hợp lệ. Hợp đồng hiện yêu cầu body trên **2 MB** trả `413`, kể cả chunked. [ADR-0020](../adr/0020-http-request-body-limits.md) · [Nginx](../../nginx/nginx.conf) · [Hợp đồng Phase 2](README.md) | Thống nhất đơn vị và phạm vi của hợp đồng trước khi thay đổi cấu hình. Kiểm chứng tại biên kích thước qua app và Gateway với cả fixed-length và chunked. |
| Chưa xác nhận tái lập C0 khi tám cờ OFF | Mặc định OFF và có assertion cho binding từng cờ. Ma trận cùng SHA của #26 lưu cấu hình baseline đã dùng. [Test binding](../../src/test/java/com/diagramio/config/FeatureConfigTest.java) · [Ma trận #26](../../benchmarks/final/20261212T093045Z/matrix.json) | Lưu bản cấu hình hiệu lực cùng schema, bộ chỉ mục và topology. Đối chiếu hành vi với C0. Lượt E2E trực tiếp app ở mục 10.3 đã có kết quả cục bộ, cần lưu kết quả tương ứng với SHA nếu nghiệm thu trên một bản khác. |

## 8. Hạn chế và hướng cải tiến

### 8.1. Hạn chế của thực nghiệm

- **Độ lặp và tài nguyên.** #26 có một lượt cho mỗi cặp cấu hình–kịch bản. k6 và hệ thống dùng chung host Kaggle 4 vCPU. Một số lượt S1 có cảnh báo CPU phía phát tải. Các kết quả mô tả phiên đã đo và chưa cho biết độ biến động qua nhiều lượt hoặc công suất trên các host độc lập. Xem mục 2.7.
- **Khả năng quy kết.** Mỗi nấc của ma trận có thể thay đổi nhiều yếu tố. C0→C1 thay đồng thời projection, Write Optimization và chỉ mục. Cặp Direct→Gateway thay cả tuyến request lẫn vị trí nén. Chênh lệch quan sát được vì vậy gắn với cấu hình, còn đóng góp riêng cần phép so sánh thay từng yếu tố. Xem mục 4.1–4.3 và 5.1.
- **Độ bao phủ workload.** S2 gọi lịch sử phiên bản không phân trang. S4 chưa đo ghi hợp lệ và chưa gây bão hòa Bulkhead. Lượt Availability chỉ dừng một JVM, còn Redis outage, thời gian chuyển mạch và drain cần hiện vật riêng. Các tiêu chí chức năng và triển khai còn thiếu bằng chứng được ghi theo từng dòng ở mục 6.
- **Phiên bản và truy xuất bằng chứng.** Kết quả #26 thuộc `63c436a`. HEAD `e012f84` đã tích hợp Async Export và chưa có bộ S1–S4 tương ứng. Notebook bàn giao có lỗi kiểm tra checksum và thiếu output của các cell benchmark phía sau. Repo có các bảng tổng hợp và hiện vật chọn lọc, còn vị trí lưu chung của bộ raw đầy đủ cần nhóm xác nhận. Xem mục 2.1 và 2.7. [SHA và hiện vật #26](final-benchmark-issue-26.md) · [Phạm vi #28](../adr/0023-async-diagram-export-queue.md)

### 8.2. Hướng cải tiến

Các dòng dưới là đề xuất cho giai đoạn tiếp theo. Ưu tiên 1 tập trung vào tính đúng đắn, khả dụng và điều kiện nghiệm thu. Ưu tiên 2 tập trung vào ngưỡng hiệu năng và phòng vệ dưới tải. Ưu tiên 3 bổ sung số đo để giải thích cơ chế.

| Ưu tiên | Vấn đề | Hướng cải tiến đề xuất | Cách kiểm chứng | QAS liên quan |
| --- | --- | --- | --- | --- |
| 1 | Quyền chia sẻ có thể cũ khi eviction lỗi | Giữ xóa sau commit và đánh giá cơ chế bảo đảm xóa hoặc đối chiếu lại quyền khi bước xóa thất bại. | Kiểm thử revoke và downgrade qua hai JVM thật, gồm tình huống eviction thất bại. Xác minh quyền từ request kế tiếp và ghi thời gian mục cũ còn hiệu lực. [ADR-0011](../adr/0011-redis-share-token-cache-and-immediate-revocation.md) | SEC-02 |
| 1 | Trần HTTP body hiện tại khác hợp đồng SEC-02 | Thống nhất phạm vi và đơn vị của giới hạn toàn body, sau đó căn chỉnh kiểm tra ở Gateway và app theo hợp đồng đã được chốt. | Kiểm thử tại các biên qua cả Direct và Gateway, với cả `Content-Length` và chunked. Xác nhận `413` cho lỗi giới hạn body theo hợp đồng và phân biệt lỗi kiểm tra trường `data`. [ADR-0020](../adr/0020-http-request-body-limits.md) · [Hợp đồng Phase 2](README.md) | SEC-02 |
| 1 | Chưa đo riêng chuyển mạch, drain và Redis fallback | Bổ sung timestamp theo replica; thiết kế hai lượt riêng cho việc dừng JVM/container và ngắt Redis. | Ghi thời điểm Nginx chuyển tải, thời điểm request đang xử lý hoàn tất và tỷ lệ lỗi. Đối chiếu **≤5 s** chuyển mạch, **≤30 s** drain và **≤0,5%** lỗi. Lượt Redis ghi latency fallback **<100 ms**, **0 HTTP 500** và readiness theo cờ. Xem mục 5.3–5.4. [Hợp đồng Phase 2](README.md) | AVAIL-01 |
| 1 | Chưa xác nhận tái lập C0 và CI ở SHA nghiệm thu | Lưu cấu hình hiệu lực, schema, bộ chỉ mục và topology của C0. Ghi riêng kết quả cục bộ ở mục 10.3 và phạm vi đóng gói worker trong workflow. | Đối chiếu hành vi C0, chạy bộ Phase 1 E2E qua Gateway, kiểm tra probes/metrics và dữ liệu nhạy cảm trong telemetry. Ghi kết quả GitHub Actions và đóng gói theo SHA. [Ma trận #26](../../benchmarks/final/20261212T093045Z/matrix.json) · [Workflow](../../.github/workflows/ci.yml) | DEPLOY-01, SCALE-01 |
| 1 | Kết quả #26 chưa đại diện cho SHA nghiệm thu | Tách tài nguyên phát tải khỏi hệ thống, lặp mỗi cấu hình–kịch bản và ghép trước/sau trong cùng môi trường, cùng dữ liệu và cùng phương pháp. | Lưu đủ lượt và mức biến động, theo dõi dấu hiệu bão hòa k6, ghi rõ SHA đo. Chạy lại S1–S4 tại SHA nghiệm thu. [Phương pháp #26](final-benchmark-issue-26.md) | PERF-01–03, SEC-01, SCALE-01 |
| 2 | Latency tổng S3 và p95 nội bộ `304` vượt mục tiêu | Phân rã thời gian kiểm quyền, đọc cache và xử lý conditional request. Tối ưu đường nóng giữ nguyên thứ tự kiểm quyền trước khi trả `304`. | Đo histogram nội bộ `304` và p95 tổng S3 ở từng thay đổi. Đối chiếu **<15 ms** nội bộ và **giảm ≥50%** tổng p95 so với C0. Xem mục 4.3. [ADR-0012](../adr/0012-http-etag-conditional-requests.md) · [Hợp đồng Phase 2](README.md) | PERF-03 |
| 2 | Ảnh hưởng proxy và gzip đang thay đổi cùng nhau | Tách cặp đo thêm Gateway với nén giữ nguyên khỏi cặp đo chuyển vị trí nén với topology giữ nguyên. | Đo p50/p95, byte và CPU tại từng tầng. Giữ điều kiện **≤5 ms HOẶC ≤10%** cho từng percentile Gateway. Xem mục 5.1–5.2. [Hợp đồng Phase 2](README.md) | SCALE-01, PERF-03 |
| 2 | S4 chưa bao phủ ghi hợp lệ và Bulkhead bão hòa | Bổ sung luồng ghi hợp lệ xen kẽ đọc. Tạo ca riêng đạt bão hòa BCrypt có kiểm soát để tách Bulkhead khỏi nhánh Rate Limiter. | Ghi p95 và lỗi theo từng luồng đọc/ghi. Kiểm tra `429`/`503`, `Retry-After`, `ErrorResponse` và counter shedding, đồng thời giữ BCrypt strength. Xem mục 4.4. [ADR-0018](../adr/0018-bcrypt-bulkhead-load-shedding.md) | SEC-01 |
| 3 | Thiếu byte JDBC, CPU serialization và chi phí ghi do chỉ mục | Đo byte đường JVM–PostgreSQL trên PUT/snapshot/restore, profile riêng serializer và tạo cặp đối chứng chỉ thay bộ index. | Đối chiếu giảm **≥50%** byte JSONB qua JDBC và **≥30%** CPU serialization trên workload đại diện. Với index, thu SQL/plan, latency ghi, kích thước index và WAL của cùng workload. Xem mục 4.1–4.2. [ADR-0016](../adr/0016-postgresql-write-path-optimization.md) · [ADR-0022](../adr/0022-retain-raw-json-serialization.md) · [Hợp đồng Phase 2](README.md) | PERF-01, PERF-02 |

## 9. Kết luận

Trong phiên #26 tại `63c436a`, các cấu hình tối ưu cải thiện rõ các đường nghiệp vụ được đo. C0→C1 ở S1 tăng RPS **53,16%** và giảm p95 **35,02%**. Cùng cặp cấu hình ở S2 giảm p95 **99,71%**. Trong S3, C2 đạt hit rate khoảng **99%** cho từng cache, tổng SQL calls giảm **98,90%** so với C0. Ở S4, p95 của luồng đọc hợp lệ giảm từ **5.681,45 xuống 32,94 ms** khi chuyển C0→C3. Các số liệu này xác nhận lợi ích của từng cấu hình tổng thể trong phạm vi tải đã thử. [Số liệu #26](../../benchmarks/final/20261212T093045Z/summary.csv) · [So sánh #26](../../benchmarks/final/20261212T093045Z/comparisons.csv) · Phép tính tổng SQL S3 ở mục 7.2.

Lượt failover S3 ghi nhận **1.500 HTTP request đều có phản hồi hợp lệ** và không ghi nhận lỗi trong lượt mất một JVM. Kiến trúc Layered Modular Monolith phù hợp với bối cảnh hiện tại vì giữ được giao dịch restore và kiểm quyền trong ranh giới sẵn có, đồng thời cho phép Nginx phân phối request giữa các bản sao. Chi phí đi kèm gồm tài nguyên JVM bổ sung, trạng thái dùng chung ở Redis và chênh lệch độ trễ trên đường Gateway. Sự phù hợp này gắn với workload, hợp đồng API và quy mô triển khai của DiagramIO Phase 2. [ADR-0001](../adr/0001-layered-modular-monolith-api-gateway-shared-redis.md) · [Failover #26](final-benchmark-issue-26.md#failover-c4-gateway-n)

Đối chiếu tại mục 6 cho thấy p95 tổng S3 và p95 nội bộ `304` chưa đạt mục tiêu, một số percentile Gateway vượt cả hai vế overhead, và giới hạn toàn HTTP body hiện khác hợp đồng SEC-02. Kết quả kiểm thử cục bộ trước bàn giao bổ sung bằng chứng về hồi quy, tương thích Phase 1 khi OFF, OpenAPI và đóng gói. Thu hồi quyền qua hai JVM khi eviction lỗi, drain, Redis fallback dưới tải, tương đương C0 và CI theo SHA nghiệm thu vẫn cần bằng chứng riêng. Kết quả #26 giữ nguyên phạm vi một phiên đo trên host dùng chung. [Hợp đồng Phase 2](README.md)

## 10. Nguồn bằng chứng và khả năng tái lập

### 10.1. Danh mục nguồn

| Nguồn | Đường dẫn trong repository | Phạm vi và định danh |
| --- | --- | --- |
| Hợp đồng QAS của Issue #1 | [README Phase 2](README.md) | Ngưỡng và phạm vi nghiệm thu tám QAS, dùng cho mục 6. |
| Baseline Issue #6 | [Báo cáo baseline](baseline-c0.md) · [Số liệu từng lượt](../../benchmarks/c0/c0-per-run.csv) · [SHA](../../benchmarks/c0/commit-sha.txt) | Baseline lịch sử tại `9b92baa`. Dùng làm bối cảnh và tham khảo độ biến động, theo phạm vi ở mục 2.1. |
| Benchmark chính Issue #26 | [Báo cáo #26](final-benchmark-issue-26.md) · [SHA](../../benchmarks/final/20261212T093045Z/commit.txt) · [Ma trận](../../benchmarks/final/20261212T093045Z/matrix.json) · [Summary](../../benchmarks/final/20261212T093045Z/summary.csv) · [Comparisons](../../benchmarks/final/20261212T093045Z/comparisons.csv) | Phiên `20261212T093045Z` tại `63c436a`. Nguồn chính cho S1–S4 và lượt failover riêng. Raw chưa lưu trong repo được dẫn theo ID phiên, đường dẫn và tên trường. |
| Async Export Issue #28 | [Cặp đo Kaggle](../../benchmarks/issue-28/kaggle-j10eblem/report.md) · [Đối chứng](../../benchmarks/issue-28/kaggle-j10eblem/baseline.json) · [Có tải xuất](../../benchmarks/issue-28/kaggle-j10eblem/mixed.json) · [ADR-0023](../adr/0023-async-diagram-export-queue.md) | Gói mã nguồn trên nền `6ce3494` cho phép đo Kaggle riêng. ADR ghi riêng các lượt Windows. |
| Microbenchmark Issue #30 | [Hiện vật #30](../../benchmarks/issue30/README.md) · [ADR-0022](../adr/0022-retain-raw-json-serialization.md) | Base `58da677` cộng prototype. Dùng kết quả converter Windows để giải thích lựa chọn serialization. |
| ADR | [Danh mục ADR](../adr/README.md) · [ADR-0001](../adr/0001-layered-modular-monolith-api-gateway-shared-redis.md) | Quyết định, phương án thay thế và kết quả fixture đã ghi. Phạm vi phép đo lịch sử được ghi theo từng ADR. |
| Loadtest scripts | [Hướng dẫn loadtest](../../loadtest/README.md) · [Seeder](../../loadtest/seed/seed_data.py) · [Các kịch bản k6](../../loadtest/k6/) · [Runner Python](../../loadtest/scripts/run_benchmark.py) | Tham số workload, khởi tạo bộ dữ liệu và thu thập telemetry. Khi tái lập cần chọn script phù hợp với SHA đang đo. |
| Test suite và CI | [Test suite](../../src/test/) · [GitHub Actions workflow](../../.github/workflows/ci.yml) | Assertion và các bước workflow được định nghĩa. Mục 10.3 ghi kết quả cục bộ trên working tree nền `e012f84`. Chưa có kết quả GitHub Actions ở SHA nghiệm thu. |

### 10.2. Quy trình tái lập và lưu hiện vật

1. **Xác định phiên đo.** Ghi SHA mã nguồn, SHA-256 của JAR, phần cứng, phiên bản công cụ và topology. Chọn `63c436a` khi tái lập #26. Kết quả ở SHA nghiệm thu được lưu thành phiên riêng.
2. **Chuẩn bị dữ liệu.** Dùng seeder với profile `full` và seed `42`, ghi số dòng thực tế và manifest, sau đó tạo snapshot PostgreSQL dùng chung giữa các lượt. Điều chỉnh bộ chỉ mục C0 theo mục 2.4. [Hướng dẫn seed](../../loadtest/README.md)
3. **Áp dụng ma trận.** Ghi giá trị hiệu lực của tám cờ, bộ chỉ mục, số JVM và tầng nén ở từng cấu hình. Giữ cùng bản build trong một cặp Before/After. [Ma trận #26](../../benchmarks/final/20261212T093045Z/matrix.json)
4. **Chạy workload theo phương pháp ở mục 2.3–2.5.** Khôi phục snapshot, chuẩn bị Redis, warm-up và reset SQL statistics theo trình tự đã mô tả. Dùng tham số VU hoặc arrival rate đúng cho từng kịch bản, 60 giây tải chính mỗi lượt khi tái lập #26. Ghi rõ số lần lặp. Lượt failover lưu riêng với tín hiệu, topology và cách lấy mẫu. [Runner](../../loadtest/scripts/run_benchmark.py) · [Phương pháp #26](final-benchmark-issue-26.md)
5. **Thu thập và đối chiếu.** Lưu k6 summary và raw HTTP, cấu hình, số liệu tiến trình, SQL, snapshot Prometheus, validation và integrity. Với failover, lưu thêm timeline và probe. Đối chiếu bảng tổng hợp với số liệu từng lượt, tính tỷ lệ từ mẫu chưa làm tròn khi có và giữ quy ước percentile của mục 2.6. [Summary #26](../../benchmarks/final/20261212T093045Z/summary.csv) · [Ví dụ hiện vật failover](final-benchmark-issue-26.md#failover-c4-gateway-n)

Nhóm cần thống nhất vị trí lưu chung và quyền truy cập bộ raw trước bàn giao. Danh mục hiện vật nên gắn ID phiên, SHA và đường dẫn tương đối trong mỗi bộ dữ liệu để truy ngược số liệu. Các bảng tổng hợp trong repo có thể đối chiếu độc lập với phần hiện vật đã bàn giao. Trạng thái notebook ở mục 2.7 vẫn giới hạn bằng chứng về một lần tái lập trọn vẹn. Quy trình trên mô tả các bước cần thực hiện khi tái lập và nghiệm thu.

### 10.3. Kiểm thử cục bộ trước bàn giao

Người thực hiện Issue #27 trực tiếp kiểm chứng và cung cấp các kết quả ngày **15/12/2026** trên nhánh `27-final-report`. Lượt kiểm thử dùng working tree trên nền commit `e012f84` cùng các thay đổi Issue #27 chưa commit, với Java **21.0.13.1** và Maven **3.9.9**.

| Hạng mục | Kết quả cục bộ và phạm vi |
| --- | --- |
| Full test suite | `.\mvnw.cmd -B test` chạy **964 test**, 0 failures, 0 errors, 0 skipped. `BUILD SUCCESS` sau **2 phút 40 giây**. |
| Hồi quy với tám thuộc tính cờ đặt `false` | **269 test**, 0 failures, 0 errors, 0 skipped. `BUILD SUCCESS` sau **1 phút 01 giây**. Bảy lớp Phase 1 và một lớp observability gọi trực tiếp app kiểm thử. |
| OpenAPI | `DiagramExportE2eTest#openApiDescribesAcceptedJobAndDownloadMedia` đạt **1/1**. Xuất YAML qua Gateway trả HTTP `200`, diff giữa runtime và snapshot trả mã `0`. Hai bản cùng SHA-256 `16E3B47CA7A6034BA599E5D1A4316F96A8B61B5C86775C0FB9BBF6D465C80290` và có **19 paths, 25 operations, 23 schemas**. [Snapshot OpenAPI](../openapi.yaml) |
| Docker build | `docker build -t diagramio-app:issue27-check .` và `docker build --target export-worker -t diagramio-export-worker:issue27-check .` đều thành công, có dùng cache. Kết quả xác nhận đóng gói hai target. |
| Docker Compose | `config --quiet` với cấu hình chuẩn, dev và prod đều trả mã `0`. Lượt prod dùng biến môi trường giả dành riêng cho kiểm tra cấu hình. Startup production cần bằng chứng runtime riêng. |
| ADR | **23 ADR** liên tục từ 0001 đến 0023, đều `Accepted` theo quy ước của nhóm cho các quyết định đã tích hợp, đủ sáu mục và có trong index. Tổng duyệt xác nhận **61/61** lượt liên kết tương đối hợp lệ. Metadata chưa xác minh của ADR-0023 vẫn cần xác nhận. [Danh mục ADR](../adr/README.md) · [ADR-0023](../adr/0023-async-diagram-export-queue.md) |

Lượt đặt cờ ở cấp JVM gồm `AuthE2eTest` **41/41**, `CrossCuttingE2eTest` **23/23**, `DiagramE2eTest` **73/73**, `HealthE2eTest` **3/3**, `ObservabilityE2eTest` **5/5**, `ShareE2eTest` **51/51**, `UserE2eTest` **26/26** và `VersionE2eTest` **47/47**. Mã của tám lớp này dùng `E2eTestBase` và không khai báo ghi đè riêng tám cờ. Một số lớp chuyên biệt trong full suite đặt thuộc tính riêng cho Spring test context, chẳng hạn bật Write Optimization. Do đó, phạm vi OFF áp dụng cho lượt 269 test đã chỉ định. [E2eTestBase](../../src/test/java/com/diagramio/e2e/E2eTestBase.java) · [Ví dụ cấu hình test riêng](../../src/test/java/com/diagramio/e2e/WriteOptimizationEnabledE2eTest.java)

Các lượt **964**, **269** và **1** có ca trùng nhau nên được báo cáo riêng. Kết quả trực tiếp app bổ sung bằng chứng tương thích khi OFF. Kết quả qua Gateway ở đây chỉ xác nhận đường xuất YAML. Đối chiếu C0, chạy đủ Phase 1 E2E qua Gateway, xác nhận startup production và kết quả GitHub Actions tại SHA nghiệm thu vẫn có phạm vi kiểm chứng riêng. [Định nghĩa C0](final-benchmark-issue-26.md) · [Workflow GitHub Actions](../../.github/workflows/ci.yml)
