# Benchmark C0–C4 trên Kaggle CPU

Ngày 2026-12-12, DiagramIO hoàn thành 28 lượt đo chính và một lượt failover S3 cho [issue #26](https://github.com/brownfox2k6/DiagramIO/issues/26). Cả 28 lượt chính có mã thoát 0. Không ghi nhận HTTP 500, lỗi kết nối/gateway mã 0, 502 hoặc 504, hay vi phạm các kiểm tra toàn vẹn dữ liệu. Failover bằng SIGTERM đã được kiểm chứng. **Failover bằng `docker stop` chưa được kiểm chứng.**

## Môi trường và phương pháp

- Một phiên Kaggle CPU x86_64, Intel Xeon 2,20 GHz, 4 vCPU, 31 GiB RAM. PostgreSQL, Redis, JVM, Nginx và k6 cùng dùng tài nguyên trên notebook. Docker không khả dụng.
- Checkout `63c436abd0a914b0ca62524b2cc3141e8345d835`, cùng bản JAR và cùng bộ dữ liệu `full`, seed `42`. Khôi phục snapshot PostgreSQL, chạy `ANALYZE` và làm sạch Redis trước mỗi lượt. Warm-up S3 trong 20 giây ở 5 lượt lặp/giây, sau đó đặt lại bộ đếm `pg_stat_statements` trước khi đo.
- Mỗi cấu hình chạy S1–S4 một lượt, mỗi lượt 60 giây. S1 dùng 4 VU. S2 và S3 lần lượt nhắm 20 và 25 lượt lặp/giây. S4 nhắm 12 lượt đọc hợp lệ và 18 lượt tải xác thực mỗi giây. RPS trong bảng là số HTTP request/giây k6 ghi nhận.
- C0 của bảng là cấu hình tái lập trong phiên #26 với các feature flag tắt và bộ chỉ mục baseline. Lần đo [C0 của issue #6](baseline-c0.md) có SHA, máy và số lần lặp riêng.
- C1 bật list projection và write optimization. C2 bổ sung read cache, share-token cache, ETag và gzip. C3 bổ sung rate limiting và BCrypt bulkhead. C4 Direct gọi thẳng một JVM. Hai cấu hình Gateway chuyển gzip sang Nginx và lần lượt dùng một hoặc hai JVM.

[SHA](../../benchmarks/final/20261212T093045Z/commit.txt) · [CPU](../../benchmarks/final/20261212T093045Z/lscpu.txt) · [RAM](../../benchmarks/final/20261212T093045Z/memory.txt) · [Phiên bản công cụ](../../benchmarks/final/20261212T093045Z/tool-versions.json) · [Ma trận feature flag](../../benchmarks/final/20261212T093045Z/matrix.json)

## Kết quả benchmark

Mỗi ô S1–S4 ghi **RPS / p95 (ms)**. Cột cuối là p95 riêng của luồng đọc hợp lệ S4, tính bằng ms.

| Cấu hình | S1 | S2 | S3 | S4 | S4 hợp lệ p95 |
| --- | ---: | ---: | ---: | ---: | ---: |
| C0 | 51,02 / 189,09 | 16,57 / 3.975,05 | 25,01 / 49,80 | 22,73 / 4.790,02 | 5.681,45 |
| C1 | 78,14 / 122,88 | 19,71 / 11,71 | 25,00 / 48,95 | 29,62 / 118,26 | 46,30 |
| C2 | 61,72 / 144,71 | 19,71 / 13,87 | 25,01 / 32,15 | 29,62 / 116,23 | 37,17 |
| C3 | 67,79 / 139,42 | 19,55 / 16,66 | 25,01 / 39,11 | 29,60 / 31,71 | 32,94 |
| C4 Direct | 58,51 / 156,38 | 19,69 / 14,40 | 25,00 / 32,61 | 29,56 / 35,03 | 36,10 |
| C4 Gateway-1 | 64,73 / 143,87 | 19,69 / 14,44 | 25,01 / 46,88 | 29,56 / 40,40 | 42,86 |
| C4 Gateway-N | 51,41 / 179,01 | 19,56 / 18,43 | 25,01 / 45,57 | 29,38 / 65,14 | 56,10 |

- Từ C0 đến C3, p95 S2 giảm từ 3.975,05 xuống 16,66 ms. p95 luồng hợp lệ S4 giảm từ 5.681,45 xuống 32,94 ms. k6 bỏ 173 lượt ở C0/S2 và 380 lượt ở C0/S4. Mọi lượt chính còn lại có 0 lượt bị bỏ.
- Ở C3/S4, 721 request đọc hợp lệ trả HTTP 200. Luồng tải xác thực nhận 1.021 phản hồi HTTP 429. [Phân bố mã HTTP C3/S4](../../benchmarks/final/20261212T093045Z/C3/S4/run-1/http-status-by-scenario.json)
- Từ Gateway-1 đến Gateway-N, S3 giữ 25,01 RPS và p95 giảm từ 46,88 xuống 45,57 ms. S1 giảm từ 64,73 xuống 51,41 RPS và p95 tăng từ 143,87 lên 179,01 ms. Một lượt trên máy 4 vCPU dùng chung cho toàn bộ hệ thống chỉ cho thấy hiệu năng quan sát được trong phiên này.

[Bảng số liệu từng lượt](../../benchmarks/final/20261212T093045Z/summary.csv) · [So sánh giữa các cấu hình](../../benchmarks/final/20261212T093045Z/comparisons.csv)

## Failover C4 Gateway-N

Khi k6 đang chạy S3 qua Nginx với hai replica JVM, notebook gửi **SIGTERM** cho một replica khoảng 20 giây sau khi bắt đầu đo. Gateway trả `UP` trong cả 30 lần kiểm tra readiness. Ở mốc **1,012 giây sau khi gửi SIGTERM**, lần kiểm tra đầu tiên ghi nhận replica đã thoát và gateway vẫn `UP`.

| Chỉ số | Kết quả |
| --- | ---: |
| HTTP request | 1.500 |
| HTTP 200 / 304 | 302 / 1.198 |
| RPS | 25,00 |
| p95 | 44,54 ms |
| HTTP 500 / 503 | 0 / 0 |
| Lỗi kết nối/gateway mã 0, 502 hoặc 504 | 0 |
| Lượt k6 bị bỏ | 0 |
| Diagram hoặc version có JSON sai cấu trúc / version trùng | 0 |

**Phần còn mở của #26:** Kaggle không có Docker, nên `docker stop` chưa được kiểm chứng. Cần lặp lại S3 qua gateway với hai replica trong Docker, dừng một container bằng `docker stop` khi đang có tải và lưu kết quả k6, readiness cùng kiểm tra toàn vẹn dữ liệu.

[Readiness probes](../../benchmarks/final/20261212T093045Z/C4-Gateway-N/S3/failover/failover.json) · [k6 summary](../../benchmarks/final/20261212T093045Z/C4-Gateway-N/S3/failover/k6_S3_summary.json) · [Xác nhận lượt chạy](../../benchmarks/final/20261212T093045Z/C4-Gateway-N/S3/failover/validation.json) · [Toàn vẹn dữ liệu](../../benchmarks/final/20261212T093045Z/C4-Gateway-N/S3/failover/integrity.json)
