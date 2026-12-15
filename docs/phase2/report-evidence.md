# Phụ lục

[Báo cáo chính — DiagramIO Phase 2](report.md) · Các bảng và nguồn dưới đây bổ sung bằng chứng cho báo cáo chính; có thể tra cứu theo từng QAS hoặc kịch bản.

### A. Phương pháp và quy ước tính

#### A.1. Môi trường thực nghiệm

| Thành phần | Cấu hình ghi nhận |
| --- | --- |
| Host | Kaggle Notebook CPU x86_64, Intel Xeon @ 2,20 GHz, 4 vCPU, 31 GiB RAM |
| Runtime và dữ liệu | OpenJDK 21.0.12.1, PostgreSQL 16.16, Redis 7.0.15, Nginx 1.24.0 |
| Công cụ tạo tải và điều phối | k6 2.4.0, Python 3.13.18 |

Docker không khả dụng trong phiên đo. App chạy từ JAR trong một hoặc hai JVM. PostgreSQL, Redis, Nginx ở các lượt Gateway và k6 chạy dưới dạng tiến trình trên cùng host. k6 gửi request qua loopback tới cổng app hoặc cổng Nginx, tùy cấu hình. JVM thứ hai của Gateway-N dùng chung ngân sách CPU, RAM và tài nguyên dữ liệu với JVM thứ nhất. [CPU](../../benchmarks/final/20261212T093045Z/lscpu.txt) · [RAM](../../benchmarks/final/20261212T093045Z/memory.txt) · [Phiên bản công cụ và `JAR_SHA256`](../../benchmarks/final/20261212T093045Z/tool-versions.json) · [Môi trường #26](final-benchmark-issue-26.md)

#### A.2. Kiểm soát benchmark

1. **Dữ liệu đầu vào.** Báo cáo phiên #26 ghi dataset `full` với seed `42`. Theo tài liệu seeder, profile này dự kiến sinh 100 tài khoản, 2.000 sơ đồ và 6.000 phiên bản, với payload sơ đồ khoảng 100 KB–1,5 MB. Đây là quy mô của profile. Số dòng thực tế trong snapshot #26 và số share link chưa được xác minh độc lập từ hiện vật đã bàn giao. [Tài liệu seeder và bộ tải](../../loadtest/README.md) · [Phương pháp #26](final-benchmark-issue-26.md)
2. **Trạng thái trước lượt chạy.** Quy trình mô tả việc dùng cùng một JAR và khôi phục từ một snapshot PostgreSQL sau khi seed. Notebook dự kiến khôi phục snapshot bằng `pg_restore`, điều chỉnh bộ chỉ mục cho C0, chạy `ANALYZE` và làm sạch Redis bằng `FLUSHDB` trên database thử nghiệm. File `tool-versions.json` ghi một SHA-256 của JAR cho cả phiên. Từng thư mục lượt chạy lưu cấu hình và số đo của lượt tương ứng. [Phiên bản công cụ](../../benchmarks/final/20261212T093045Z/tool-versions.json) · [Phương pháp #26](final-benchmark-issue-26.md)
3. **Warm-up và mốc đếm.** Notebook mô tả warm-up bằng S3 trong 20 giây ở 5 vòng/giây. Sau warm-up, quy trình gọi `pg_stat_statements_reset()` và lấy snapshot Prometheus `before`, rồi thu snapshot `after` và số liệu SQL sau lượt đo. Redis được làm sạch trước warm-up, vì vậy dữ liệu cache được warm-up nạp có thể còn khi bắt đầu lượt chính. [Phương pháp #26](final-benchmark-issue-26.md) · Hiện vật theo lượt `<cấu hình>/<Sx>/run-1/pg-stat-statements.csv` và `prometheus_{before,after}_<port>.txt`.
4. **Thời lượng và số lần lặp.** Mỗi cặp cấu hình–kịch bản có một lượt chính, thời lượng tải cấu hình là 60 giây. Bảy cấu hình nhân bốn kịch bản cho tổng 28 lượt chính. Lượt S3 failover của Gateway-N dùng hai bản sao và dừng một JVM bằng SIGTERM native. Lượt này nằm ngoài ma trận chính. [Danh sách 28 lượt](../../benchmarks/final/20261212T093045Z/summary.csv) · [Phương pháp failover](final-benchmark-issue-26.md#failover-c4-gateway-n)

#### A.3. Ma trận cấu hình C0–C4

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

#### A.4. Workload S1–S4

| Kịch bản | Mục đích và workload thực tế | Mô hình và tải đích | Thời lượng |
| --- | --- | --- | --- |
| **S1** | Hồi quy đường ghi Phase 1. Một vòng hoàn chỉnh tạo sơ đồ, PUT, lưu snapshot, restore, tạo link và mở link, rồi xóa sơ đồ để dọn dữ liệu. | Closed, `constant-vus`, 4 VU. VU bắt đầu vòng kế tiếp khi hoàn thành vòng trước. | 60 giây |
| **S2** | Đo danh sách theo chủ, tìm theo tiêu đề, danh sách công khai và lịch sử phiên bản. Ba nhánh danh sách/tìm kiếm gọi trang đầu, `size=20`. Nhánh lịch sử gọi API **không phân trang**. | Open, `constant-arrival-rate`, 20 vòng/giây. | 60 giây |
| **S3** | Đọc lặp sơ đồ nóng qua API diagram với `X-Share-Token` và qua API mở share link. C0/C1 tắt yêu cầu ETag/gzip phía client. C2 trở đi bật, gửi `If-None-Match` khi đã có ETag và yêu cầu gzip. | Open, `constant-arrival-rate`, 25 vòng/giây. | 60 giây |
| **S4** | Chạy đồng thời `legit` và `auth_flood`. Luồng hợp lệ chỉ gọi GET danh sách, chi tiết hoặc danh sách công khai, nên phạm vi đo chỉ bao phủ **đọc** trong yêu cầu đọc/ghi của QAS. Auth flood gọi login, register và refresh token. | Open, hai executor `constant-arrival-rate`, tương ứng 12 vòng hợp lệ/giây và 18 vòng flood/giây. | 60 giây |

Arrival rate là số vòng được lên lịch mỗi giây. Một vòng S1 hoàn chỉnh phát bảy request nghiệp vụ, tính cả bước dọn dữ liệu. Request đăng nhập trong `setup()`, nếu có, được nhận diện bằng việc thiếu nhãn scenario trong `http-metrics.csv` hoặc nhãn `unlabeled` trong bảng status. Số liệu theo luồng nghiệp vụ sử dụng nhãn scenario và nhóm traffic tương ứng. [Script S1](../../loadtest/k6/s1_regression_closed.js) · [Script S2](../../loadtest/k6/s2_list_search_open.js) · [Script S3](../../loadtest/k6/s3_hot_read_open.js) · [Script S4](../../loadtest/k6/s4_mixed_auth_flood_open.js) · [Tải đích của phiên #26](final-benchmark-issue-26.md)

#### A.5. Chỉ số và quy ước tính toán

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

Với raw #26, đường dẫn chuẩn cho các trường trên là `<cấu hình>/<Sx>/run-1/<tên-file>` trong phiên ghi tại [phụ lục D.1](#d1-danh-mục-nguồn-và-quy-ước-đường-dẫn). Kết quả theo ứng dụng và theo client được giữ cùng đơn vị nhưng ghi rõ nguồn đo, chẳng hạn histogram nội bộ ứng dụng và percentile HTTP phía k6. [Cách k6 ghi summary](../../loadtest/k6/lib/common.js) · [Summary #26](../../benchmarks/final/20261212T093045Z/summary.csv) · [Ví dụ status và legit p95](../../benchmarks/final/20261212T093045Z/C3/S4/run-1/http-status-by-scenario.json)

Dropped iterations đếm vòng đã được lên lịch nhưng k6 chưa khởi chạy. Các vòng này chưa phát HTTP request nên được báo riêng với những request đã gửi và nhận lỗi. Tổng lượt bỏ lấy từ cột `dropped` trong `summary.csv`. Phân nhóm C0/S4 lấy từ raw của phiên `20261212T093045Z` tại `C0/S4/run-1/http-metrics.csv`, cộng `metric_value` của `dropped_iterations` theo nhãn `scenario` là `legit_diagram_traffic` và `auth_flood`. [Tổng lượt bỏ](../../benchmarks/final/20261212T093045Z/summary.csv)

#### A.6. Giới hạn của phiên đo

- **Độ lặp và quy kết.** Một lượt mỗi cấu hình–kịch bản chưa cho biết mức biến động. C0→C1 đồng thời thay projection, Write Optimization và chỉ mục. Direct→Gateway đồng thời thay định tuyến và vị trí nén. [Ma trận và kết quả từng lượt](final-benchmark-issue-26.md)
- **Cạnh tranh tài nguyên.** k6 chia sẻ 4 vCPU với hệ thống được đo. Trường `_k6CpuCheck.k6NotSaturated` trong `process_summary_S1.json` bằng `false` ở C0, C2, C3 và C4-Direct. Đây là cảnh báo dựa trên CPU đỉnh của k6 so với ngưỡng host hoặc JVM. Cần tính đến khả năng load generator ảnh hưởng kết quả S1. [Quy tắc kiểm tra CPU của runner](../../loadtest/scripts/run_benchmark.py) · Hiện vật phiên `20261212T093045Z`, `<cấu hình>/S1/run-1/process_summary_S1.json`.

- **Notebook bàn giao.** Bản `diagramio-issue-26-kaggle.ipynb` lưu `AssertionError` tại cell 5, dòng 19, ở bước đối chiếu SHA-256. Digest kỳ vọng có 62 ký tự hex, trong khi định dạng SHA-256 cần 64. Các cell benchmark phía sau thiếu execution count và output đã lưu. Báo cáo phiên và notebook mô tả việc seed ở cell 7, warm-up ở cell 9. Kết quả #26 được đối chiếu từ CSV/JSON bàn giao. Một lần thực thi notebook trọn vẹn vẫn chưa được xác nhận.

### B. Biểu đồ và số liệu bổ trợ

#### B.1. Biểu đồ Before/After

Bốn hình ở [mục 3.4–3.7](report.md#34-s1--đường-ghi-và-khôi-phục) dùng đúng 56 giá trị RPS/p95 trong `summary.csv`, phiên #26 `20261212T093045Z`. RPS dùng trục tuyến tính bắt đầu từ 0. p95 S1/S3 dùng trục tuyến tính; S2/S4 dùng biểu đồ điểm với trục logarit để nhìn được cả baseline và các cấu hình sau tối ưu. p95 S4 là HTTP tổng thể, không phải `legit_p95_ms`. Các điểm/thanh đều ghi giá trị thực, không cắt hoặc thay đổi số liệu. [Nguồn CSV](../../benchmarks/final/20261212T093045Z/summary.csv) · [Bảng RPS](report.md#31-thông-lượng-http-rps) · [Bảng p95](report.md#32-độ-trễ-p95)

#### B.2. Nguồn số liệu S1–S4 và kết quả fixture

**S1 — Các chỉ số bổ trợ.**

| Chỉ số chọn lọc | C0 | C1 |
| --- | ---: | ---: |
| Vòng nghiệp vụ hoàn chỉnh suy ra | 447 | 681 |
| Tổng SQL calls | 10.332 | 14.404 |
| SQL calls/vòng | 23,114 | 21,151 |
| Thời gian thực thi SQL cộng dồn (ms) | 64.785,18 | 50.095,57 |
| Thời gian thực thi SQL/vòng (ms) | 144,93 | 73,56 |

**S1 · Chuẩn hóa SQL theo vòng.** Số vòng được suy ra bằng cách lấy số request mang nhãn `S1` chia cho bảy request của một vòng hoàn chỉnh, gồm cả bước dọn dữ liệu. Bốn request đăng nhập `setup` mỗi lượt được tách khỏi mẫu số. Tử số SQL lấy tổng `calls` và `total_exec_time`, bao gồm SQL setup trong cửa sổ đo. C1 hoàn thành nhiều vòng hơn, do đó tổng calls tăng trong khi calls/vòng và thời gian SQL cộng dồn/vòng đều giảm. Nguồn raw tại `{C0,C1}/S1/run-1/http-status-by-scenario.json` (trường `statuses[].requests` theo `scenario`) và `pg-stat-statements.csv` (các cột `calls`, `total_exec_time`). [Các bước của S1](../../loadtest/k6/s1_regression_closed.js)

| Thao tác trong fixture PostgreSQL 15 | Write Optimization tắt | Write Optimization bật |
| --- | ---: | ---: |
| PUT với Bearer token | 3 SQL | 2 SQL |
| Tạo snapshot | 4 SQL | 4 SQL |
| Restore | 6 SQL | 6 SQL |

Đây là kết quả lịch sử dùng `StatementInspector` ghi trong ADR-0016. Lợi ích ở snapshot và restore nằm ở việc bỏ truyền vòng JSONB qua JVM dù số câu giữ nguyên. Mã test có assertion cho PUT stale, ghi đồng thời và dữ liệu sau restore. S1 chưa kiểm chứng đầy đủ các bất biến này dưới tải. [Kết quả fixture](../adr/0016-postgresql-write-path-optimization.md) · [Assertion trong WriteOptimizationEnabledE2eTest](../../src/test/java/com/diagramio/e2e/WriteOptimizationEnabledE2eTest.java)

Chưa có phép đo byte JSONB qua JDBC hoặc CPU riêng của serialization trong #26. Microbenchmark #30 chạy riêng trên Windows tại seam của Jackson converter. Ứng viên UTF-8 theo khối giảm CPU với ASCII thuần, nhưng tăng allocation và có regression trên fixture gần seed có Unicode. Nhóm giữ cơ chế serialization JSON hiện tại, trong đó Jackson dùng `@JsonRawValue` để ghi trường `data` từ chuỗi JSON đã có. Kết quả converter chưa xác nhận mức giảm CPU serialization trên workload Kaggle. [ADR-0022](../adr/0022-retain-raw-json-serialization.md) · [Hiện vật microbenchmark #30](../../benchmarks/issue30/README.md)

**S2 — Các chỉ số bổ trợ.**

| Chỉ số chọn lọc | C0 | C1 |
| --- | ---: | ---: |
| GET mang nhãn S2 | 1.028 | 1.201 |
| Tổng SQL calls | 3.552 | 2.582 |
| SQL calls/GET | 3,455 | 2,150 |
| Thời gian thực thi SQL cộng dồn (ms) | 691.186,57 | 202,24 |
| Thời gian thực thi SQL/GET (ms) | 672,360 | 0,168 |

**S2 · Chuẩn hóa SQL theo GET.** Mẫu số là số GET nghiệp vụ mang nhãn `S2`. Mỗi lượt có thêm 10 request đăng nhập setup ngoài mẫu số. Tử số vẫn gồm SQL setup và mọi SQL được ghi nhận trong lượt. `total_exec_time` là thời gian cộng dồn qua các lần thực thi PostgreSQL. Tỷ lệ trên mỗi GET cho thấy chi phí SQL tổng hợp của workload, gồm nhiều endpoint và loại câu lệnh. Nguồn raw tại `{C0,C1}/S2/run-1/http-status-by-scenario.json` (trường `statuses[].requests` theo `scenario`) và `pg-stat-statements.csv` (các cột `calls`, `total_exec_time`).

| Truy vấn trong fixture PostgreSQL 15.20 | Trước | Sau |
| --- | --- | --- |
| Danh sách sơ đồ public, B-tree partial index | `Seq Scan` và sort, 0,127 ms | `Index Scan`, 0,018 ms |
| Tìm tiêu đề ASCII, GIN `pg_trgm` | `Seq Scan`, 0,478 ms | `Bitmap Index Scan` và đọc heap, 0,038 ms |
| Tìm tiêu đề tiếng Việt, GIN `pg_trgm` | `Seq Scan`, 0,581 ms | `Bitmap Index Scan` và đọc heap, 0,032 ms |

B-tree hỗ trợ lọc theo chủ sở hữu hoặc điều kiện public và thứ tự phân trang. GIN theo `LOWER(title)` hỗ trợ tìm theo chuỗi con. [ADR-0007](../adr/0007-btree-indexes-for-diagram-lists-and-shares.md) · [ADR-0008](../adr/0008-pg-trgm-gin-index-for-title-search.md)

Danh sách sơ đồ dùng truy vấn lấy trang và `COUNT` riêng. Đường lịch sử trong S2 gọi API không phân trang, nên chưa đo chi phí `COUNT` ở nhánh lịch sử có phân trang. [ADR-0004](../adr/0004-cqrs-lite-diagram-list-projection.md) · [ADR-0005](../adr/0005-version-history-projection-and-pagination.md) · [ADR-0006](../adr/0006-diagram-access-metadata.md) · [Script S2](../../loadtest/k6/s2_list_search_open.js)

**S3 — Các chỉ số bổ trợ.**

| Chỉ số chọn lọc | C0 | C1 | C2 |
| --- | ---: | ---: | ---: |
| Tổng SQL calls | 3.003 | 3.001 | 33 |
| Hit cache sơ đồ | — | — | 1.486/1.501 (99,00%) |
| Hit cache share token | — | — | 1.486/1.501 (99,00%) |
| HTTP `304` | 0 | 0 | 1.199 |
| `data_received` phía k6 (byte) | 1.400.630.212 | 1.400.461.433 | 234.299.874 |
| RSS Redis trung bình (MiB) | 12,97 | 12,97 | 35,98 |

**S3 · Nguồn số liệu.** Các cột SQL, HTTP `304`, byte và RSS lần lượt lấy từ `pg-stat-statements.csv` (tổng `calls`), `k6_S3_summary.json` (`statusCodes.304`), `http-metrics.csv` (tổng `metric_value` của `data_received`) và `process_summary_S3.json` (`redis.avgRssMb`) trong `{C0,C1,C2}/S3/run-1/`. Dấu gạch ngang ở hai dòng cache chỉ cấu hình tắt cache.

Tỷ lệ C0→C2 được tính trước khi làm tròn từ p95 **49,796903 xuống 32,145720 ms**. Nội suy trên các mẫu `http_req_duration` trong `{C0,C1,C2}/S3/run-1/http-metrics.csv`. Mỗi cache có 1.486 hit và 15 miss từ delta `diagramio_cache_requests_total` theo nhãn `cache` và `result`. [ADR-0010](../adr/0010-redis-cache-aside-and-after-commit-eviction.md) · [ADR-0011](../adr/0011-redis-share-token-cache-and-immediate-revocation.md) · Raw `C2/S3/run-1/prometheus_{before,after}_8081.txt`.

Delta histogram `http_server_requests_seconds_bucket{status="304"}` ghi **1.041/1.199** mẫu ở hoặc dưới **22,37 ms** và **1.171/1.199** mẫu ở hoặc dưới **27,96 ms**. Hai bucket kẹp hạng p95. [Ngưỡng PERF-03](README.md) · [Thứ tự xử lý ETag](../adr/0012-http-etag-conditional-requests.md)

RSS Redis ở C1→C2 tăng **177,41%** theo giá trị đã làm tròn trong process summary và **177,39%** theo trung bình các mẫu `rss_mb` chưa làm tròn. RSS đo bộ nhớ cư trú của tiến trình. Để xác định lượng bộ nhớ riêng của mục cache cần phép đo riêng. Nguồn raw `{C1,C2}/S3/run-1/process_metrics_S3.csv`, `service=redis`.

Fixture gzip đo cùng response body giảm từ **220.939 xuống 7.954 byte** (96,40%); tổng SQL calls và lưu lượng HTTP của #26 là chỉ số gộp. [ADR-0013](../adr/0013-http-gzip-compression.md)

**S4 — Các chỉ số bổ trợ.**

| Chỉ số chọn lọc | C0 | C2 | C3 |
| --- | ---: | ---: | ---: |
| GET hợp lệ trả `200` | 440 | 721 | 721 |
| Auth flood nhận `429` / request flood đã gửi | 0/982 | 0/1.081 | 1.021/1.080 |
| Dropped iterations | 380 | 0 | 0 |
| Tổng SQL calls | 3.691 | 3.183 | 1.139 |
| Thời gian thực thi SQL cộng dồn (ms) | 643.188,08 | 212,32 | 104,49 |
| CPU JVM trung bình (%) | 197,39 | 171,08 | 129,03 |

**S4 · Nguồn số liệu.** Trong raw `{C0,C2,C3}/S4/run-1/`, các số request lấy từ `http-status-by-scenario.json` theo `traffic_group` và `status`, bỏ các dòng `unlabeled` khi đếm flood. Dropped lấy từ `k6_S4_summary.json: droppedIterations`. SQL lấy từ tổng các cột `calls` và `total_exec_time` của `pg-stat-statements.csv`. CPU lấy từ `process_summary_S4.json: java.avgCpuPct`.

Counter kiểm tra số rejection là `diagramio_ratelimit_requests_total{result="rejected"}`. Counter shedding là `diagramio_bcrypt_shedded_total`. Hai counter được đối chiếu từ `C3/S4/run-1/prometheus_{before,after}_8081.txt`. [Cấu hình BCrypt](../../src/main/java/com/diagramio/config/AuthConfig.java) · [Test Rate Limiter](../../src/test/java/com/diagramio/e2e/AuthRateLimitEnabledE2eTest.java) · [Test Bulkhead](../../src/test/java/com/diagramio/e2e/BCryptBulkheadE2eTest.java) · [Script S4](../../loadtest/k6/s4_mixed_auth_flood_open.js)

#### B.3. Gateway và tài nguyên tiến trình

**Direct và Gateway-1.** Δ tuyệt đối là `Gateway − Direct`, tính bằng ms. Δ tương đối là `100 × (Gateway − Direct) / Direct`. Tính cả hai từ percentile nội suy trên mẫu `http_req_duration` chưa làm tròn, sau đó trình bày hai chữ số thập phân. Đối với từng percentile, tiêu chí overhead của QAS-SCALE-01 đạt nếu mức tăng **≤5 ms HOẶC ≤10%**. Δ âm biểu thị Gateway có độ trễ thấp hơn trong cặp lượt đo tương ứng. [Ngưỡng QAS-SCALE-01](README.md) · Raw `{C4-Direct,C4-Gateway-1}/<Sx>/run-1/http-metrics.csv`.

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

p95 S3 tăng **43,78%** theo mẫu chưa làm tròn. CSV đối chiếu lưu **43,76%** do tính trên `32,61` và `46,88` ms đã làm tròn. Tổng byte S3 tính bằng tổng `metric_value` của `data_received` trong `{C4-Direct,C4-Gateway-1}/S3/run-1/http-metrics.csv`. [CSV đối chiếu #26](../../benchmarks/final/20261212T093045Z/comparisons.csv)

**Gateway-1 và Gateway-N.** Bảng ghi cặp giá trị **Gateway-1 → Gateway-N**. RPS và latency lần lượt lấy từ `throughput.rps` và `latencyMs` của `k6_S*_summary.json`. [Dữ liệu RPS và p95](../../benchmarks/final/20261212T093045Z/summary.csv) · Raw `{C4-Gateway-1,C4-Gateway-N}/<Sx>/run-1/k6_S*_summary.json`.

| Kịch bản | RPS (request/giây) | p50 (ms) | p95 (ms) | p99 (ms) |
| --- | ---: | ---: | ---: | ---: |
| S1 | 64,73 → 51,41 | 32,97 → 42,33 | 143,87 → 179,01 | 219,49 → 281,66 |
| S2 | 19,69 → 19,56 | 7,45 → 9,13 | 14,44 → 18,43 | 45,30 → 111,43 |
| S3 | 25,01 → 25,01 | 21,22 → 21,19 | 46,88 → 45,57 | 71,37 → 68,24 |
| S4 | 29,56 → 29,38 | 3,89 → 5,00 | 40,40 → 65,14 | 162,44 → 434,24 |

**Direct và Gateway-N.** Đối chiếu Gateway-N với Direct theo cùng phương pháp tính từ mẫu chưa làm tròn và cùng điều kiện **≤5 ms HOẶC ≤10%** ở [phụ lục B.3](#b3-gateway-và-tài-nguyên-tiến-trình). Nguồn raw là `{C4-Direct,C4-Gateway-N}/<Sx>/run-1/http-metrics.csv`, các mẫu `http_req_duration`.

| Kịch bản | Δ p50 (ms) | Δ p50 (%) | Điều kiện p50 | Δ p95 (ms) | Δ p95 (%) | Điều kiện p95 |
| --- | ---: | ---: | --- | ---: | ---: | --- |
| S1 | +6,76 | +18,99% | Không đạt | +22,63 | +14,47% | Không đạt |
| S2 | +1,93 | +26,72% | Đạt | +4,03 | +27,99% | Đạt |
| S3 | +5,44 | +34,51% | Không đạt | +12,96 | +39,74% | Không đạt |
| S4 | +1,37 | +37,86% | Đạt | +30,11 | +85,94% | Không đạt |

S3 là ví dụ về chi phí tài nguyên khi hai cấu hình Gateway có cùng RPS quan sát. Bảng dưới lấy `avgCpuPct` và `avgRssMb` của từng nhóm tiến trình trong `{C4-Gateway-1,C4-Gateway-N}/S3/run-1/process_summary_S3.json`. Nhóm `java` cộng tài nguyên của các JVM tại từng mẫu trước khi lấy trung bình.

| Tiến trình | CPU trung bình Gateway-1 → Gateway-N (%) | RSS trung bình Gateway-1 → Gateway-N (MiB) |
| --- | ---: | ---: |
| JVM | 147,90 → 202,62 | 781,76 → 1.244,30 |
| Nginx | 6,02 → 5,17 | 27,03 → 27,17 |
| PostgreSQL | 0,53 → 0,42 | 482,10 → 574,41 |
| Redis | 0,30 → 0,30 | 36,20 → 35,94 |

#### B.4. Failover, Redis fallback và graceful shutdown

Đường dẫn raw của lượt failover tính từ `C4-Gateway-N/S3/failover/` trong [bộ hiện vật #26](#d1-danh-mục-nguồn-và-quy-ước-đường-dẫn). [Phương pháp thử failover](final-benchmark-issue-26.md#failover-c4-gateway-n)

| Chỉ số | Kết quả | Hiện vật và trường |
| --- | --- | --- |
| HTTP request và RPS | **1.500 request**, **25,00 RPS** | [k6 summary](../../benchmarks/final/20261212T093045Z/C4-Gateway-N/S3/failover/k6_S3_summary.json), `throughput.totalRequests` và `throughput.rps` |
| Phân bố HTTP | **302 HTTP 200**, **1.198 HTTP 304** | Raw `http-status-by-scenario.json`, `statuses[].status` và `requests` |
| p50 / p95 / p99 | **20,74 / 44,54 / 67,36 ms** | k6 summary, `latencyMs.p50/p95/p99` |
| Dropped và lỗi quan sát | **0** dropped iterations, **0** lỗi HTTP và **0** lỗi transport/gateway được ghi nhận | k6 summary, `droppedIterations` và `statusCodes`. [Validation](../../benchmarks/final/20261212T093045Z/C4-Gateway-N/S3/failover/validation.json), `http_500` và `transport_or_gateway_errors` |
| Readiness qua Nginx | **30/30 probe `UP`** | [Failover JSON](../../benchmarks/final/20261212T093045Z/C4-Gateway-N/S3/failover/failover.json), `probes[].readiness` |
| HTTP từ mẫu đầu tiên chỉ còn một JVM | **972 phản hồi hợp lệ**, gồm **73 HTTP 200** và **899 HTTP 304** | Raw `process_metrics_S3.csv`, `timestamp_utc` tại mẫu đầu tiên `service=java`, `proc_count=1`. Đếm `http_reqs` theo `timestamp` và `status` trong `http-metrics.csv` từ mốc này |
| Kiểm tra toàn vẹn sau lượt | Cả ba bộ đếm bằng **0** | [Integrity JSON](../../benchmarks/final/20261212T093045Z/C4-Gateway-N/S3/failover/integrity.json), `diagrams_invalid`, `versions_invalid` và `duplicate_versions` |

SIGTERM được gửi khoảng **20 giây** sau khi bắt đầu đo. Probe ở mốc **0,000 s** vẫn ghi `UP` và chưa ghi mã thoát. Probe tiếp theo ở **1,012 s** là lần đầu thấy JVM thoát mã **143** trong khi Gateway vẫn `UP`. Timestamp được lấy lúc bắt đầu probe, còn mã thoát được đọc sau readiness. Theo mẫu tiến trình, lúc **18:36:29,853448** vẫn có hai JVM và lúc **18:36:30,863143** chỉ còn một JVM, theo giờ Việt Nam ngày 12/12/2026. Raw `process_metrics_S3.csv` dùng UTC và `http-metrics.csv` ghi epoch mili giây. [Báo cáo #26](final-benchmark-issue-26.md#failover-c4-gateway-n) · [Timeline JSON](../../benchmarks/final/20261212T093045Z/C4-Gateway-N/S3/failover/failover.json)

Khi lỗi đọc Redis, hai cache chuyển sang truy vấn PostgreSQL, còn Rate Limiting fail-open và ghi metric lỗi. Readiness kiểm tra PostgreSQL và thêm Redis PING nếu bật ít nhất một cờ trong `readCache`, `shareTokenCache` và `rateLimiting`. [ADR-0009](../adr/0009-redis-cache-infrastructure-and-conditional-readiness.md) · [ADR-0010](../adr/0010-redis-cache-aside-and-after-commit-eviction.md) · [ADR-0011](../adr/0011-redis-share-token-cache-and-immediate-revocation.md) · [ADR-0017](../adr/0017-redis-distributed-auth-rate-limiting.md)

Các test fixture có assertion cho fallback, fail-open, readiness `503 DOWN` và liveness `200 UP` khi Redis lỗi. [Readiness indicator](../../src/main/java/com/diagramio/infrastructure/cache/RedisReadinessHealthIndicator.java) · [Fixture cache](../../src/test/java/com/diagramio/e2e/RedisUnavailableFallbackE2eTest.java) · [Fixture Rate Limiting](../../src/test/java/com/diagramio/e2e/AuthRateLimitRedisUnavailableE2eTest.java)

Cấu hình mặc định `REDIS_TIMEOUT` là **150 ms** cho cả kết nối và lệnh. Thời gian fallback còn phụ thuộc lỗi và truy vấn PostgreSQL sau đó. `server.shutdown: graceful` dùng `SHUTDOWN_TIMEOUT` mặc định **30 giây mỗi phase**. Compose cho app **35 giây** trước khi buộc ngắt. Chưa có phép đo xác nhận fallback **<100 ms** dưới tải hoặc drain **≤30 giây**. [Cấu hình Spring Boot](../../src/main/resources/application.yml) · [Compose](../../docker-compose.yml) · [Ngưỡng QAS-AVAIL-01](README.md)

### C. Đánh giá chi tiết từng tiêu chí QAS

Bảng trạng thái áp dụng trong phạm vi xác minh ghi ở từng dòng. Assertion mô tả hành vi mà mã test kiểm tra. Bằng chứng thực thi xác nhận các ca trong lượt được ghi nhận. [Hợp đồng tám QAS](README.md)

| Trạng thái | Cách áp dụng |
| --- | --- |
| **Đạt yêu cầu** | Bằng chứng xác nhận tiêu chí đạt trong phạm vi đã nêu. Một QAS chỉ đạt toàn bộ khi đủ bằng chứng cho mọi tiêu chí bắt buộc. |
| **Đạt một phần** | Một phần yêu cầu đã được xác nhận. Phần còn lại thiếu bằng chứng hoặc chưa được kiểm chứng trong đúng điều kiện yêu cầu. |
| **Chưa đạt mục tiêu** | Bằng chứng cho thấy ít nhất một tiêu chí bắt buộc không đạt ngưỡng hoặc hành vi yêu cầu. |
| **Chưa đủ bằng chứng** | Chưa đủ dữ liệu để xác định tiêu chí đạt hay không đạt. |

#### QAS-PERF-01 — Hiệu năng đường ghi

| Tiêu chí | Ngưỡng yêu cầu | Kết quả và bằng chứng | Phạm vi xác minh | Đánh giá |
| --- | --- | --- | --- | --- |
| Tỷ lệ lỗi | **0,0%** | S1 ghi nhận status nghiệp vụ kỳ vọng, 0 `500`, 0 lỗi transport/gateway được theo dõi và 0 dropped. Summary thiếu `http_req_failed` và kết quả đầy đủ của `checks`. Xem [mục 3.3](report.md#33-dropped-iterations-và-mã-phản-hồi). [Summary #26](../../benchmarks/final/20261212T093045Z/summary.csv) | Thực đo #26 S1 | **Đạt một phần** |
| Optimistic locking | Bảo toàn **100%** bất biến `409` | Mã cập nhật có điều kiện theo version. Test có assertion PUT stale và PUT cạnh tranh trên cùng version. S1 chưa kiểm chứng đầy đủ tình huống này dưới tải. [Test Write Optimization](../../src/test/java/com/diagramio/e2e/WriteOptimizationEnabledE2eTest.java) | Mã nguồn và assertion | **Đạt một phần** |
| Atomic restore | Bảo toàn **100%** bất biến restore nguyên tử | Backup và ghi đè trong một giao dịch có khóa dòng. Có assertion về trạng thái sau restore và restore đồng thời. Kiểm tra toàn vẹn cuối lượt chưa xác nhận rollback khi lỗi giữa hai bước. [ADR-0016](../adr/0016-postgresql-write-path-optimization.md) · [Test đồng thời](../../src/test/java/com/diagramio/infrastructure/WriteOptimizationConcurrencyTest.java) | Thiết kế, assertion và kiểm tra cuối lượt #26 | **Đạt một phần** |
| SQL mỗi PUT | Giảm số câu SQL | Fixture PUT Bearer giảm **3→2 SQL**. Số SQL/vòng ở [mục 3.4](report.md#34-s1--đường-ghi-và-khôi-phục) gộp cả vòng nghiệp vụ. [ADR-0016](../adr/0016-postgresql-write-path-optimization.md) | Kết quả fixture PostgreSQL | **Đạt yêu cầu** |
| Hướng truyền JSONB | Một chiều với PUT, snapshot và restore | PUT bỏ lần đọc `data` cũ. Snapshot/restore sao chép trong PostgreSQL rồi trả dữ liệu cần cho phản hồi. Backup của restore chỉ trả metadata. [ADR-0016](../adr/0016-postgresql-write-path-optimization.md) | Mã và fixture đường thành công khi tối ưu bật | **Đạt yêu cầu** |
| Byte JSONB qua JDBC | Giảm **≥50%** giữa JVM và DB | Đã xác định số SQL và đường đi của payload. Chưa đo byte JDBC trước/sau theo thao tác. Xem [mục 3.4](report.md#34-s1--đường-ghi-và-khôi-phục). [ADR-0016](../adr/0016-postgresql-write-path-optimization.md) | Thiếu phép đo trong #26 | **Chưa đủ bằng chứng** |
| CPU serialization | Giảm **≥30%** | #30 giữ cơ chế hiện tại. Microbenchmark Windows cho kết quả khác nhau theo payload và chưa xác nhận mức giảm trên workload đại diện. [ADR-0022](../adr/0022-retain-raw-json-serialization.md) | Microbenchmark lịch sử; #26 chỉ có CPU toàn JVM | **Chưa đủ bằng chứng** |
| RPS và p95 | Cả hai cải thiện rõ so với C0 | C0→C1 tăng **53,16% RPS**, giảm **35,02% p95**. Xem [mục 3.4](report.md#34-s1--đường-ghi-và-khôi-phục) về các thay đổi đồng thời và tải của k6. [Comparisons #26](../../benchmarks/final/20261212T093045Z/comparisons.csv) | Thực đo #26 S1, cùng 4 VU | **Đạt yêu cầu** |

#### QAS-PERF-02 — Hiệu năng danh sách, tìm kiếm và lịch sử

| Tiêu chí | Ngưỡng yêu cầu | Kết quả và bằng chứng | Phạm vi xác minh | Đánh giá |
| --- | --- | --- | --- | --- |
| Đọc JSONB ở danh sách và kiểm quyền metadata | **0 lần** đọc `data` | Fixture danh sách khi bật projection có 0 SQL đọc `data`. Đường kiểm quyền metadata và projection lịch sử lấy các cột cần thiết. [ADR-0004](../adr/0004-cqrs-lite-diagram-list-projection.md) · [ADR-0005](../adr/0005-version-history-projection-and-pagination.md) · [ADR-0006](../adr/0006-diagram-access-metadata.md) | Fixture danh sách và mã metadata/projection | **Đạt yêu cầu** |
| SQL phân trang danh sách | Từ tối đa 4 xuống **≤2 SQL** | Fixture danh sách sơ đồ đã thử giảm **3→2 SQL**, gồm projection và `COUNT`. S2 chưa đo nhánh lịch sử có phân trang. Xem [mục 3.5](report.md#35-s2--danh-sách-tìm-kiếm-và-lịch-sử). [ADR-0004](../adr/0004-cqrs-lite-diagram-list-projection.md) · [Script S2](../../loadtest/k6/s2_list_search_open.js) | Fixture danh sách sơ đồ | **Đạt yêu cầu** |
| Execution plan B-tree và GIN | `Index Scan`/`Bitmap Index Scan`, **0 `Seq Scan`** trên truy vấn đích | Fixture B-tree và tìm kiếm GIN ASCII/tiếng Việt có plan đạt. Chưa có plan đầy đủ trên dữ liệu #26. Xem [mục 3.5](report.md#35-s2--danh-sách-tìm-kiếm-và-lịch-sử). [ADR-0007](../adr/0007-btree-indexes-for-diagram-lists-and-shares.md) · [ADR-0008](../adr/0008-pg-trgm-gin-index-for-title-search.md) | Fixture PostgreSQL 15.20 | **Đạt một phần** |
| p95 tại cùng arrival rate | Giảm **≥60%** so với C0 | C0→C1 giảm **99,71%** tại cùng tải đích 20 vòng/giây. Dropped **173→0**, nên số vòng thực phát khác nhau. [Comparisons #26](../../benchmarks/final/20261212T093045Z/comparisons.csv) · [Summary #26](../../benchmarks/final/20261212T093045Z/summary.csv) | Thực đo #26 S2 | **Đạt yêu cầu** |

#### QAS-PERF-03 — Hiệu năng đọc sơ đồ nóng

| Tiêu chí | Ngưỡng yêu cầu | Kết quả và bằng chứng | Phạm vi xác minh | Đánh giá |
| --- | --- | --- | --- | --- |
| Hit Redis | **≥80%** cho từng cache sơ đồ và share token | C2 có **1.486 hit/1.501 lần tra**, tức **99,00%** cho mỗi cache. Xem [mục 3.6](report.md#36-s3--đọc-sơ-đồ-nóng). Raw `C2/S3/run-1/prometheus_{before,after}_8081.txt`, `diagramio_cache_requests_total`. | Thực đo #26 S3, C2 | **Đạt yêu cầu** |
| SELECT tương ứng | Giảm **≥80%** cho các đường đọc dùng cache | Tổng SQL calls C0→C2 giảm **3.003→33**. `pg-stat-statements.csv` gộp các loại SQL nên chưa tách số SELECT từng đường đọc. Xem [mục 3.6](report.md#36-s3--đọc-sơ-đồ-nóng). | Thực đo #26 S3, tổng SQL | **Chưa đủ bằng chứng** |
| Kiểm quyền, ETag và body | Kiểm quyền trước khi trả `304` nếu ETag khớp, body **0 B** | C2 ghi nhận **1.199 HTTP `304`**. Mã và assertion xác nhận kiểm quyền trước khi so ETag và bỏ tạo body khi trả `304`. Xem [mục 3.6](report.md#36-s3--đọc-sơ-đồ-nóng). [ADR-0012](../adr/0012-http-etag-conditional-requests.md) · [Test ETag](../../src/test/java/com/diagramio/e2e/EtagConditionalRequestE2eTest.java) | Status #26 và cơ chế trong mã/test | **Đạt yêu cầu** |
| p95 nội bộ của `304` | **<15 ms** | C2 có p95 trong khoảng **(22,37; 27,96] ms** theo hai bucket kề. Xem [mục 3.6](report.md#36-s3--đọc-sơ-đồ-nóng). Raw `C2/S3/run-1/prometheus_{before,after}_8081.txt`, `http_server_requests_seconds_bucket{status="304"}`. | Thực đo histogram ứng dụng #26 S3 | **Chưa đạt mục tiêu** |
| Gzip cho JSON lớn | Giảm **≥65%** dung lượng truyền | Cùng response body trong fixture giảm **96,40%**. `data_received` ở #26 còn phụ thuộc tỷ lệ `200`/`304` và dữ liệu HTTP cả lượt. [ADR-0013](../adr/0013-http-gzip-compression.md) | Fixture gzip cùng nội dung | **Đạt yêu cầu** |
| p95 tổng S3 | Giảm **≥50%** so với C0 | C0→C2 giảm **35,45%**, tính từ mẫu chưa làm tròn. Xem [mục 3.6](report.md#36-s3--đọc-sơ-đồ-nóng) và raw `{C0,C2}/S3/run-1/http-metrics.csv`, `http_req_duration`. | Thực đo #26 S3 | **Chưa đạt mục tiêu** |

#### QAS-SEC-01 — Bảo vệ dịch vụ khi tranh chấp tài nguyên

| Tiêu chí | Ngưỡng yêu cầu | Kết quả và bằng chứng | Phạm vi xác minh | Đánh giá |
| --- | --- | --- | --- | --- |
| Từ chối auth flood | `429` khi vượt ngưỡng Rate Limiter | C3 có **1.021/1.080** request flood nhận `429`, khớp **1.021** rejection theo counter. Xem [mục 3.7](report.md#37-s4--đọc-khi-có-auth-flood). [HTTP status C3/S4](../../benchmarks/final/20261212T093045Z/C3/S4/run-1/http-status-by-scenario.json) | Thực đo #26 S4 | **Đạt yêu cầu** |
| Bulkhead khi bão hòa | `503` khi Bulkhead đầy | Không có `503`, counter shedding không tăng. Test riêng có assertion cho `503` khi hết permit. [ADR-0018](../adr/0018-bcrypt-bulkhead-load-shedding.md) · [Test Bulkhead](../../src/test/java/com/diagramio/e2e/BCryptBulkheadE2eTest.java) | Assertion; S4 chưa kích hoạt shedding | **Chưa đủ bằng chứng** |
| Định dạng từ chối | `Retry-After` và JSON `ErrorResponse` trên `429`/`503` | Mã và test mô tả hai trường hợp. Hiện vật S4 chưa lưu đủ header/body để kiểm tra dưới tải. [Test Rate Limiter](../../src/test/java/com/diagramio/e2e/AuthRateLimitEnabledE2eTest.java) · [Test Bulkhead](../../src/test/java/com/diagramio/e2e/BCryptBulkheadE2eTest.java) | Mã nguồn và assertion | **Đạt một phần** |
| Lỗi máy chủ | **0 HTTP `500`**, gồm traffic hợp lệ | C3/S4 ghi 0 `500`. `429` là phản hồi bảo vệ dự kiến và vẫn nằm trong phân bố status. [Summary #26](../../benchmarks/final/20261212T093045Z/summary.csv) · [Status C3/S4](../../benchmarks/final/20261212T093045Z/C3/S4/run-1/http-status-by-scenario.json) | Request thực phát trong #26 S4 | **Đạt yêu cầu** |
| Độ mạnh BCrypt | Giữ nguyên strength | Encoder giữ **strength 10** khi bật Bulkhead. [Cấu hình BCrypt](../../src/main/java/com/diagramio/config/AuthConfig.java) · [ADR-0018](../adr/0018-bcrypt-bulkhead-load-shedding.md) | Mã triển khai | **Đạt yêu cầu** |
| Luồng đọc và ghi hợp lệ | p95 ổn định, tránh mức nhiều giây/timeout như C0, **0% `500`** | Legit p95 C0→C3 **5.681,45→32,94 ms**. C3 phục vụ **721 GET hợp lệ** và không có `500`. Script legit chỉ đọc. Xem [mục 3.7](report.md#37-s4--đọc-khi-có-auth-flood). [Comparisons #26](../../benchmarks/final/20261212T093045Z/comparisons.csv) · [Script S4](../../loadtest/k6/s4_mixed_auth_flood_open.js) | Thực đo #26 S4, chỉ nhánh đọc | **Đạt một phần** |

Hợp đồng QAS-SEC-01 mô tả giới hạn đối với IP/tài khoản vượt ngưỡng. Rate Limiter hiện tại dùng khóa Redis theo **endpoint và IP nguồn**, không có bộ đếm riêng theo tài khoản. Kết quả S4 xác nhận hành vi từ chối trong phạm vi khóa đã triển khai. [Hợp đồng QAS-SEC-01](README.md) · [Mã Rate Limiter](../../src/main/java/com/diagramio/infrastructure/security/RedisAuthRateLimiter.java)

#### QAS-SEC-02 — Thu hồi quyền, replay và phòng thủ chiều sâu

| Tiêu chí | Ngưỡng yêu cầu | Kết quả và bằng chứng | Phạm vi xác minh | Đánh giá |
| --- | --- | --- | --- | --- |
| Revoke và downgrade share token xuyên replica | **100%** từ request kế tiếp trên mọi node, `404`/`403` | Cache dùng chung được xóa sau commit. Fixture dùng hai bộ service/filter trên cùng Redis, có `404` khi mở link đã thu hồi và `403` khi sửa sau downgrade. Token qua header trên sơ đồ private có thể cho `401` khi caller vô danh. Nếu eviction lỗi, mục cũ có thể tồn tại tới TTL mặc định **300 s**. [ADR-0011](../adr/0011-redis-share-token-cache-and-immediate-revocation.md) · [Fixture share cache](../../src/test/java/com/diagramio/e2e/ShareTokenCacheE2eTest.java) | Cơ chế và fixture, chưa kiểm chứng đủ trên hai JVM thật | **Đạt một phần** |
| Refresh token replay | `401` và vô hiệu hóa **100%** refresh token còn lại cùng family trong một giao dịch | Khóa dòng gốc để tuần tự hóa, thu hồi family và commit trước khi trả lỗi. Test có assertion cho replay và hai request dùng cùng token, trong đó token kế nhiệm cũng bị vô hiệu hóa. [ADR-0019](../adr/0019-refresh-token-family-revocation.md) · [AuthE2eTest](../../src/test/java/com/diagramio/e2e/AuthE2eTest.java) | Mã triển khai và `AuthE2eTest` đạt **41/41** trong lượt cục bộ [phụ lục D.3](#d3-kiểm-thử-cục-bộ-trước-bàn-giao) | **Đạt yêu cầu** |
| Giới hạn toàn body, kể cả chunked | **>2 MB** trả `413` | Nginx và Spring mặc định **3 MiB = 3.145.728 B** cho toàn body. App kiểm `Content-Length` và đếm byte thực tế với chunked. Riêng `data` vượt **2 MiB = 2.097.152 B** khi toàn body còn dưới trần HTTP trả **`400`**. Cấu hình và fixture hiện tại khác ngưỡng `413` của QAS. [ADR-0020](../adr/0020-http-request-body-limits.md) · [Nginx](../../nginx/nginx.conf) | Mã/cấu hình mặc định và fixture fixed-length/chunked | **Chưa đạt mục tiêu** |
| JSON lồng sâu | Chặn JSON lồng sâu theo kịch bản QAS | Jackson MVC và domain áp dụng giới hạn độ sâu tối đa **200**. JSON quá sâu trong body hợp lệ về kích thước trả `400`. Hợp đồng mô tả kích thích này mà chưa ấn định độ sâu riêng. [ADR-0020](../adr/0020-http-request-body-limits.md) · [Test body limit](../../src/test/java/com/diagramio/e2e/RequestBodyLimitE2eTest.java) | Mã và fixture API lịch sử | **Đạt yêu cầu** |
| Mật khẩu quá dài | **>72 byte UTF-8** trả `400`/`401`, **0 `500`** | Validator đếm byte UTF-8. ADR ghi các ca biên 72/73 byte gồm Unicode. Các ca vượt trần ở đăng ký, đăng nhập và đổi mật khẩu trả `400`. [ADR-0014](../adr/0014-bcrypt-password-utf8-byte-limit.md) | Kết quả lịch sử #25 | **Đạt yêu cầu** |
| JWT secret production | Profile `prod` thiếu/yếu secret phải fail-fast **100%** | Initializer chạy trước khi tạo bean, từ chối thiếu, rỗng, dưới **32 byte UTF-8** hoặc trùng giá trị mẫu. Bộ test cục bộ có ca kiểm tra các giá trị bị từ chối và thông báo lỗi không tiết lộ giá trị bí mật. `compose config --quiet` với biến giả chỉ xác nhận cấu hình hợp lệ. Chưa kiểm chứng startup production với image bàn giao. [ADR-0021](../adr/0021-production-profiles-and-secret-validation.md) · [Test startup](../../src/test/java/com/diagramio/config/StartupSecretValidatorTest.java) | Mã và kiểm thử cục bộ theo quy tắc validator; chưa xác nhận startup image prod | **Đạt một phần** |

#### QAS-AVAIL-01 — Failover và Redis fallback

| Tiêu chí | Ngưỡng yêu cầu | Kết quả và bằng chứng | Phạm vi xác minh | Đánh giá |
| --- | --- | --- | --- | --- |
| Chuyển sang replica sống | Nginx chuyển hướng **≤5 s** | `docker kill` lịch sử phục hồi `200` sau **2.304 ms**. Trong #26, **1,012 s** là mốc probe đầu tiên ghi JVM đã thoát và Gateway vẫn `UP`. Thời điểm chuyển mạch chưa được đo chính xác. Xem [phụ lục B.4](#b4-failover-redis-fallback-và-graceful-shutdown). [ADR-0015](../adr/0015-nginx-api-gateway-routing-offloading-gatekeeper.md) · [Failover #26](final-benchmark-issue-26.md#failover-c4-gateway-n) | Docker lịch sử và SIGTERM native #26 | **Đạt một phần** |
| Drain khi nhận SIGTERM | **≤30 s** | Spring cấu hình **30 s mỗi phase**, Compose cho app **35 s**. Thiếu timestamp hoàn tất request trên JVM nhận tín hiệu. Xem [phụ lục B.4](#b4-failover-redis-fallback-và-graceful-shutdown). [Cấu hình app](../../src/main/resources/application.yml) · [Compose](../../docker-compose.yml) | Cấu hình; chưa đo drain | **Chưa đủ bằng chứng** |
| Lỗi và duy trì dịch vụ | Tỷ lệ lỗi chuyển mạch **≤0,5%**, **0** sập toàn cục | **1.500** request đều trả `200`/`304`, 0 dropped, 0 lỗi transport/gateway quan sát. Có **972** phản hồi hợp lệ từ mẫu đầu tiên chỉ còn một JVM và **30/30** probe `UP`. Xem [phụ lục B.4](#b4-failover-redis-fallback-và-graceful-shutdown). [Hiện vật failover #26](final-benchmark-issue-26.md#failover-c4-gateway-n) | Thực đo #26 S3, mất một JVM native | **Đạt yêu cầu** |
| Redis fallback | Về PostgreSQL trong **<100 ms**, **0% `500`** | Có cache fallback và Rate Limiting fail-open với metric lỗi, cùng fixture khi Redis không truy cập được. **150 ms** là connect/command timeout mặc định. Chưa có độ trễ thực đo khi ngắt Redis dưới tải. [ADR-0009](../adr/0009-redis-cache-infrastructure-and-conditional-readiness.md) · [Fixture fallback](../../src/test/java/com/diagramio/e2e/RedisUnavailableFallbackE2eTest.java) | Mã/cấu hình và assertion; #26 chỉ dừng JVM | **Đạt một phần** |
| Readiness khi Redis lỗi | Phản ánh đúng khi tính năng Redis bật | Có assertion readiness `503 DOWN` và liveness `200 UP`. Indicator bỏ Redis PING khi cả ba cờ dùng Redis tắt. Xem [phụ lục B.4](#b4-failover-redis-fallback-và-graceful-shutdown). [Readiness indicator](../../src/main/java/com/diagramio/infrastructure/cache/RedisReadinessHealthIndicator.java) · [Fixture Redis](../../src/test/java/com/diagramio/e2e/RedisUnavailableFallbackE2eTest.java) | Mã và assertion; chưa có outage dưới tải tại HEAD | **Đạt một phần** |

#### QAS-SCALE-01 — Gatekeeper và Gateway overhead

| Tiêu chí | Ngưỡng yêu cầu | Kết quả và bằng chứng | Phạm vi xác minh | Đánh giá |
| --- | --- | --- | --- | --- |
| Topology, Offloading và Gatekeeper | So sánh 1 app Direct với Gateway 1 app và N app. Nginx giới hạn body, nén ở biên và chuyển forwarded headers. | #26 có Direct, Gateway-1 và Gateway-N với **1/1/2 JVM**. Gateway nén tại Nginx. Cấu hình Nginx giới hạn body và chuyển forwarded headers. [Ma trận #26](../../benchmarks/final/20261212T093045Z/matrix.json) · [Nginx](../../nginx/nginx.conf) | Topology #26 và cấu hình triển khai | **Đạt yêu cầu** |
| Cô lập cổng dữ liệu | **0 port** PostgreSQL/Redis lộ ra host ngoài ở triển khai chuẩn | Compose chuẩn dùng mạng nội bộ cho DB/Redis. Override dev mới publish cổng DB/Redis. ADR ghi kiểm tra Gatekeeper. [Compose chuẩn](../../docker-compose.yml) · [Compose dev](../../docker-compose.dev.yml) · [ADR-0015](../adr/0015-nginx-api-gateway-routing-offloading-gatekeeper.md) | Cấu hình chuẩn và kiểm tra lịch sử | **Đạt yêu cầu** |
| `shareUrl` | Trỏ đúng địa chỉ ngoài của Gateway | ADR ghi URL có đúng địa chỉ/cổng ngoài và truy cập qua Gateway trả `200`. [ADR-0015](../adr/0015-nginx-api-gateway-routing-offloading-gatekeeper.md) | Kết quả lịch sử qua Gateway | **Đạt yêu cầu** |
| Phase 1 E2E qua Gateway | **100%** bộ E2E Phase 1 đạt | ADR ghi **262/262** test qua Gateway với hai app và một số cờ ON. Lượt **269/269** ở [phụ lục D.3](#d3-kiểm-thử-cục-bộ-trước-bàn-giao) gọi trực tiếp app. HTTP `200` khi xuất OpenAPI qua Gateway chỉ bổ sung bằng chứng cho đường tài liệu API. [ADR-0015](../adr/0015-nginx-api-gateway-routing-offloading-gatekeeper.md) | Kết quả lịch sử; chưa chạy lại đủ bộ qua Gateway trên working tree Issue #27 | **Đạt yêu cầu** |
| Overhead p50/p95 | Báo cáo Direct so với Gateway. Từng percentile **≤5 ms HOẶC ≤10%** | Gateway-1 trượt p50/p95 S3 và p95 S4. Riêng p95 S3 tăng **14,28 ms / 43,78%** từ mẫu chưa làm tròn. Gateway-N trượt p50/p95 ở S1 và S3, cùng p95 ở S4. Xem [mục 3.8](report.md#38-gateway-và-chi-phí-thêm-replica). Raw `C4-*/<Sx>/run-1/http-metrics.csv`, `http_req_duration`. | Thực đo #26 localhost Kaggle, từng percentile | **Chưa đạt mục tiêu** |

#### QAS-DEPLOY-01 — Feature flags, observability và CI

| Tiêu chí | Ngưỡng yêu cầu | Kết quả và bằng chứng | Phạm vi xác minh | Đánh giá |
| --- | --- | --- | --- | --- |
| Điều khiển tám chiến thuật | Bật/tắt từng cờ qua biến môi trường, không sửa mã | Tám cờ ở [phụ lục A.3](#a3-ma-trận-cấu-hình-c0c4) mặc định OFF và có biến môi trường trong Compose. Full suite cục bộ bao gồm `FeatureConfigTest`, với kiểm tra mặc định và bật từng cờ độc lập. [Cấu hình app](../../src/main/resources/application.yml) · [Compose](../../docker-compose.yml) · [Test binding](../../src/test/java/com/diagramio/config/FeatureConfigTest.java) | Mã/cấu hình và full suite cục bộ | **Đạt yêu cầu** |
| Tái lập C0 khi OFF | Tắt toàn bộ cờ phải tái lập **chính xác hành vi C0** | Cờ OFF chọn đường thực thi tương ứng. C0 #26 còn dùng bộ chỉ mục baseline chuẩn bị riêng. Tắt cờ trên bản hiện tại giữ migrations, các hành vi luôn bật và mã Async Export. Lượt **269/269** xác nhận tương thích của nhóm E2E đã chạy. Chưa có đối chiếu cấu hình và hành vi với C0. [Định nghĩa C0](final-benchmark-issue-26.md) · [ADR-0023](../adr/0023-async-diagram-export-queue.md) | C0 #26 so với mã/cấu hình HEAD | **Đạt một phần** |
| Phase 1 E2E khi OFF | **100%** test Phase 1 đạt khi tám cờ OFF | **269/269** test đạt trên bảy lớp Phase 1 và `ObservabilityE2eTest`, với tám thuộc tính JVM `diagramio.features.*` đặt `false`. Các lớp và kết quả chi tiết được ghi ở [phụ lục D.3](#d3-kiểm-thử-cục-bộ-trước-bàn-giao). | Trực tiếp app cục bộ trên working tree Issue #27, trong phạm vi các lớp đã chạy | **Đạt yêu cầu** |
| Probes và Prometheus độc lập với cờ | Prometheus và liveness/readiness hoạt động khi OFF. Có HTTP p95/p99, HikariCP, JVM và metrics Redis khi áp dụng. | `ObservabilityE2eTest` đạt **5/5** trong lượt OFF, bao phủ health, liveness/readiness, histogram HTTP, HikariCP, JVM/CPU và cấu hình percentile. Khi tắt ba cờ Redis, readiness bỏ Redis PING. Series theo tính năng có thể vắng khi cờ OFF. [Cấu hình Actuator](../../src/main/resources/application.yml) · [ADR-0009](../adr/0009-redis-cache-infrastructure-and-conditional-readiness.md) · [Test observability](../../src/test/java/com/diagramio/e2e/ObservabilityE2eTest.java) | Kết quả trực tiếp app khi OFF và mã cấu hình. Còn thiếu đối chiếu theo tổ hợp cờ và môi trường triển khai | **Đạt một phần** |
| Bảo mật telemetry | Không lộ thông tin nhạy cảm | Health ẩn details/components. Nginx cho qua ba đường health và chặn Prometheus từ ngoài. Handler lỗi ghi request URI, nên cần kiểm thêm log khi URL chứa token chia sẻ. Chưa kiểm chứng đầy đủ dữ liệu nhạy cảm trong metric, phản hồi và log. [Cấu hình app](../../src/main/resources/application.yml) · [Nginx](../../nginx/nginx.conf) · [Handler](../../src/main/java/com/diagramio/api/GlobalExceptionHandler.java) | Cấu hình và rà soát mã; chưa xác nhận rò rỉ thực tế | **Đạt một phần** |
| CI và đóng gói trước merge | **100%** các tầng kiểm thử và đóng gói Docker thành công | Tại máy cục bộ, full suite **964/964** đạt, build app và export worker thành công, ba cấu hình Compose trả mã `0`. Workflow GitHub dùng Java 21, chạy Maven test, build image mặc định và kiểm tra Compose. Workflow chưa có bước build riêng target worker. Chưa có kết quả GitHub Actions hoặc bằng chứng về điều kiện chặn merge theo SHA nghiệm thu. [CI](../../.github/workflows/ci.yml) · [Dockerfile](../../Dockerfile) · [Kiểm thử cục bộ](#d3-kiểm-thử-cục-bộ-trước-bàn-giao) | Kiểm thử và đóng gói cục bộ. Trạng thái CI còn mở | **Chưa đủ bằng chứng** |

### D. Nguồn bằng chứng và khả năng tái lập

#### D.1. Danh mục nguồn và quy ước đường dẫn

| Nguồn | Đường dẫn trong repository | Phạm vi và định danh |
| --- | --- | --- |
| Hợp đồng QAS của Issue #1 | [README Phase 2](README.md) | Ngưỡng và phạm vi nghiệm thu tám QAS, dùng cho [mục 4](report.md#4-đối-chiếu-tám-qas). |
| Baseline Issue #6 | [Báo cáo baseline](baseline-c0.md) · [Số liệu từng lượt](../../benchmarks/c0/c0-per-run.csv) · [SHA](../../benchmarks/c0/commit-sha.txt) | Baseline lịch sử tại `9b92baa` trên Kaggle AMD EPYC 7B12, 4 vCPU và 31 GiB RAM. Ba lượt mỗi kịch bản S1–S4, mỗi lượt 60 giây. Dùng làm bối cảnh và tham khảo độ biến động. |
| Benchmark chính Issue #26 | [Báo cáo #26](final-benchmark-issue-26.md) · [SHA](../../benchmarks/final/20261212T093045Z/commit.txt) · [Ma trận](../../benchmarks/final/20261212T093045Z/matrix.json) · [Summary](../../benchmarks/final/20261212T093045Z/summary.csv) · [Comparisons](../../benchmarks/final/20261212T093045Z/comparisons.csv) | Phiên `20261212T093045Z` tại `63c436a`. Nguồn chính cho S1–S4 và lượt failover riêng. Raw chưa lưu trong repo được dẫn theo ID phiên, đường dẫn và tên trường. |
| Async Export Issue #28 | [Cặp đo Kaggle](../../benchmarks/issue-28/kaggle-j10eblem/report.md) · [Đối chứng](../../benchmarks/issue-28/kaggle-j10eblem/baseline.json) · [Có tải xuất](../../benchmarks/issue-28/kaggle-j10eblem/mixed.json) · [ADR-0023](../adr/0023-async-diagram-export-queue.md) | Gói mã nguồn trên nền `6ce3494` cho phép đo Kaggle riêng. ADR ghi riêng các lượt Windows. |
| Microbenchmark Issue #30 | [Hiện vật #30](../../benchmarks/issue30/README.md) · [ADR-0022](../adr/0022-retain-raw-json-serialization.md) | Base `58da677` cộng prototype. Dùng kết quả converter Windows để giải thích lựa chọn serialization. |
| ADR | [Danh mục ADR](../adr/README.md) · [ADR-0001](../adr/0001-layered-modular-monolith-api-gateway-shared-redis.md) | Quyết định, phương án thay thế và kết quả fixture đã ghi. Phạm vi phép đo lịch sử được ghi theo từng ADR. |
| Loadtest scripts | [Hướng dẫn loadtest](../../loadtest/README.md) · [Seeder](../../loadtest/seed/seed_data.py) · [Các kịch bản k6](../../loadtest/k6/) · [Runner Python](../../loadtest/scripts/run_benchmark.py) | Tham số workload, khởi tạo bộ dữ liệu và thu thập telemetry. Khi tái lập cần chọn script phù hợp với SHA đang đo. |
| Test suite và CI | [Test suite](../../src/test/) · [GitHub Actions workflow](../../.github/workflows/ci.yml) | Assertion và các bước workflow được định nghĩa. [Phụ lục D.3](#d3-kiểm-thử-cục-bộ-trước-bàn-giao) ghi kết quả cục bộ trên working tree nền `e012f84`. Chưa có kết quả GitHub Actions ở SHA nghiệm thu. |

Mã nguồn dùng để đối chiếu khi lập báo cáo ở `e012f84`, đã tích hợp Async Export từ #28. Chưa có lần chạy lại đầy đủ S1–S4 trên mốc này. Các so sánh Before/After dùng đối chứng cùng phiên #26. Các phép đo khác cung cấp bối cảnh hoặc bằng chứng cho cơ chế trong phạm vi riêng.

Các đường dẫn **trong bộ hiện vật #26** trong báo cáo tính từ thư mục `benchmarks/final/20261212T093045Z` của phiên `20261212T093045Z`, SHA `63c436abd0a914b0ca62524b2cc3141e8345d835`. Repository lưu metadata, CSV tổng hợp và một số hiện vật HTTP/failover. Chuỗi mẫu HTTP, số liệu tiến trình, SQL và các snapshot Prometheus đầy đủ nằm trong bộ hiện vật ngoài repository. [SHA phiên đo](../../benchmarks/final/20261212T093045Z/commit.txt) · [Bảng đối chiếu](../../benchmarks/final/20261212T093045Z/comparisons.csv)

#### D.2. Quy trình tái lập và lưu hiện vật

1. **Xác định phiên đo.** Ghi SHA mã nguồn, SHA-256 của JAR, phần cứng, phiên bản công cụ và topology. Chọn `63c436a` khi tái lập #26. Kết quả ở SHA nghiệm thu được lưu thành phiên riêng.
2. **Chuẩn bị dữ liệu.** Dùng seeder với profile `full` và seed `42`, ghi số dòng thực tế và manifest, sau đó tạo snapshot PostgreSQL dùng chung giữa các lượt. Điều chỉnh bộ chỉ mục C0 theo [phụ lục A.3](#a3-ma-trận-cấu-hình-c0c4). [Hướng dẫn seed](../../loadtest/README.md)
3. **Áp dụng ma trận.** Ghi giá trị hiệu lực của tám cờ, bộ chỉ mục, số JVM và tầng nén ở từng cấu hình. Giữ cùng bản build trong một cặp Before/After. [Ma trận #26](../../benchmarks/final/20261212T093045Z/matrix.json)
4. **Chạy workload theo phương pháp ở [phụ lục A.2–A.4](#a2-kiểm-soát-benchmark).** Khôi phục snapshot, chuẩn bị Redis, warm-up và reset SQL statistics theo trình tự đã mô tả. Dùng tham số VU hoặc arrival rate đúng cho từng kịch bản, 60 giây tải chính mỗi lượt khi tái lập #26. Ghi rõ số lần lặp. Lượt failover lưu riêng với tín hiệu, topology và cách lấy mẫu. [Runner](../../loadtest/scripts/run_benchmark.py) · [Phương pháp #26](final-benchmark-issue-26.md)
5. **Thu thập và đối chiếu.** Lưu k6 summary và raw HTTP, cấu hình, số liệu tiến trình, SQL, snapshot Prometheus, validation và integrity. Với failover, lưu thêm timeline và probe. Đối chiếu bảng tổng hợp với số liệu từng lượt, tính tỷ lệ từ mẫu chưa làm tròn khi có và giữ quy ước percentile của [phụ lục A.5](#a5-chỉ-số-và-quy-ước-tính-toán). [Summary #26](../../benchmarks/final/20261212T093045Z/summary.csv) · [Ví dụ hiện vật failover](final-benchmark-issue-26.md#failover-c4-gateway-n)

Bộ raw đầy đủ cần vị trí lưu chung và quyền truy cập đã xác nhận. Danh mục hiện vật cần gắn ID phiên, SHA và đường dẫn tương đối. CSV và hiện vật chọn lọc trong repository hỗ trợ đối chiếu theo phạm vi đã lưu. [Tình trạng notebook](#a6-giới-hạn-của-phiên-đo)

#### D.3. Kiểm thử cục bộ trước bàn giao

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

### E. Trade-offs và kế hoạch kiểm chứng

#### E.1. Chi phí theo từng quyết định

Bảng chi tiết bổ sung cho [mục 5.1](report.md#51-chi-phí-của-các-quyết-định-kiến-trúc); phân biệt chi phí đã quan sát, hệ quả thiết kế và chi phí chưa đo riêng.

| Chiến thuật | Thuộc tính chất lượng được cải thiện | Chi phí/rủi ro đánh đổi | Bằng chứng | QAS/ADR liên quan |
| --- | --- | --- | --- | --- |
| Layered Modular Monolith | Dễ duy trì ranh giới ba tầng, kiểm quyền tập trung và giao dịch ACID cho restore. | Các module trong một bản sao chia sẻ tài nguyên JVM và vòng đời phát hành. Khi nhân bản app, toàn bộ module cùng được nhân bản. | Hệ quả thiết kế. #26 dùng topology này. Chi phí so với tách dịch vụ chưa được đo đối chứng. | Nền chung của 8 QAS. [ADR-0001](../adr/0001-layered-modular-monolith-api-gateway-shared-redis.md) |
| List Projection và Pagination | Giảm dữ liệu phải đọc cho danh sách và kiểm quyền, giữ hợp đồng phân trang của client. | Offset sâu và truy vấn `COUNT` vẫn tốn công xử lý. Trang và tổng số có thể thấy hai trạng thái khác nhau nếu có ghi đồng thời. | Fixture xác nhận bỏ đọc `data` ở danh sách đã thử. [Mục 3.5](report.md#35-s2--danh-sách-tìm-kiếm-và-lịch-sử) ghi kết quả S2 của cả cấu hình. | PERF-02. [ADR-0004](../adr/0004-cqrs-lite-diagram-list-projection.md) · [ADR-0005](../adr/0005-version-history-projection-and-pagination.md) · [ADR-0006](../adr/0006-diagram-access-metadata.md) |
| B-tree và GIN Index | Tăng hiệu quả lọc, sắp thứ tự và tìm chuỗi con theo tiêu đề. | Duy trì chỉ mục tốn công ghi và dung lượng. Hiệu quả GIN phụ thuộc đặc điểm chuỗi tìm kiếm. | Fixture ghi nhận `Index Scan` hoặc `Bitmap Index Scan` ở các truy vấn đã thử. Chi phí ghi, lưu trữ và WAL của từng chỉ mục chưa đo riêng. | PERF-02. [ADR-0007](../adr/0007-btree-indexes-for-diagram-lists-and-shares.md) · [ADR-0008](../adr/0008-pg-trgm-gin-index-for-title-search.md) |
| PostgreSQL Write Optimization | Bớt SQL ở PUT và tránh chuyển vòng JSONB qua JVM khi sao chép snapshot/restore. | SQL chuyên biệt tăng phụ thuộc PostgreSQL. Điều kiện version, khóa dòng và giao dịch cần được giữ đúng khi thay đổi adapter. | Fixture xác nhận PUT giảm số SQL. [Mục 3.4](report.md#34-s1--đường-ghi-và-khôi-phục) ghi SQL/vòng của S1. Chưa đo riêng thời gian giữ khóa và số byte qua JDBC. | PERF-01. [ADR-0016](../adr/0016-postgresql-write-path-optimization.md) |
| Redis Diagram Cache và Share Token Cache | Giảm truy vấn đọc lặp và chia sẻ trạng thái cache giữa replica. | Tăng bộ nhớ cư trú, thêm một phụ thuộc mạng. Xóa cache thất bại sau commit có thể để lại dữ liệu hoặc quyền cũ. | #26 ghi nhận hit rate cao và RSS Redis tăng. Nguy cơ quyền cũ là hệ quả thiết kế của nhánh lỗi eviction, chưa được định lượng trong S3. | PERF-03, SEC-02, AVAIL-01. [ADR-0009](../adr/0009-redis-cache-infrastructure-and-conditional-readiness.md) · [ADR-0010](../adr/0010-redis-cache-aside-and-after-commit-eviction.md) · [ADR-0011](../adr/0011-redis-share-token-cache-and-immediate-revocation.md) |
| ETag | Bỏ tạo và truyền body cho biểu diễn chưa đổi. | Kiểm quyền và đọc trạng thái vẫn thực hiện trước `304`. Các thay đổi ảnh hưởng biểu diễn phải làm validator đổi tương ứng. | #26 đo số `304` và histogram nội bộ. Chi phí CPU tiết kiệm riêng của ETag chưa được tách. | PERF-03, SEC-02. [ADR-0012](../adr/0012-http-etag-conditional-requests.md) |
| Gzip tại app và Nginx | Giảm byte truyền cho JSON lớn, cho phép dời xử lý nén ra Gateway khi triển khai cụm. | Dùng CPU ở tầng nén và có chi phí đệm theo cấu hình. Đổi tầng nén làm thay đổi phân bổ tài nguyên. | Fixture gzip đo cùng một body. #26 đo cả đường HTTP khi đổi topology và vị trí nén, nên chưa phân tách CPU nén. | PERF-03, SCALE-01. [ADR-0013](../adr/0013-http-gzip-compression.md) · [ADR-0015](../adr/0015-nginx-api-gateway-routing-offloading-gatekeeper.md) |
| Rate Limiting | Chặn sớm request vượt ngưỡng để dành tài nguyên cho luồng nghiệp vụ hợp lệ. | Client chung IP và endpoint chia sẻ hạn mức. Fail-open giữ khả năng xác thực khi Redis lỗi nhưng giảm khả năng chặn flood. | #26 xác nhận `429` khớp counter rejection. Ảnh hưởng tới client chung IP và hành vi khi Redis lỗi dưới tải chưa được đo riêng. | SEC-01, AVAIL-01. [ADR-0017](../adr/0017-redis-distributed-auth-rate-limiting.md) |
| BCrypt Bulkhead | Giới hạn số phép băm đồng thời trên mỗi JVM và giữ nguyên BCrypt strength 10. | Request hợp lệ có thể phải chờ permit hoặc nhận `503`. Tăng replica cũng tăng tổng số permit trên host. | Thiết kế và assertion kiểm tra nhánh `503`. Lượt S4 chưa phát sinh shedding. | SEC-01. [ADR-0018](../adr/0018-bcrypt-bulkhead-load-shedding.md) |
| Gateway Routing và Offloading | Điều phối lưu lượng, cô lập cổng DB/Redis, xử lý nén và forwarded headers tại biên. | Thêm chặng proxy và một thành phần dùng chung phải vận hành. Retry request ghi cần tránh thực hiện lặp thao tác. | #26 đo chênh lệch đầu cuối của topology Direct/Gateway. Chi phí riêng của proxy chưa được cô lập. | SCALE-01, AVAIL-01. [ADR-0015](../adr/0015-nginx-api-gateway-routing-offloading-gatekeeper.md) |
| Replication và Graceful Shutdown | Duy trì phục vụ khi một JVM dừng, cho request đang xử lý cơ hội hoàn tất khi shutdown. | Mỗi JVM thêm RSS và pool kết nối vào DB. Mất host hoặc dịch vụ dữ liệu dùng chung có thể ảnh hưởng nhiều replica. | #26 quan sát replica còn lại tiếp tục phục vụ. Thời gian drain và scale-out trên nhiều máy chưa được đo. | AVAIL-01, SCALE-01. [ADR-0001](../adr/0001-layered-modular-monolith-api-gateway-shared-redis.md) · [Cấu hình shutdown](../../src/main/resources/application.yml) |
| Feature Flags và Observability | Điều khiển đường thực thi và rollback theo chiến thuật. Probes và metrics hỗ trợ đo và chẩn đoán. | Tăng số nhánh và tổ hợp cấu hình cần kiểm thử. Histogram có chi phí bộ nhớ theo bucket và cardinality. | Cấu hình, test binding và lượt E2E trực tiếp app ở [phụ lục D.3](#d3-kiểm-thử-cục-bộ-trước-bàn-giao) bổ sung bằng chứng cho vận hành khi OFF. Chi phí telemetry chưa đo riêng và chưa xác nhận đủ hành vi C0 khi OFF. | DEPLOY-01. [ADR-0002](../adr/0002-actuator-prometheus-observability.md) · [Test binding](../../src/test/java/com/diagramio/config/FeatureConfigTest.java) |

#### E.2. Phương án thay thế và điều kiện xem xét lại

ADR-0001 cân nhắc bốn phương án theo bất biến nghiệp vụ và ngân sách tài nguyên. Điều kiện xem xét lại trong bảng là nhận định của báo cáo. [ADR-0001](../adr/0001-layered-modular-monolith-api-gateway-shared-redis.md)

| Phương án | Lợi ích tiềm năng | Chi phí và lý do không chọn | Giải pháp hiện tại | Điều kiện xem xét lại |
| --- | --- | --- | --- | --- |
| Microservices | Triển khai và mở rộng riêng từng miền, cô lập tải phát sinh ở một chức năng. | Theo ADR-0001, tách Auth, Diagram, Version và Share với DB riêng làm kiểm quyền qua ranh giới mạng và tăng độ phức tạp để bảo toàn giao dịch restore. Nhiều JVM cùng hạ tầng điều phối tiêu tốn thêm tài nguyên trên host 4 vCPU. | Layered Modular Monolith với kiểm quyền tập trung và restore trong một giao dịch PostgreSQL. | Có nhu cầu mở rộng hoặc phát hành độc lập đã đo được, ranh giới dữ liệu rõ và cơ chế bảo toàn các bất biến xuyên miền. |
| Event Sourcing | Lưu lịch sử ở cấp sự kiện, hỗ trợ audit, replay và dựng lại mô hình đọc. | Theo ADR-0001, API hiện dùng PUT toàn trạng thái có version và lưu snapshot. Projection bất đồng bộ làm tăng độ phức tạp và có thể ảnh hưởng đọc sau ghi hoặc tính chính xác của ETag. | Giữ trạng thái hiện hành và snapshot trong PostgreSQL, dùng projection metadata và sao chép JSONB trong DB. | Audit ở cấp thao tác hoặc replay trở thành yêu cầu cốt lõi, đồng thời có giải pháp giữ semantics đọc sau ghi, restore và ETag. |
| Database Sharding | Phân tán tải ghi và dung lượng khi một primary chạm giới hạn. | Theo ADR-0001, shard theo chủ sở hữu làm truy vấn danh sách public phải đọc nhiều shard. Shard theo diagram làm phân tán danh sách theo chủ. Tra cứu bằng share token còn cần xác định shard trước. Chi phí đó chưa phù hợp quy mô mục tiêu. | Một PostgreSQL primary với B-tree/GIN, projection, cache và pool kết nối theo bản sao. | Bằng chứng cho thấy giới hạn ghi hoặc lưu trữ của primary sau tối ưu, và có khóa shard phù hợp cùng phương án cho danh sách public và share link. |
| Sidecar | Chuẩn hóa proxy, TLS hoặc telemetry sát từng replica, đặc biệt khi có nhiều runtime. | Theo ADR-0001, thêm proxy cạnh mỗi app Java đồng nhất trên một host Compose làm tăng số tiến trình, thêm chặng loopback và cạnh tranh tài nguyên. | Nginx xử lý các chức năng biên dùng chung. Actuator, Bulkhead và adapter Redis chạy trong app. | Có nhiều runtime hoặc yêu cầu chính sách liên dịch vụ theo workload, cùng phép đo cho thấy ngân sách vận hành và độ trễ đáp ứng được. |

#### E.3. Kế hoạch kiểm chứng các khoảng trống

| Ưu tiên | Vấn đề | Hướng cải tiến đề xuất | Cách kiểm chứng | QAS liên quan |
| --- | --- | --- | --- | --- |
| 1 | Quyền chia sẻ có thể cũ khi eviction lỗi | Giữ xóa sau commit và đánh giá cơ chế bảo đảm xóa hoặc đối chiếu lại quyền khi bước xóa thất bại. | Kiểm thử revoke và downgrade qua hai JVM thật, gồm tình huống eviction thất bại. Xác minh quyền từ request kế tiếp và ghi thời gian mục cũ còn hiệu lực. [ADR-0011](../adr/0011-redis-share-token-cache-and-immediate-revocation.md) | SEC-02 |
| 1 | Trần HTTP body hiện tại khác hợp đồng SEC-02 | Thống nhất phạm vi và đơn vị của giới hạn toàn body, sau đó căn chỉnh kiểm tra ở Gateway và app theo hợp đồng đã được chốt. | Kiểm thử tại các biên qua cả Direct và Gateway, với cả `Content-Length` và chunked. Xác nhận `413` cho lỗi giới hạn body theo hợp đồng và phân biệt lỗi kiểm tra trường `data`. [ADR-0020](../adr/0020-http-request-body-limits.md) · [Hợp đồng Phase 2](README.md) | SEC-02 |
| 1 | Chưa đo riêng chuyển mạch, drain và Redis fallback | Bổ sung timestamp theo replica; thiết kế hai lượt riêng cho việc dừng JVM/container và ngắt Redis. | Ghi thời điểm Nginx chuyển tải, thời điểm request đang xử lý hoàn tất và tỷ lệ lỗi. Đối chiếu **≤5 s** chuyển mạch, **≤30 s** drain và **≤0,5%** lỗi. Lượt Redis ghi latency fallback **<100 ms**, **0 HTTP 500** và readiness theo cờ. Xem [mục 3.9](report.md#39-failover-redis-fallback-và-drain). [Hợp đồng Phase 2](README.md) | AVAIL-01 |
| 1 | Chưa xác nhận tái lập C0 và CI ở SHA nghiệm thu | Lưu cấu hình hiệu lực, schema, bộ chỉ mục và topology của C0. Ghi riêng kết quả cục bộ ở [phụ lục D.3](#d3-kiểm-thử-cục-bộ-trước-bàn-giao) và phạm vi đóng gói worker trong workflow. | Đối chiếu hành vi C0, chạy bộ Phase 1 E2E qua Gateway, kiểm tra probes/metrics và dữ liệu nhạy cảm trong telemetry. Ghi kết quả GitHub Actions và đóng gói theo SHA. [Ma trận #26](../../benchmarks/final/20261212T093045Z/matrix.json) · [Workflow](../../.github/workflows/ci.yml) | DEPLOY-01, SCALE-01 |
| 1 | Kết quả #26 chưa đại diện cho SHA nghiệm thu | Tách tài nguyên phát tải khỏi hệ thống, lặp mỗi cấu hình–kịch bản và ghép trước/sau trong cùng môi trường, cùng dữ liệu và cùng phương pháp. | Lưu đủ lượt và mức biến động, theo dõi dấu hiệu bão hòa k6, ghi rõ SHA đo. Chạy lại S1–S4 tại SHA nghiệm thu. [Phương pháp #26](final-benchmark-issue-26.md) | PERF-01–03, SEC-01, SCALE-01 |
| 2 | Latency tổng S3 và p95 nội bộ `304` vượt mục tiêu | Phân rã thời gian kiểm quyền, đọc cache và xử lý conditional request. Tối ưu đường nóng giữ nguyên thứ tự kiểm quyền trước khi trả `304`. | Đo histogram nội bộ `304` và p95 tổng S3 ở từng thay đổi. Đối chiếu **<15 ms** nội bộ và **giảm ≥50%** tổng p95 so với C0. Xem [mục 3.6](report.md#36-s3--đọc-sơ-đồ-nóng). [ADR-0012](../adr/0012-http-etag-conditional-requests.md) · [Hợp đồng Phase 2](README.md) | PERF-03 |
| 2 | Ảnh hưởng proxy và gzip đang thay đổi cùng nhau | Tách cặp đo thêm Gateway với nén giữ nguyên khỏi cặp đo chuyển vị trí nén với topology giữ nguyên. | Đo p50/p95, byte và CPU tại từng tầng. Giữ điều kiện **≤5 ms HOẶC ≤10%** cho từng percentile Gateway. Xem [mục 3.8](report.md#38-gateway-và-chi-phí-thêm-replica). [Hợp đồng Phase 2](README.md) | SCALE-01, PERF-03 |
| 2 | S4 chưa bao phủ ghi hợp lệ và Bulkhead bão hòa | Bổ sung luồng ghi hợp lệ xen kẽ đọc. Tạo ca riêng đạt bão hòa BCrypt có kiểm soát để tách Bulkhead khỏi nhánh Rate Limiter. | Ghi p95 và lỗi theo từng luồng đọc/ghi. Kiểm tra `429`/`503`, `Retry-After`, `ErrorResponse` và counter shedding, đồng thời giữ BCrypt strength. Xem [mục 3.7](report.md#37-s4--đọc-khi-có-auth-flood). [ADR-0018](../adr/0018-bcrypt-bulkhead-load-shedding.md) | SEC-01 |
| 3 | Thiếu byte JDBC, CPU serialization và chi phí ghi do chỉ mục | Đo byte đường JVM–PostgreSQL trên PUT/snapshot/restore, profile riêng serializer và tạo cặp đối chứng chỉ thay bộ index. | Đối chiếu giảm **≥50%** byte JSONB qua JDBC và **≥30%** CPU serialization trên workload đại diện. Với index, thu SQL/plan, latency ghi, kích thước index và WAL của cùng workload. Xem [mục 3.4–3.5](report.md#34-s1--đường-ghi-và-khôi-phục). [ADR-0016](../adr/0016-postgresql-write-path-optimization.md) · [ADR-0022](../adr/0022-retain-raw-json-serialization.md) · [Hợp đồng Phase 2](README.md) | PERF-01, PERF-02 |
