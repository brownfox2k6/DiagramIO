# Bằng chứng thực nghiệm Issue #30

[ADR-0022](../../docs/adr/0022-retain-raw-json-serialization.md) ghi quyết định đề xuất giữ C0. Thư mục này lưu hai đợt microbenchmark tại base `58da677` với prototype trong `src/test/java`. Baseline hiệu năng HTTP lịch sử được lưu riêng. [Baseline C0 lịch sử](../../docs/phase2/baseline-c0.md)

## Hiện vật

| Đợt | CSV tổng hợp và kết quả kiểm thử | Dữ liệu từng fork |
|---|---|---|
| A/B/C | [Summary](abc/summary.csv) · [Correctness](abc/green-correctness.txt) · [Môi trường](abc/environment.txt) | 9 CSV và 9 log JVM, 450 batch đo |
| A/D | [Summary](ad/summary.csv) · [Correctness](ad/green-correctness.txt) · [Môi trường](ad/environment.txt) | 6 CSV và 6 log JVM, 390 batch đo |

Các file hiện vật là bản sao nguyên byte. CSV và log JVM của hai đợt cũng đã được đối chiếu với bản sao lưu độc lập của người dùng. [SHA256SUMS](SHA256SUMS) liệt kê các hiện vật gốc theo đường dẫn tương đối từ thư mục này. Thuộc tính Git giữ nguyên bytes của CSV, log và TXT khi checkout. Trên hệ có GNU coreutils, chạy `sha256sum -c SHA256SUMS` từ thư mục này để kiểm tra bản sao.

## Cách đọc số liệu

A dùng `@JsonRawValue` và `RawSerializer` của các DTO production. B tạo `SerializedString` mới mỗi op. C mã hóa toàn payload qua `String.getBytes(UTF_8)`. D dùng `CharsetEncoder` và buffer giới hạn 8 KiB. B/C/D được lắp bằng mix-in ở tầng test. E chưa được triển khai.

Trong mỗi JVM, tổng hợp năm batch đo của từng workload. CPU, wall time, allocation và output byte/op dùng trung bình của năm batch. Throughput mỗi fork lấy tổng op chia tổng wall time của năm batch. GC count và time lấy tổng của năm batch. Sau đó lấy median/min/max giữa ba fork. Cột `cpu_improvement_pct` dùng `100 × (CPU_A − CPU_ứng_viên) / CPU_A`. Cột `allocation_change_pct` dùng `100 × (allocation_ứng_viên − allocation_A) / allocation_A`. Dùng A trong cùng đợt và cùng cấu hình payload. Giá trị CPU của một fork rất nhanh có thể về 0 do độ phân giải bộ đếm thread trên Windows. Đối chiếu thêm wall time và khoảng biến động khi đọc kết quả.

Các size trong cột `data_bytes` chỉ tính field `data`. `output_bytes_op` tính cả envelope. Allocation là tổng byte JVM ghi nhận đã cấp phát trên thread ghi, còn GC count/time là bộ đếm toàn JVM trong cửa sổ đo. Throughput là op/s ghi qua converter với counting sink. Số này chưa bao gồm container, gzip, mạng, DB, xác thực, p95 HTTP hoặc các yếu tố đồng thời. Các lần chạy dùng fixture tổng hợp, không gán trọng số production. [Thiết kế fixture](../../src/test/java/com/diagramio/issue30/RawJsonFixtures.java)

## Tái lập từ source

Dùng Java 21, Maven Wrapper và cây source có đủ năm file prototype [issue30](../../src/test/java/com/diagramio/issue30/). Lấy cùng phiên bản mã với ADR khi đối chiếu số liệu. Chạy từ root repository. Ví dụ dưới đây dùng PowerShell trên Windows. Trong shell POSIX dùng `./mvnw`, đọc nội dung file classpath làm chuỗi và dùng `:` làm dấu phân cách classpath.

```powershell
.\mvnw.cmd "-Dtest=RawJsonPrototypeTest" test
if ($LASTEXITCODE -ne 0) { throw "Correctness test failed" }

.\mvnw.cmd "-DincludeScope=test" "-Dmdep.outputFile=target/issue30-classpath.txt" dependency:build-classpath
if ($LASTEXITCODE -ne 0) { throw "Could not build the benchmark classpath" }

$dependencies = (Get-Content -LiteralPath 'target/issue30-classpath.txt' -Raw).Trim()
$classpath = "target/classes;target/test-classes;$dependencies"
$run = "target/issue30-repro-$(Get-Date -Format yyyyMMdd-HHmmss)"
java -cp $classpath com.diagramio.issue30.RawJsonMicrobenchmark "$run/abc"
if ($LASTEXITCODE -ne 0) { throw "A/B/C benchmark failed" }
java -cp $classpath com.diagramio.issue30.RawJsonMicrobenchmark --ad "$run/ad"
if ($LASTEXITCODE -ne 0) { throw "A/D benchmark failed" }
```

Harness chỉ chạy khi gọi `main()`. Maven test thông thường chỉ chạy lớp correctness theo quy tắc discovery của Surefire. Harness tạo JVM con với `-Xms256m -Xmx256m -XX:+UseG1GC`, kiểm byte parity bên ngoài vùng đo và từ chối ghi đè CSV/log của đợt đã có. Dùng thư mục mới cho mỗi lần chạy và tránh tải nền nếu muốn so sánh CPU. Các lệnh tái lập chuẩn trên đây chưa được chạy từ checkout sạch trong bước ghi ADR.

### Quy trình offline đã dùng trong đợt đo

Trong sandbox, Maven Wrapper gặp lỗi khởi động và compiler không dùng được cache nằm ngoài workspace. Đợt đo dùng Maven 3.9.9 đã có sẵn với `-o` và bản sao cache dependency trong thư mục build. Classpath test được lấy từ Surefire của đợt đó để biên dịch lại prototype bằng `javac --release 21 -encoding UTF-8`. Sau khi correctness pass, harness được gọi bằng `java -cp` với snapshot class test-only cố định cho từng đợt. Cache, class đã biên dịch và Surefire XML chứa đường dẫn riêng không nằm trong bộ hiện vật này. Quy trình chuẩn ở trên tạo classpath mới từ Maven và không cần Surefire cũ.
