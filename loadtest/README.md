# Bộ Kiểm thử Tải v2 (`S1–S4`), Trình Sinh Dữ liệu & Telemetry (`Issue #5`)

Thư mục này chứa toàn bộ công cụ đo đạc tái lập cho **DiagramIO Phase 2** (Ablation `C0 -> Full` trên local Docker và Kaggle 4 vCPU):

- `seed/seed_data.py`: Trình sinh dữ liệu mẫu deterministic theo `--seed` cố định (`users`, `diagrams` 100 KB–1.5 MB JSONB hợp lệ `DiagramData`, `diagram_versions`, `diagram_shares`), tự xác minh số dòng & schema sau khi nạp và xuất `seed/seed-manifest.json` cho k6.
- `k6/s1_regression_closed.js`: Kịch bản **S1** (closed-model `constant-vus`) hồi quy 5 bước Phase 1 với payload thực `150 KB – 900 KB` (`QAS-PERF-01`).
- `k6/s2_list_search_open.js`: Kịch bản **S2** (open-model `constant-arrival-rate`) đo danh sách, tìm kiếm tiếng Việt/ASCII và lịch sử phiên bản (`QAS-PERF-02`).
- `k6/s3_hot_read_open.js`: Kịch bản **S3** (open-model `constant-arrival-rate`) đọc lặp sơ đồ nóng kèm `X-Share-Token`, hỗ trợ bật/tắt `SEND_ETAG` và `ACCEPT_GZIP` (`QAS-PERF-03`).
- `k6/s4_mixed_auth_flood_open.js`: Kịch bản **S4** (open-model 2 executor song song) gồm luồng người dùng đọc sơ đồ hợp lệ + luồng flood `/auth/login`, `/register`, `/refresh-token` (`QAS-SEC-01`).
- `scripts/run_benchmark.sh` / `scripts/run_benchmark.py`: Chạy lẻ hoặc nối tiếp `S1–S4`, thu thập `lscpu`, `git rev-parse HEAD`, tóm tắt k6 (`p50`/`p95`/`p99`, RPS, mã HTTP `2xx/304/409/413/429/503/500`), CPU/RAM từng tiến trình (`k6`, `java`, `postgres`, `redis`, `nginx`), kiểm tra `k6` không bão hòa CPU trước backend, snapshot `/actuator/prometheus` và hook profiling CPU (JFR / `async-profiler`).

## 1. Cài đặt phụ thuộc

```bash
pip install -r loadtest/seed/requirements.txt
# Cài k6 (Linux/macOS/Windows): https://grafana.com/docs/k6/latest/set-up/install-k6/
```

## 2. Sinh dữ liệu mẫu deterministic

```bash
# Smoke test nhanh trên máy local (40 sơ đồ 100 KB - 1.2 MB, 3 versions/sơ đồ)
python3 loadtest/seed/seed_data.py \
  --dsn "postgresql://root:secretpassword@localhost:5432/diagram_app" \
  --seed 42 --profile smoke --truncate

# Bộ dữ liệu đầy đủ cho Kaggle (2000 sơ đồ 100 KB - 1.5 MB, 100 users, 6000 versions)
python3 loadtest/seed/seed_data.py \
  --dsn "postgresql://root:secretpassword@localhost:5432/diagram_app" \
  --seed 42 --profile full --truncate
```

## 3. Chạy kịch bản k6 & thu thập Telemetry

```bash
# Chạy smoke test cả 4 kịch bản S1-S4 nối tiếp (15s mỗi kịch bản)
./loadtest/scripts/run_benchmark.sh \
  --scenarios ALL \
  --base-url http://localhost:8080 \
  --duration 15s \
  --rate 10 \
  --vus 2 \
  --label smoke_c0

# Chạy riêng S3 với ETag + Gzip bật và ghi JVM Flight Recorder (.jfr)
./loadtest/scripts/run_benchmark.sh \
  --scenarios S3 \
  --base-url http://localhost:8080 \
  --duration 60s \
  --rate 40 \
  --send-etag true \
  --accept-gzip true \
  --profile-jfr \
  --label c2_s3_etag_gzip
```

Kết quả được lưu tại `loadtest/results/<timestamp>_<label>/` gồm `report.md`, `system_info.txt`, `k6_*_summary.json`, `process_metrics_*.csv`, `prometheus_before_*.txt`, `prometheus_after_*.txt` và tệp `.jfr` / flamegraph (nếu bật profiling).

## 4. Chạy bài test đếm SQL trong CI

```bash
./mvnw -Dtest=SqlCountBaselineTest test
```

## S5 — Cách ly tải xuất sơ đồ (issue #28)

Khởi động app, PostgreSQL và worker bằng `docker compose up --build`. Chạy hai lượt trên cùng máy, cùng cấu hình worker và API. Dùng DB thử nghiệm vì setup tạo tài khoản và sơ đồ mới. k6 xóa sơ đồ theo fixture sau mỗi lượt, kéo theo tác vụ và kết quả xuất. Sơ đồ tải xuất có khoảng 1,4 MiB. Kịch bản đối chứng đọc rồi cập nhật sơ đồ riêng theo từng VU. Kịch bản hỗn hợp thêm tải xuất JSON/SVG/PNG, poll đến khi hoàn tất và tải kết quả.

```sh
k6 run -e DURATION=60s -e SUMMARY_PATH=export-baseline.json loadtest/k6/s5_async_export_isolation.js
k6 run -e DURATION=60s -e EXPORT_LOAD=true -e BASELINE_SUMMARY=../../export-baseline.json -e SUMMARY_PATH=export-mixed.json loadtest/k6/s5_async_export_isolation.js
```

`BASELINE_SUMMARY` được đọc tương đối từ thư mục script `loadtest/k6` hoặc truyền đường dẫn tuyệt đối. Dùng `CORE_RATE` để chỉnh tải đọc/sửa (mặc định 12 lượt/giây) và `EXPORT_BATCHES_PER_10S` để chỉnh tải xuất (mặc định hai lô mỗi 10 giây, mỗi lô gửi đồng thời ba định dạng). `MAX_P95_INCREASE` mặc định là 0,20. Lượt hỗn hợp sẽ báo lỗi khi có lỗi thao tác, lượt bị bỏ hoặc p95 đọc/sửa vượt ngưỡng. Chạy lặp lại cả cặp để tách dao động giữa các lượt với tác động của tải xuất.
