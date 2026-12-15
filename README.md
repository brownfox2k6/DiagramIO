# DiagramIO

DiagramIO là backend REST API cho ứng dụng vẽ sơ đồ UML và ERD trực tuyến, phát triển trong môn Kiến trúc phần mềm. Phase 2 kế thừa nền tảng nghiệp vụ từ Phase 1 (`Phamminh161005/DiagramIO`) — giữ nguyên các chức năng tài khoản, lưu trữ, lịch sử phiên bản và chia sẻ sơ đồ — đồng thời bổ sung tối ưu truy vấn/đường ghi JSONB, Redis cache, bảo vệ luồng xác thực, Nginx API Gateway đa bản sao và xuất sơ đồ bất đồng bộ. Giao diện canvas và cộng tác thời gian thực nằm ngoài phạm vi.

### Nhóm thực hiện Phase 2

| Thành viên | GitHub | Đóng góp chính |
| --- | --- | --- |
| Nguyễn Trọng Đại | [@brownfox2k6](https://github.com/brownfox2k6) | Bộ tải k6 v2, tối ưu đường ghi PostgreSQL, ETag/Gzip, multi-replica & Nginx API Gateway, Redis auth rate limiting |
| Nguyễn Khắc Tùng | [@TKNwork](https://github.com/TKNwork) | BCrypt Bulkhead, Refresh Token Family, fail-fast secret production, benchmark tổng hợp Kaggle C0–C4 & failover, Async Export worker |
| Hà Hoàng Kim Chi | [@hhkc861](https://github.com/hhkc861) | Giới hạn request body, CORS, giới hạn 72-byte BCrypt, thực nghiệm serialize JSONB, đồng bộ OpenAPI, biểu đồ & báo cáo Phase 2 |

## Chạy nhanh

Cần Docker và Docker Compose. Cần thêm JDK 21 nếu chạy từ IDE hoặc dùng Maven Wrapper. Chạy từ thư mục gốc bằng PowerShell.

```powershell
if (-not (Test-Path .env)) { Copy-Item .env.example .env }
docker compose up -d --build
```

Compose chuẩn định nghĩa **5 service**, chạy **6 container** với hai replica của `app` và một container cho mỗi service `gateway`, `postgres`, `redis` và `export-worker`. Gateway là điểm truy cập từ host. Các container app, PostgreSQL và Redis giao tiếp trên mạng Docker nội bộ, không publish cổng trực tiếp.

| Điểm truy cập | URL mặc định |
| --- | --- |
| API | `http://localhost:8080/api/v1` |
| Swagger UI | `http://localhost:8080/swagger-ui.html` |
| OpenAPI runtime | `http://localhost:8080/v3/api-docs.yaml` |
| Health API | `http://localhost:8080/api/v1/health` |

`APP_PORT` đổi cổng ngoài của Gateway, mặc định `8080`. Nếu đổi cổng trong `.env`, sửa các URL trên tương ứng.

## Kiến trúc Phase 2

DiagramIO dùng **Layered Modular Monolith** với Java 21, Spring Boot, PostgreSQL 15, Redis 7 và Nginx trong Compose. Hướng phụ thuộc mã nguồn là `api → domain ← infrastructure` (được khóa tự động bằng [ArchitectureTest](src/test/java/com/diagramio/ArchitectureTest.java)); `config` lắp ghép các adapter và service.

| Package | Trách nhiệm |
| --- | --- |
| [api](src/main/java/com/diagramio/api/) | Controller, DTO, validation đầu vào và ánh xạ lỗi HTTP |
| [domain](src/main/java/com/diagramio/domain/) | Nghiệp vụ, quy tắc phân quyền và các interface, dùng Java thuần |
| [infrastructure](src/main/java/com/diagramio/infrastructure/) | Adapter PostgreSQL, Redis, JPA và triển khai xác thực |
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

Nginx cân bằng tải tới hai app replica. API đăng ký tác vụ và snapshot Export trong PostgreSQL. Worker chạy JVM riêng với profile `export-worker`, nhận tác vụ và ghi kết quả qua PostgreSQL, không mở HTTP server. Redis dùng chung cho cache và rate limiting khi bật các cờ tương ứng. [ADR-0001](docs/adr/0001-layered-modular-monolith-api-gateway-shared-redis.md) · [ADR-0023](docs/adr/0023-async-diagram-export-queue.md)

- **Phân quyền.** API nhận `Caller` hoặc `@CurrentUser`. Client dùng Bearer JWT hoặc `X-Share-Token` theo endpoint. `DiagramAccess` kiểm tra quyền trên từng sơ đồ. Chỉ chủ sở hữu quản lý link chia sẻ; link `view` cho xem sơ đồ và lịch sử; link `edit` có thêm quyền sửa, lưu và khôi phục phiên bản.
- **Cập nhật đồng thời.** Client gửi `version`. Cập nhật dựa trên phiên bản cũ nhận `409 Conflict` và dữ liệu lưu giữ nguyên.
- **Lịch sử.** Phiên bản đã lưu bất biến. Khi khôi phục, hệ thống lưu snapshot dự phòng rồi áp dụng phiên bản đích trong cùng transaction.

Flyway quản lý [migrations](src/main/resources/db/migration/) và Hibernate kiểm tra schema. Khi đổi schema, thêm migration mới thay vì sửa migration đã áp dụng.

## Cải tiến Phase 2 và Kết quả Before/After

### Từ nút thắt Phase 1 đến quyết định kiến trúc

| Nút thắt Phase 1 | Cải tiến Phase 2 | Lý do chọn / ADR | Tác động thực nghiệm |
| --- | --- | --- | --- |
| Danh sách & tìm kiếm nạp thừa cột `data` JSONB (tới 2 MB), quét toàn bảng (`Seq Scan`) | CQRS-lite projection, B-tree & GIN `pg_trgm` index, metadata nhẹ cho `DiagramAccess` | [ADR-0004](docs/adr/0004-cqrs-lite-diagram-list-projection.md), [ADR-0007](docs/adr/0007-btree-indexes-for-diagram-lists-and-shares.md), [ADR-0008](docs/adr/0008-pg-trgm-gin-index-for-title-search.md) | S2 p95 **3.975,05 → 11,71 ms** (−99,71%), dropped `173 → 0` |
| `PUT`, snapshot và restore chở lặp khối JSONB qua JVM | Conditional `UPDATE` và sao chép JSONB trực tiếp trong PostgreSQL | [ADR-0016](docs/adr/0016-postgresql-write-path-optimization.md) | S1 RPS **51,02 → 78,14** (+53,16%), p95 **189,09 → 122,88 ms** (−35,02%) |
| Đọc lặp sơ đồ nóng & kiểm tra `X-Share-Token` luôn chạm PostgreSQL, gửi lại toàn bộ JSON | Redis Cache-Aside (xóa sau commit), `ETag`/`304`, Gzip theo ngưỡng | [ADR-0010](docs/adr/0010-redis-cache-aside-and-after-commit-eviction.md), [ADR-0011](docs/adr/0011-redis-share-token-cache-and-immediate-revocation.md), [ADR-0012](docs/adr/0012-http-etag-conditional-requests.md), [ADR-0013](docs/adr/0013-http-gzip-compression.md) | S3 cache hit **99,00%**, SQL `3.003 → 33`, p95 **49,80 → 32,15 ms** (−35,45%) |
| Auth flood làm BCrypt chiếm hết 4 vCPU, kéo chậm toàn bộ API sơ đồ | Redis Rate Limiting `/auth/*` + BCrypt Bulkhead + Token Family replay detection + chặn body/72-byte | [ADR-0017](docs/adr/0017-redis-distributed-auth-rate-limiting.md), [ADR-0018](docs/adr/0018-bcrypt-bulkhead-load-shedding.md), [ADR-0019](docs/adr/0019-refresh-token-family-revocation.md), [ADR-0020](docs/adr/0020-http-request-body-limits.md) | S4 p95 đọc hợp lệ **5.681,45 → 32,94 ms** (−99,42%), chặn `1.021/1.080` flood bằng `429` |
| Single-instance dễ thành điểm lỗi đơn, lộ cổng dữ liệu | Nginx API Gateway (Routing, Offloading, Gatekeeper) + 2 replica stateless + Graceful Shutdown | [ADR-0015](docs/adr/0015-nginx-api-gateway-routing-offloading-gatekeeper.md) | Failover dừng 1 JVM phục vụ **1.500/1.500** request `200`/`304`, `0` dropped iterations |
| Tác vụ xuất sơ đồ nặng cạnh tranh luồng HTTP | Hàng đợi PostgreSQL (`FOR UPDATE SKIP LOCKED`) + Export worker JVM riêng (`202 Accepted`) | [ADR-0023](docs/adr/0023-async-diagram-export-queue.md) | S5 hoàn tất **39/39** tác vụ xuất; p95 đọc/sửa giữ ổn định (`< +20%`) |

### Số liệu Before/After trên Kaggle CPU (4 vCPU, 31 GiB RAM)

Ma trận đo Ablation **C0 → C1 → C2 → C3 → C4** chạy trên cùng cấu hình Kaggle 4 vCPU (benchmark `#26`, commit `63c436a`, phiên `20261212T093045Z`, C0 là đối chứng tái dựng trong cùng phiên đo). Phép đo Async Export S5 (`#28`) chạy trên cùng cấu hình Kaggle CPU với workload riêng.

| Kịch bản | Cặp đối chứng | Trước (C0) | Sau | Thay đổi |
| --- | --- | --- | --- | --- |
| **S1** — Ghi, snapshot và khôi phục | C0 → C1 | 51,02 RPS · p95 189,09 ms | 78,14 RPS · p95 122,88 ms | RPS **+53,16%**, p95 **−35,02%** |
| **S2** — Danh sách, tìm kiếm, lịch sử | C0 → C1 | p95 3.975,05 ms · 173 dropped | p95 11,71 ms · 0 dropped | p95 **−99,71%**, hết bỏ vòng |
| **S3** — Đọc tập sơ đồ nóng | C0 → C2 | p95 49,80 ms · 3.003 SQL | p95 32,15 ms · 33 SQL · 99% hit | p95 **−35,45%**, SQL **−98,90%** |
| **S4** — Đọc hợp lệ dưới auth flood | C0 → C3 | p95 5.681,45 ms · 380 dropped | p95 32,94 ms · 1.021/1.080 `429` | p95 đọc hợp lệ **−99,42%** |

![S2 — RPS và p95 HTTP theo bảy cấu hình; p95 dùng trục log](docs/phase2/report-assets/s2-before-after.png)

![S4 — RPS và p95 HTTP tổng thể theo bảy cấu hình; p95 dùng trục log](docs/phase2/report-assets/s4-before-after.png)

> **Lưu ý đánh đổi & giới hạn:** S3 giảm 35,45% p95 (chưa chạm ngưỡng mục tiêu 50% do nút thắt chuyển sang CPU serialize/mạng loopback trên cùng host 4 vCPU); chuyển gzip ra Nginx Gateway tiết kiệm 96,45% byte truyền tải nhưng làm tăng độ trễ biên; chạy 2 replica trên cùng một host 4 vCPU phục vụ mục tiêu **Availability (failover)** thay vì nhân bội RPS. Xem đầy đủ bảng Ablation, đối chiếu 8 QAS và phân tích trade-offs tại [Báo cáo Phase 2](docs/phase2/report.md).

### Đối chiếu nhanh yêu cầu Phase 2 (`2026.md`)

| Yêu cầu đề bài | Minh chứng trong repo |
| --- | --- |
| Đề xuất kiến trúc từ đánh giá hệ thống / đặc tả bài toán | [Đặc tả ADD, 6 ASR & 8 QAS](docs/phase2/README.md) · [23 ADR](docs/adr/README.md) |
| Đánh giá Trước / Sau và chỉ rõ lý do từng cải tiến | [Báo cáo Before/After](docs/phase2/report.md) · [Phụ lục minh chứng](docs/phase2/report-evidence.md) |
| Đánh giá trên duy nhất một cấu hình phần cứng (Kaggle CPU) | [Final Benchmark #26 (Kaggle 4 vCPU)](docs/phase2/final-benchmark-issue-26.md) · [Hướng dẫn tái lập](loadtest/README.md) |
| Triển khai kiến trúc phù hợp bài toán, giữ sạch ranh giới & Docker | `api → domain ← infrastructure` ([ArchUnit](src/test/java/com/diagramio/ArchitectureTest.java)) · [Docker Compose](docker-compose.yml) · 964/964 tests pass |

## Triển khai

### Development từ IDE hoặc Maven Wrapper

```powershell
docker compose -f docker-compose.yml -f docker-compose.dev.yml up -d postgres redis
.\mvnw.cmd spring-boot:run
```

Có thể chạy `DiagramioApplication` từ IDE. Dev override publish cổng PostgreSQL và Redis cho app trên host. Kiểm tra `SPRING_DATASOURCE_URL` trỏ tới `localhost` và đúng `POSTGRES_PORT`, đồng thời đặt `REDIS_HOST=localhost` và `REDIS_PORT` đúng với cổng publish. App đọc cấu hình local từ môi trường hoặc `.env`. API chạy trực tiếp mặc định ở cổng `8080`, vì vậy cần chọn cổng khác nếu Gateway cũng đang dùng cổng đó. Cách chạy này chưa khởi động worker. [Dev override](docker-compose.dev.yml)

### Production

Khai báo `POSTGRES_USER`, `POSTGRES_PASSWORD` và `JWT_SECRET` trong file riêng `.env.prod.local` được Git bỏ qua, hoặc cấp chúng qua môi trường triển khai và bỏ đối số `--env-file` nếu không dùng file.

```powershell
docker compose --env-file .env.prod.local -f docker-compose.yml -f docker-compose.prod.yml config --quiet
docker compose --env-file .env.prod.local -f docker-compose.yml -f docker-compose.prod.yml up -d --build
```

Compose prod override bật profile `prod` cho API. Khi khởi động với profile này, API từ chối JWT secret thiếu, rỗng, trùng một trong hai giá trị mẫu hoặc ngắn hơn 32 byte UTF-8. Tên đăng nhập và mật khẩu DB phải có giá trị. Mật khẩu DB mẫu bị từ chối. Nếu ghi đè thông tin đăng nhập ở Hikari, các trường được khai báo cũng chịu kiểm tra tương ứng. Dùng khóa JWT ngẫu nhiên và mật khẩu DB riêng cho môi trường triển khai. Với DB mới, đổi mật khẩu tài khoản mẫu do Flyway V2 tạo trước khi mở truy cập. Worker giữ profile `export-worker` và nhận cấu hình DB từ Compose. [Prod override](docker-compose.prod.yml) · [ADR-0021](docs/adr/0021-production-profiles-and-secret-validation.md)

### Chạy riêng Export worker

Compose chuẩn đã bao gồm worker. Lệnh sau khởi động worker cùng các phụ thuộc mà Compose khai báo.

```powershell
docker compose up -d --build export-worker
```

Nếu cụm dùng override hoặc file môi trường riêng, giữ cùng các đối số `-f` và `--env-file`. Worker phụ thuộc PostgreSQL healthy, không có HTTP healthcheck riêng. Gateway healthy chỉ xác nhận đường HTTP của API. Để kiểm tra worker, tạo một tác vụ Export và theo dõi trạng thái tới `COMPLETED`. [Compose chuẩn](docker-compose.yml) · [Profile worker](src/main/resources/application-export-worker.yml)

### Biến môi trường thường dùng

<details>
<summary>Xem bảng biến môi trường (Gateway, PostgreSQL, Redis, Pool/JVM, Rate Limit, Bulkhead)</summary>

| Biến | Mặc định và phạm vi |
| --- | --- |
| `APP_PORT` | `8080`, cổng host của Gateway |
| `POSTGRES_DB`, `POSTGRES_PORT` | DB `diagram_app`. Dev override publish PostgreSQL ở cổng host `5432` |
| `POSTGRES_USER`, `POSTGRES_PASSWORD`, `JWT_SECRET` | Có giá trị mẫu cho local. Cả ba bắt buộc khi dùng Compose prod |
| `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME`, `SPRING_DATASOURCE_PASSWORD` | Khi chạy trực tiếp, JDBC mặc định `jdbc:postgresql://localhost:5432/diagram_app`. Compose cấp URL nội bộ `postgres:5432` và thông tin đăng nhập cho app/worker |
| `REDIS_HOST`, `REDIS_PORT`, `REDIS_TIMEOUT`, `REDIS_MAXMEMORY` | App trực tiếp dùng `localhost:6379` mặc định. App trong Compose dùng `redis:6379`. Dev override dùng `REDIS_PORT` cho cổng host. Timeout kết nối và lệnh mặc định `150ms`, giới hạn Redis Compose `128mb` |
| `SHUTDOWN_TIMEOUT`, `HIKARI_MAX_POOL_SIZE`, `HIKARI_MIN_IDLE`, `JAVA_OPTS` | App có timeout theo pha shutdown `30s`, Compose cho container app `35s` trước khi buộc dừng. Pool app mặc định tối đa 15 kết nối và tối thiểu 5 kết nối nhàn rỗi mỗi replica. Worker Compose đặt 2/0 và có cờ JVM riêng |
| `CORS_ALLOWED_ORIGINS` | Danh sách origin phân cách bằng dấu phẩy, mặc định `http://localhost:3000,http://localhost:5173`. Khai báo origin thực tế khi triển khai. Cấu hình có wildcard bị từ chối |
| `DIAGRAMIO_MAX_REQUEST_BODY_BYTES` | `3145728` byte (3 MiB), trần HTTP body của app. Nginx có trần riêng `3m`. Trường `data` của sơ đồ có trần riêng 2 MiB UTF-8 |
| `DIAGRAMIO_CACHE_DIAGRAM_TTL_SECONDS`, `DIAGRAMIO_CACHE_SHARE_TOKEN_TTL_SECONDS` | Mỗi TTL mặc định 300 giây |
| `RATE_LIMIT_AUTH_CAPACITY`, `RATE_LIMIT_WINDOW_SECONDS` | 20 yêu cầu trong cửa sổ 60 giây theo IP và endpoint xác thực khi bật rate limiting |
| `BCRYPT_MAX_CONCURRENT`, `BCRYPT_MAX_WAIT_MS` | 3 phép BCrypt đồng thời mỗi replica, chờ tối đa 200 ms khi bật bulkhead |
| `GZIP_MIN_RESPONSE_SIZE` | `2048B`, ngưỡng nén phản hồi của app khi bật gzip |

Xem chi tiết trong [mẫu môi trường](.env.example), [application.yml](src/main/resources/application.yml) và [cấu hình Nginx](nginx/nginx.conf).

</details>

## Feature Flags

Hệ thống cung cấp 8 cờ tính năng để bật/tắt độc lập từng chiến thuật phục vụ đo Ablation (`C0 → C4`) trên cùng một bản build.

<details>
<summary>Xem danh sách 8 Feature Flags và cách bật qua Docker Compose</summary>

| Spring property | Biến ưu tiên | Biến tương thích | Mặc định | Tác dụng khi bật |
| --- | --- | --- | --- | --- |
| `diagramio.features.list-projection` | `DIAGRAMIO_FEATURES_LIST_PROJECTION` | `FEATURE_LIST_PROJECTION` | `false` | Dùng projection để chỉ đọc các cột cần cho danh sách |
| `diagramio.features.read-cache` | `DIAGRAMIO_FEATURES_READ_CACHE` | `FEATURE_READ_CACHE` | `false` | Cache sơ đồ trong Redis |
| `diagramio.features.share-token-cache` | `DIAGRAMIO_FEATURES_SHARE_TOKEN_CACHE` | `FEATURE_SHARE_TOKEN_CACHE` | `false` | Cache kết quả tra token chia sẻ trong Redis |
| `diagramio.features.etag` | `DIAGRAMIO_FEATURES_ETAG` | `FEATURE_ETAG` | `false` | Dùng ETag và hỗ trợ `304` trên đường đọc có conditional GET |
| `diagramio.features.gzip` | `DIAGRAMIO_FEATURES_GZIP` | `FEATURE_GZIP` | `false` | Nén phản hồi tại app |
| `diagramio.features.rate-limiting` | `DIAGRAMIO_FEATURES_RATE_LIMITING` | `FEATURE_RATE_LIMITING` | `false` | Giới hạn tần suất xác thực bằng Redis |
| `diagramio.features.bcrypt-bulkhead` | `DIAGRAMIO_FEATURES_BCRYPT_BULKHEAD` | `FEATURE_BCRYPT_BULKHEAD` | `false` | Giới hạn số phép BCrypt chạy đồng thời trên mỗi replica |
| `diagramio.features.write-optimization` | `DIAGRAMIO_FEATURES_WRITE_OPTIMIZATION` | `FEATURE_WRITE_OPTIMIZATION` | `false` | Bật đường ghi PostgreSQL tối ưu cho cập nhật, snapshot và restore |

Compose chọn `DIAGRAMIO_FEATURES_*` nếu có giá trị, rồi đến `FEATURE_*`, cuối cùng là `false`. Khi chạy trực tiếp, có thể đặt Spring property tương ứng hoặc dùng biến `FEATURE_*` mà YAML đọc. Đặt `true` hoặc `false` trong môi trường rồi khởi động lại JVM hoặc tạo lại container app. Ví dụ sau bật ETag cho app trong cụm chuẩn.

```powershell
$env:DIAGRAMIO_FEATURES_ETAG = 'true'
docker compose up -d --force-recreate --wait app gateway
```

Gzip tại Nginx độc lập với gzip app. Compose mặc định tắt cờ gzip app, còn Nginx bật gzip cho JSON với ngưỡng 2.048 byte. Tắt cả tám cờ chỉ vô hiệu hóa các chiến thuật tương ứng; migrations, security hardening, Gateway và Async Export vẫn thuộc bản hiện tại. [Cấu hình cờ](src/main/resources/application.yml) · [Ma trận benchmark](docs/phase2/report.md)

</details>

## Observability

| Endpoint | Qua Gateway | Ý nghĩa |
| --- | --- | --- |
| `/api/v1/health` | Có | Health nghiệp vụ và kết nối PostgreSQL |
| `/actuator/health` | Có | Trạng thái Actuator tổng hợp |
| `/actuator/health/liveness` | Có | Trạng thái sống của app |
| `/actuator/health/readiness` | Có | App sẵn sàng nhận lưu lượng, gồm kiểm tra DB và Redis có điều kiện |
| `/actuator/prometheus` | `403` | Scrape trực tiếp từng app qua mạng Docker nội bộ |

Gateway trả `403` cho các đường `/actuator/**` ngoài danh sách được phép; health Actuator ẩn details và components. Readiness chỉ ping Redis khi ít nhất một trong ba cờ `read-cache`, `share-token-cache` hoặc `rate-limiting` đang bật. Prometheus xuất histogram HTTP, JVM/CPU, HikariCP, cache, rate limiter và BCrypt bulkhead. [Nginx](nginx/nginx.conf) · [ADR-0002](docs/adr/0002-actuator-prometheus-observability.md)

## API và Async Export

Các nhóm endpoint dưới `/api/v1` gồm xác thực và tài khoản, sơ đồ, phiên bản, chia sẻ, Export và health. Xem [snapshot OpenAPI](docs/openapi.yaml) hoặc Swagger UI để tra schema và mã phản hồi; [Luồng nghiệp vụ](docs/luong-nghiep-vu.md) mô tả xác thực, phân quyền, cập nhật, lưu và khôi phục phiên bản.

Access token mặc định có hạn 15 phút; refresh token có hạn 7 ngày và xoay vòng sau mỗi lần dùng. Mật khẩu giới hạn 72 byte UTF-8. App trả `413` khi JSON body vượt trần HTTP `3 MiB`; nếu chỉ trường `data` vượt `2 MiB` trong body hợp lệ, API trả `400` ([ADR-0020](docs/adr/0020-http-request-body-limits.md)). `GET /api/v1/diagrams/{id}/versions` hỗ trợ tùy chọn `page`/`size` theo cặp (`page >= 0`, `size` từ 1 đến 100, kèm `X-Total-Count`).

Luồng Async Export:
1. `POST /api/v1/diagrams/{id}/exports` với `format` là `JSON`, `SVG` hoặc `PNG` → trả `202 Accepted` và `Location` của tác vụ.
2. `GET /api/v1/diagrams/{id}/exports/{jobId}` để kiểm tra trạng thái.
3. `GET /api/v1/diagrams/{id}/exports/{jobId}/download` để tải kết quả khi tác vụ `COMPLETED`.

API kiểm tra `VIEW` trên sơ đồ hiện tại khi đọc trạng thái và tải kết quả (và thêm `VIEW_HISTORY` nếu snapshot Export được tạo lúc sơ đồ còn riêng tư).

Để đối chiếu OpenAPI runtime với snapshot và chạy bộ test cục bộ (cần JDK 21 và Docker cho Testcontainers):

```powershell
$runtimeSpec = Join-Path ([IO.Path]::GetTempPath()) ("diagramio-openapi-" + [Guid]::NewGuid() + ".yaml")
curl.exe -fsS -o $runtimeSpec http://localhost:8080/v3/api-docs.yaml
if ($LASTEXITCODE -eq 0) { git diff --no-index -- docs/openapi.yaml $runtimeSpec }
.\mvnw.cmd test
```

## Tài liệu liên quan

- [Báo cáo Before/After Phase 2](docs/phase2/report.md) và [Phụ lục minh chứng](docs/phase2/report-evidence.md)
- [Đặc tả kiến trúc ADD, ASR & QAS Phase 2](docs/phase2/README.md)
- [Final Benchmark #26](docs/phase2/final-benchmark-issue-26.md), [Baseline #6](docs/phase2/baseline-c0.md) và [Hướng dẫn kiểm thử tải S1–S5](loadtest/README.md)
- [Danh mục 23 ADR](docs/adr/README.md) và [ADR-0023 về Async Export](docs/adr/0023-async-diagram-export-queue.md)
- [OpenAPI](docs/openapi.yaml) và [Luồng nghiệp vụ](docs/luong-nghiep-vu.md)
