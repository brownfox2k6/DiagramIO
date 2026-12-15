# DiagramIO

DiagramIO là backend REST API cho ứng dụng vẽ sơ đồ UML và ERD trực tuyến trong môn Kiến trúc phần mềm. Phase 2 kế thừa nền tảng nghiệp vụ từ Phase 1 (`Phamminh161005/DiagramIO`), giữ nguyên các chức năng tài khoản, lưu trữ, lịch sử phiên bản và chia sẻ sơ đồ. Nhóm bổ sung tối ưu truy vấn và đường ghi JSONB, Redis cache, bảo vệ luồng xác thực, Nginx API Gateway cho cụm hai bản sao và xuất sơ đồ bất đồng bộ. Giao diện canvas và cộng tác thời gian thực nằm ngoài phạm vi.

### Nhóm Phase 2

| Thành viên | GitHub | Đóng góp chính |
| --- | --- | --- |
| Nguyễn Trọng Đại | [@brownfox2k6](https://github.com/brownfox2k6) | Bộ tải k6 v2, tối ưu đường ghi PostgreSQL, ETag/Gzip, cụm đa bản sao và Nginx API Gateway, Redis auth rate limiting |
| Nguyễn Khắc Tùng | [@TKNwork](https://github.com/TKNwork) | BCrypt Bulkhead, Refresh Token Family, kiểm tra secret production, benchmark Kaggle C0-C4 và failover, Async Export worker |
| Hà Hoàng Kim Chi | [@hhkc861](https://github.com/hhkc861) | Giới hạn request body, CORS, giới hạn 72-byte BCrypt, thử nghiệm serialize JSONB, đồng bộ OpenAPI, biểu đồ và báo cáo Phase 2 |

## Chạy nhanh

Máy cần có Docker và Docker Compose. Nếu chạy từ IDE hoặc Maven Wrapper thì cần thêm JDK 21. Chạy lệnh dưới đây từ thư mục gốc bằng PowerShell:

```powershell
if (-not (Test-Path .env)) { Copy-Item .env.example .env }
docker compose up -d --build
```

Compose chuẩn khai báo 5 service và chạy 6 container: hai replica của `app`, cùng một container cho mỗi service `gateway`, `postgres`, `redis` và `export-worker`. Host chỉ gọi vào Gateway. App, PostgreSQL và Redis nằm trong mạng Docker nội bộ và không mở cổng ra ngoài.

| Điểm truy cập | URL mặc định |
| --- | --- |
| API | `http://localhost:8080/api/v1` |
| Swagger UI | `http://localhost:8080/swagger-ui.html` |
| OpenAPI runtime | `http://localhost:8080/v3/api-docs.yaml` |
| Health API | `http://localhost:8080/api/v1/health` |

Biến `APP_PORT` đổi cổng ngoài của Gateway (mặc định `8080`). Nếu sửa cổng trong `.env`, cần đổi các URL trên cho khớp.

## Kiến trúc Phase 2

DiagramIO dùng mô hình Layered Modular Monolith trên Java 21, Spring Boot, PostgreSQL 15, Redis 7 và Nginx. Hướng phụ thuộc mã nguồn là `api -> domain <- infrastructure`, khóa tự động bằng [ArchitectureTest](src/test/java/com/diagramio/ArchitectureTest.java). Package `config` lắp ghép các adapter và service.

| Package | Trách nhiệm |
| --- | --- |
| [api](src/main/java/com/diagramio/api/) | Controller, DTO, kiểm tra đầu vào và ánh xạ lỗi HTTP |
| [domain](src/main/java/com/diagramio/domain/) | Nghiệp vụ, quy tắc phân quyền và các interface bằng Java thuần |
| [infrastructure](src/main/java/com/diagramio/infrastructure/) | Adapter PostgreSQL, Redis, JPA và phần xác thực |
| [config](src/main/java/com/diagramio/config/) | Lắp ghép bean và cấu hình Spring, security, OpenAPI |

```mermaid
flowchart LR
    Client --> Gateway["Nginx Gateway"]
    Gateway --> App1["App replica 1"]
    Gateway --> App2["App replica 2"]
    App1 --> PG[("PostgreSQL")]
    App2 --> PG
    App1 --> Redis[("Redis")]
    App2 --> Redis
    Worker["Export worker"] -->|"Nhận tác vụ, lưu kết quả"| PG
```

Nginx chia tải cho hai app replica. API lưu tác vụ và snapshot Export vào PostgreSQL. Worker chạy trên JVM riêng với profile `export-worker`, nhận tác vụ rồi ghi kết quả qua PostgreSQL mà không mở HTTP server. Redis dùng chung cho cache và rate limiting khi các cờ tương ứng bật. [ADR-0001](docs/adr/0001-layered-modular-monolith-api-gateway-shared-redis.md) · [ADR-0023](docs/adr/0023-async-diagram-export-queue.md)

API nhận `Caller` hoặc `@CurrentUser`, dùng Bearer JWT hoặc `X-Share-Token` tùy endpoint. `DiagramAccess` kiểm tra quyền trên từng sơ đồ. Chỉ chủ sở hữu mới quản lý được link chia sẻ; link `view` cho xem sơ đồ và lịch sử, còn link `edit` cho phép sửa, lưu và khôi phục phiên bản. Khi cập nhật, client gửi kèm `version`. Nếu `version` lệch với CSDL, API trả `409 Conflict` và giữ nguyên bản đã lưu. Phiên bản đã lưu là bất biến; lúc khôi phục, hệ thống tự chụp một bản dự phòng rồi chép phiên bản đích đè lên trong cùng một transaction.

Flyway quản lý [migrations](src/main/resources/db/migration/) và Hibernate kiểm tra schema khi khởi động. Khi sửa schema, cần thêm file migration mới thay vì sửa file cũ.

## Cải tiến Phase 2 và kết quả Before/After

### Các nút thắt Phase 1 và cách xử lý

| Nút thắt Phase 1 | Cải tiến Phase 2 | ADR | Kết quả đo |
| --- | --- | --- | --- |
| Danh sách và tìm kiếm nạp thừa cột `data` JSONB (tới 2 MB), quét toàn bảng (`Seq Scan`) | CQRS-lite projection, B-tree và GIN `pg_trgm` index, metadata nhẹ cho `DiagramAccess` | [ADR-0004](docs/adr/0004-cqrs-lite-diagram-list-projection.md), [ADR-0007](docs/adr/0007-btree-indexes-for-diagram-lists-and-shares.md), [ADR-0008](docs/adr/0008-pg-trgm-gin-index-for-title-search.md) | S2 p95 từ 3.975,05 xuống 11,71 ms (−99,71%), dropped từ 173 về 0 |
| `PUT`, snapshot và restore chở lặp khối JSONB qua JVM | Conditional `UPDATE` và sao chép JSONB thẳng trong PostgreSQL | [ADR-0016](docs/adr/0016-postgresql-write-path-optimization.md) | S1 RPS từ 51,02 lên 78,14 (+53,16%), p95 từ 189,09 xuống 122,88 ms (−35,02%) |
| Đọc lặp sơ đồ nóng và tra `X-Share-Token` luôn chạm PostgreSQL, gửi lại toàn bộ JSON | Redis Cache-Aside (xóa sau commit), `ETag`/`304`, Gzip theo ngưỡng | [ADR-0010](docs/adr/0010-redis-cache-aside-and-after-commit-eviction.md), [ADR-0011](docs/adr/0011-redis-share-token-cache-and-immediate-revocation.md), [ADR-0012](docs/adr/0012-http-etag-conditional-requests.md), [ADR-0013](docs/adr/0013-http-gzip-compression.md) | S3 cache hit 99,00%, SQL từ 3.003 xuống 33, p95 từ 49,80 xuống 32,15 ms (−35,45%) |
| Auth flood làm BCrypt chiếm hết 4 vCPU, kéo chậm các API sơ đồ | Redis Rate Limiting `/auth/*`, BCrypt Bulkhead, Token Family replay detection, chặn body và mật khẩu > 72 byte | [ADR-0017](docs/adr/0017-redis-distributed-auth-rate-limiting.md), [ADR-0018](docs/adr/0018-bcrypt-bulkhead-load-shedding.md), [ADR-0019](docs/adr/0019-refresh-token-family-revocation.md), [ADR-0020](docs/adr/0020-http-request-body-limits.md) | S4 p95 đọc hợp lệ từ 5.681,45 xuống 32,94 ms (−99,42%), chặn 1.021/1.080 flood bằng `429` |
| Chạy một bản sao dễ thành điểm lỗi đơn, lộ cổng dữ liệu | Nginx API Gateway (Routing, Offloading, Gatekeeper), 2 replica stateless và Graceful Shutdown | [ADR-0015](docs/adr/0015-nginx-api-gateway-routing-offloading-gatekeeper.md) | Failover dừng 1 JVM phục vụ đủ 1.500/1.500 request `200`/`304`, 0 dropped iterations |
| Tác vụ xuất sơ đồ nặng tranh tài nguyên với luồng HTTP | Hàng đợi PostgreSQL (`FOR UPDATE SKIP LOCKED`) và Export worker JVM riêng (`202 Accepted`) | [ADR-0023](docs/adr/0023-async-diagram-export-queue.md) | S5 hoàn tất 39/39 tác vụ xuất; p95 đọc và sửa tăng dưới 20% |

### Số liệu Before/After trên Kaggle CPU (4 vCPU, 31 GiB RAM)

Nhóm chạy ma trận đo Ablation từ C0 qua C1, C2, C3 tới C4 trên cùng cấu hình Kaggle 4 vCPU (benchmark `#26`, commit `63c436a`, phiên `20261212T093045Z`). C0 là đối chứng dựng lại trong cùng phiên đo. Phép đo Async Export S5 (`#28`) chạy trên cùng phần cứng Kaggle CPU với workload riêng.

| Kịch bản | Cặp đo | Trước (C0) | Sau | Thay đổi |
| --- | --- | --- | --- | --- |
| S1: Ghi, snapshot và khôi phục | C0 sang C1 | 51,02 RPS, p95 189,09 ms | 78,14 RPS, p95 122,88 ms | RPS +53,16%, p95 −35,02% |
| S2: Danh sách, tìm kiếm, lịch sử | C0 sang C1 | p95 3.975,05 ms, 173 dropped | p95 11,71 ms, 0 dropped | p95 −99,71%, hết bỏ vòng |
| S3: Đọc tập sơ đồ nóng | C0 sang C2 | p95 49,80 ms, 3.003 SQL | p95 32,15 ms, 33 SQL, 99% hit | p95 −35,45%, SQL −98,90% |
| S4: Đọc hợp lệ dưới auth flood | C0 sang C3 | p95 5.681,45 ms, 380 dropped | p95 32,94 ms, 1.021/1.080 `429` | p95 đọc hợp lệ −99,42% |

![S2: RPS và p95 HTTP theo bảy cấu hình, p95 dùng trục log](docs/phase2/report-assets/s2-before-after.png)

![S4: RPS và p95 HTTP tổng thể theo bảy cấu hình, p95 dùng trục log](docs/phase2/report-assets/s4-before-after.png)

S3 giảm 35,45% p95, chưa đạt mốc 50%. Sau khi bỏ được 98,90% truy vấn DB, phần tốn thời gian dồn sang CPU serialize và mạng loopback trên cùng host 4 vCPU. Chuyển gzip ra Nginx Gateway cắt 96,45% dung lượng truyền tải nhưng làm tăng độ trễ ở lớp biên. Chạy 2 replica trên một host 4 vCPU giúp giữ dịch vụ sống khi một JVM dừng, không tăng RPS tổng. Chi tiết bảng Ablation, đối chiếu 8 QAS và đánh đổi kiến trúc nằm ở [báo cáo Phase 2](docs/phase2/report.md).

### Đối chiếu yêu cầu Phase 2 (`2026.md`)

| Yêu cầu đề bài | Minh chứng trong repo |
| --- | --- |
| Đề xuất kiến trúc từ đánh giá hệ thống hoặc đặc tả | [Đặc tả ADD, 6 ASR và 8 QAS](docs/phase2/README.md) · [23 ADR](docs/adr/README.md) |
| Đánh giá Trước/Sau và giải thích lý do từng cải tiến | [Báo cáo Before/After](docs/phase2/report.md) · [Phụ lục minh chứng](docs/phase2/report-evidence.md) |
| Đánh giá trên một cấu hình phần cứng cố định (Kaggle CPU) | [Final Benchmark #26 (Kaggle 4 vCPU)](docs/phase2/final-benchmark-issue-26.md) · [Hướng dẫn tái lập](loadtest/README.md) |
| Xây dựng kiến trúc hợp bài toán, giữ ranh giới sạch và Docker | `api -> domain <- infrastructure` ([ArchUnit](src/test/java/com/diagramio/ArchitectureTest.java)) · [Docker Compose](docker-compose.yml) · 964/964 tests pass |

## Cách chạy theo môi trường

### Development từ IDE hoặc Maven Wrapper

```powershell
docker compose -f docker-compose.yml -f docker-compose.dev.yml up -d postgres redis
.\mvnw.cmd spring-boot:run
```

Có thể chạy `DiagramioApplication` trực tiếp từ IDE. File dev override mở cổng PostgreSQL và Redis ra host. Cần kiểm tra `SPRING_DATASOURCE_URL` trỏ đúng `localhost` và `POSTGRES_PORT`, đồng thời đặt `REDIS_HOST=localhost` và `REDIS_PORT` đúng cổng đã mở. App đọc cấu hình local từ biến môi trường hoặc `.env`. API mặc định nghe cổng `8080`, nên cần đổi cổng nếu Gateway đang chạy cùng lúc. Cách này không khởi động worker. [Dev override](docker-compose.dev.yml)

### Production

Điền `POSTGRES_USER`, `POSTGRES_PASSWORD` và `JWT_SECRET` vào file `.env.prod.local` (đã có trong `.gitignore`), hoặc truyền qua biến môi trường rồi bỏ cờ `--env-file`:

```powershell
docker compose --env-file .env.prod.local -f docker-compose.yml -f docker-compose.prod.yml config --quiet
docker compose --env-file .env.prod.local -f docker-compose.yml -f docker-compose.prod.yml up -d --build
```

File prod override bật profile `prod` cho API. Khi khởi động, API dừng ngay nếu `JWT_SECRET` thiếu, rỗng, trùng một trong hai giá trị mẫu hoặc ngắn hơn 32 byte UTF-8. Tên đăng nhập và mật khẩu DB cũng phải khác rỗng và khác mật khẩu mẫu; quy tắc tương tự áp dụng cho các trường ghi đè ở Hikari. Với DB mới, cần đổi mật khẩu tài khoản mẫu do Flyway V2 tạo trước khi mở truy cập. Worker giữ profile `export-worker` và lấy cấu hình DB từ Compose. [Prod override](docker-compose.prod.yml) · [ADR-0021](docs/adr/0021-production-profiles-and-secret-validation.md)

### Chạy riêng Export worker

Compose chuẩn đã gồm worker. Nếu muốn chạy riêng worker cùng các dịch vụ phụ thuộc:

```powershell
docker compose up -d --build export-worker
```

Khi cụm dùng override hoặc file môi trường riêng, giữ nguyên các đối số `-f` và `--env-file`. Worker chờ PostgreSQL healthy và không có HTTP healthcheck; trạng thái healthy của Gateway chỉ kiểm tra phần HTTP của API. Muốn thử worker, tạo một tác vụ Export rồi theo dõi tới khi trạng thái thành `COMPLETED`. [Compose chuẩn](docker-compose.yml) · [Profile worker](src/main/resources/application-export-worker.yml)

### Biến môi trường thường dùng

<details>
<summary>Xem bảng biến môi trường (Gateway, PostgreSQL, Redis, Pool/JVM, Rate Limit, Bulkhead)</summary>

| Biến | Mặc định và phạm vi |
| --- | --- |
| `APP_PORT` | `8080`, cổng host của Gateway |
| `POSTGRES_DB`, `POSTGRES_PORT` | DB `diagram_app`. Dev override mở cổng PostgreSQL ở `5432` |
| `POSTGRES_USER`, `POSTGRES_PASSWORD`, `JWT_SECRET` | Có giá trị mẫu cho local. Cả ba bắt buộc khi dùng Compose prod |
| `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME`, `SPRING_DATASOURCE_PASSWORD` | Chạy trực tiếp mặc định `jdbc:postgresql://localhost:5432/diagram_app`. Compose cấp URL nội bộ `postgres:5432` cho app và worker |
| `REDIS_HOST`, `REDIS_PORT`, `REDIS_TIMEOUT`, `REDIS_MAXMEMORY` | Chạy trực tiếp dùng `localhost:6379`. Trong Compose dùng `redis:6379`. Timeout kết nối và lệnh mặc định `150ms`, giới hạn Redis Compose `128mb` |
| `SHUTDOWN_TIMEOUT`, `HIKARI_MAX_POOL_SIZE`, `HIKARI_MIN_IDLE`, `JAVA_OPTS` | Timeout shutdown của app là `30s`, Compose chờ tối đa `35s`. Pool app mặc định tối đa 15 kết nối và tối thiểu 5 kết nối nhàn rỗi mỗi replica. Worker đặt 2/0 và có cờ JVM riêng |
| `CORS_ALLOWED_ORIGINS` | Danh sách origin phân cách bằng dấu phẩy, mặc định `http://localhost:3000,http://localhost:5173`. Cấu hình chứa wildcard bị từ chối |
| `DIAGRAMIO_MAX_REQUEST_BODY_BYTES` | `3145728` byte (3 MiB), trần HTTP body của app. Nginx có trần riêng `3m`. Trường `data` của sơ đồ giới hạn riêng 2 MiB UTF-8 |
| `DIAGRAMIO_CACHE_DIAGRAM_TTL_SECONDS`, `DIAGRAMIO_CACHE_SHARE_TOKEN_TTL_SECONDS` | Mỗi TTL mặc định 300 giây |
| `RATE_LIMIT_AUTH_CAPACITY`, `RATE_LIMIT_WINDOW_SECONDS` | 20 yêu cầu trong cửa sổ 60 giây theo IP và endpoint xác thực khi bật rate limiting |
| `BCRYPT_MAX_CONCURRENT`, `BCRYPT_MAX_WAIT_MS` | 3 phép BCrypt đồng thời mỗi replica, chờ tối đa 200 ms khi bật bulkhead |
| `GZIP_MIN_RESPONSE_SIZE` | `2048B`, ngưỡng nén phản hồi của app khi bật gzip |

Xem chi tiết trong [mẫu môi trường](.env.example), [application.yml](src/main/resources/application.yml) và [cấu hình Nginx](nginx/nginx.conf).

</details>

## Feature Flags

Tám cờ tính năng cho phép bật hoặc tắt từng chiến thuật khi đo Ablation (C0-C4) trên cùng một bản build.

<details>
<summary>Xem danh sách 8 Feature Flags và cách bật qua Docker Compose</summary>

| Spring property | Biến ưu tiên | Biến tương thích | Mặc định | Tác dụng khi bật |
| --- | --- | --- | --- | --- |
| `diagramio.features.list-projection` | `DIAGRAMIO_FEATURES_LIST_PROJECTION` | `FEATURE_LIST_PROJECTION` | `false` | Dùng projection để chỉ đọc các cột cần cho danh sách |
| `diagramio.features.read-cache` | `DIAGRAMIO_FEATURES_READ_CACHE` | `FEATURE_READ_CACHE` | `false` | Cache sơ đồ trong Redis |
| `diagramio.features.share-token-cache` | `DIAGRAMIO_FEATURES_SHARE_TOKEN_CACHE` | `FEATURE_SHARE_TOKEN_CACHE` | `false` | Cache kết quả tra token chia sẻ trong Redis |
| `diagramio.features.etag` | `DIAGRAMIO_FEATURES_ETAG` | `FEATURE_ETAG` | `false` | Dùng ETag và trả `304` cho conditional GET |
| `diagramio.features.gzip` | `DIAGRAMIO_FEATURES_GZIP` | `FEATURE_GZIP` | `false` | Nén phản hồi tại app |
| `diagramio.features.rate-limiting` | `DIAGRAMIO_FEATURES_RATE_LIMITING` | `FEATURE_RATE_LIMITING` | `false` | Giới hạn tần suất xác thực bằng Redis |
| `diagramio.features.bcrypt-bulkhead` | `DIAGRAMIO_FEATURES_BCRYPT_BULKHEAD` | `FEATURE_BCRYPT_BULKHEAD` | `false` | Giới hạn số phép BCrypt chạy đồng thời trên mỗi replica |
| `diagramio.features.write-optimization` | `DIAGRAMIO_FEATURES_WRITE_OPTIMIZATION` | `FEATURE_WRITE_OPTIMIZATION` | `false` | Bật đường ghi PostgreSQL tối ưu cho cập nhật, snapshot và restore |

Compose ưu tiên `DIAGRAMIO_FEATURES_*`, tiếp theo là `FEATURE_*`, cuối cùng mặc định `false`. Khi chạy trực tiếp, đặt Spring property tương ứng hoặc biến `FEATURE_*`, rồi khởi động lại JVM hoặc tạo lại container app. Ví dụ bật ETag trong cụm chuẩn:

```powershell
$env:DIAGRAMIO_FEATURES_ETAG = 'true'
docker compose up -d --force-recreate --wait app gateway
```

Gzip ở Nginx tách riêng với gzip ở app. Compose mặc định tắt gzip app, còn Nginx nén JSON từ 2.048 byte trở lên. Tắt cả tám cờ chỉ tắt các chiến thuật đó; migrations, security hardening, Gateway và Async Export vẫn chạy bình thường. [Cấu hình cờ](src/main/resources/application.yml) · [Ma trận benchmark](docs/phase2/report.md)

</details>

## Observability

| Endpoint | Qua Gateway | Ý nghĩa |
| --- | --- | --- |
| `/api/v1/health` | Có | Health nghiệp vụ và kết nối PostgreSQL |
| `/actuator/health` | Có | Trạng thái Actuator tổng hợp |
| `/actuator/health/liveness` | Có | Trạng thái sống của app |
| `/actuator/health/readiness` | Có | App sẵn sàng nhận lưu lượng, kiểm tra DB và Redis có điều kiện |
| `/actuator/prometheus` | `403` | Scrape trực tiếp từng app trong mạng Docker nội bộ |

Gateway trả `403` cho các đường `/actuator/**` ngoài danh sách trên. Health Actuator ẩn details và components. Readiness chỉ ping Redis khi ít nhất một trong ba cờ `read-cache`, `share-token-cache` hoặc `rate-limiting` bật. Prometheus xuất histogram HTTP, JVM/CPU, HikariCP, cache, rate limiter và BCrypt bulkhead. [Nginx](nginx/nginx.conf) · [ADR-0002](docs/adr/0002-actuator-prometheus-observability.md)

## API và Async Export

Các nhóm endpoint dưới `/api/v1` gồm xác thực và tài khoản, sơ đồ, phiên bản, chia sẻ, Export và health. Schema và mã phản hồi nằm trong [snapshot OpenAPI](docs/openapi.yaml) hoặc Swagger UI. [Luồng nghiệp vụ](docs/luong-nghiep-vu.md) ghi chi tiết xác thực, phân quyền, cập nhật, lưu và khôi phục phiên bản.

Access token mặc định hết hạn sau 15 phút. Refresh token hạn 7 ngày và xoay vòng sau mỗi lần dùng. Mật khẩu giới hạn 72 byte UTF-8. App trả `413` khi JSON body vượt trần `3 MiB`; nếu chỉ trường `data` vượt `2 MiB` trong body hợp lệ, API trả `400` ([ADR-0020](docs/adr/0020-http-request-body-limits.md)). `GET /api/v1/diagrams/{id}/versions` nhận cặp tham số tùy chọn `page` và `size` (`page >= 0`, `size` từ 1 đến 100, kèm header `X-Total-Count`).

Luồng Async Export gồm ba bước:
1. `POST /api/v1/diagrams/{id}/exports` với `format` là `JSON`, `SVG` hoặc `PNG` trả `202 Accepted` kèm `Location` của tác vụ.
2. `GET /api/v1/diagrams/{id}/exports/{jobId}` kiểm tra trạng thái.
3. `GET /api/v1/diagrams/{id}/exports/{jobId}/download` tải kết quả khi trạng thái là `COMPLETED`.

Hai endpoint GET kiểm tra quyền `VIEW` trên sơ đồ hiện tại. Nếu snapshot Export được tạo lúc sơ đồ còn riêng tư, API yêu cầu thêm quyền `VIEW_HISTORY`.

Đối chiếu OpenAPI runtime với snapshot và chạy bộ test cục bộ (cần JDK 21 và Docker cho Testcontainers):

```powershell
$runtimeSpec = Join-Path ([IO.Path]::GetTempPath()) ("diagramio-openapi-" + [Guid]::NewGuid() + ".yaml")
curl.exe -fsS -o $runtimeSpec http://localhost:8080/v3/api-docs.yaml
if ($LASTEXITCODE -eq 0) { git diff --no-index -- docs/openapi.yaml $runtimeSpec }
.\mvnw.cmd test
```

## Tài liệu liên quan

- [Báo cáo Before/After Phase 2](docs/phase2/report.md) và [Phụ lục minh chứng](docs/phase2/report-evidence.md)
- [Đặc tả kiến trúc ADD, ASR và QAS Phase 2](docs/phase2/README.md)
- [Final Benchmark #26](docs/phase2/final-benchmark-issue-26.md), [Baseline #6](docs/phase2/baseline-c0.md) và [Hướng dẫn kiểm thử tải S1-S5](loadtest/README.md)
- [Danh mục 23 ADR](docs/adr/README.md) và [ADR-0023 về Async Export](docs/adr/0023-async-diagram-export-queue.md)
- [OpenAPI](docs/openapi.yaml) và [Luồng nghiệp vụ](docs/luong-nghiep-vu.md)
