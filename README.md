# DiagramIO

DiagramIO là backend REST API cho ứng dụng vẽ sơ đồ UML và ERD trực tuyến, được phát triển trong môn Kiến trúc phần mềm. Phase 2 giữ các chức năng tài khoản, lưu trữ, lịch sử phiên bản và chia sẻ sơ đồ, đồng thời bổ sung tối ưu truy vấn, cache, bảo vệ luồng xác thực, Nginx Gateway và xuất sơ đồ bất đồng bộ. Giao diện canvas và cộng tác thời gian thực nằm ngoài phạm vi.

| Thành viên | Phụ trách |
| --- | --- |
| Hoàng Gia Bảo | Quản lý sơ đồ |
| Phạm Minh | Khung dự án, xác thực người dùng |
| Chí Long | Lịch sử phiên bản |
| Hưng Hoàng | Chia sẻ và phân quyền |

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

DiagramIO dùng **Layered Modular Monolith** với Java 21, Spring Boot, PostgreSQL 15, Redis 7 và Nginx trong Compose. Hướng phụ thuộc mã nguồn là `api → domain ← infrastructure`. `config` lắp ghép các adapter và service.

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

Nginx cân bằng tải tới hai app replica. API đăng ký tác vụ và snapshot Export trong PostgreSQL. Worker chạy JVM riêng với profile `export-worker`, nhận tác vụ và ghi kết quả qua PostgreSQL. Worker không mở HTTP server. Redis dùng chung cho cache và rate limiting khi bật các cờ tương ứng. [ADR-0001](docs/adr/0001-layered-modular-monolith-api-gateway-shared-redis.md) · [ADR-0023](docs/adr/0023-async-diagram-export-queue.md)

- **Phân quyền.** API nhận `Caller` hoặc `@CurrentUser`. Client dùng Bearer JWT hoặc `X-Share-Token` theo endpoint. `DiagramAccess` kiểm tra quyền trên từng sơ đồ. Chỉ chủ sở hữu quản lý link chia sẻ. Link `view` cho xem sơ đồ và lịch sử. Link `edit` có thêm quyền sửa, lưu và khôi phục phiên bản.
- **Cập nhật đồng thời.** Client gửi `version`. Cập nhật dựa trên phiên bản cũ nhận `409 Conflict` và dữ liệu lưu giữ nguyên.
- **Lịch sử.** Phiên bản đã lưu bất biến. Khi khôi phục, hệ thống lưu snapshot dự phòng rồi áp dụng phiên bản đích trong cùng transaction.

Flyway quản lý [migrations](src/main/resources/db/migration/) và Hibernate kiểm tra schema. Khi đổi schema, thêm migration mới thay vì sửa migration đã áp dụng.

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

## Feature Flags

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

Khi tạo lại Gateway, Nginx phân giải lại địa chỉ upstream lúc khởi động. Nếu cụm dùng override hoặc file môi trường riêng, giữ cùng các đối số `-f` và `--env-file`. Việc tạo lại container có thể làm gián đoạn truy cập.

Gzip tại Nginx độc lập với gzip app. Compose mặc định tắt cờ gzip app, còn Nginx bật gzip cho JSON với ngưỡng 2.048 byte. Tắt cả tám cờ chỉ vô hiệu hóa các chiến thuật tương ứng. Migrations, security hardening, Gateway và Async Export vẫn thuộc bản hiện tại. C0 của benchmark còn có cấu hình hạ tầng và bộ chỉ mục riêng. [Cấu hình cờ](src/main/resources/application.yml) · [Ma trận benchmark](docs/phase2/report.md)

## Observability

| Endpoint | Qua Gateway | Ý nghĩa |
| --- | --- | --- |
| `/api/v1/health` | Có | Health nghiệp vụ và kết nối PostgreSQL |
| `/actuator/health` | Có | Trạng thái Actuator tổng hợp |
| `/actuator/health/liveness` | Có | Trạng thái sống của app |
| `/actuator/health/readiness` | Có | App sẵn sàng nhận lưu lượng, gồm kiểm tra DB và Redis có điều kiện |
| `/actuator/prometheus` | `403` | Scrape trực tiếp từng app qua mạng Docker nội bộ |

Gateway cũng trả `403` cho các đường `/actuator/**` ngoài danh sách được phép. Health Actuator ẩn details và components. Readiness chỉ ping Redis khi ít nhất một trong ba cờ `read-cache`, `share-token-cache` hoặc `rate-limiting` đang bật. Compose vẫn chờ Redis healthy khi khởi động app.

Prometheus cung cấp histogram và percentile thời gian HTTP, metric JVM/CPU, pool HikariCP, cache, rate limiter và BCrypt bulkhead. Một số chuỗi chỉ xuất hiện khi tính năng được bật hoặc phát sinh sự kiện. Chuỗi chưa xuất hiện khác với chuỗi có giá trị `0`. [Nginx](nginx/nginx.conf) · [Actuator và Prometheus](docs/adr/0002-actuator-prometheus-observability.md)

## API và Async Export

Các nhóm endpoint dưới `/api/v1` gồm xác thực và tài khoản, sơ đồ, phiên bản, chia sẻ, Export và health. Xem [snapshot OpenAPI](docs/openapi.yaml) để tra schema và mã phản hồi, hoặc dùng Swagger UI để gọi thử. [Luồng nghiệp vụ](docs/luong-nghiep-vu.md) mô tả xác thực, phân quyền, cập nhật, lưu và khôi phục phiên bản.

Access token mặc định có hạn 15 phút. Refresh token mặc định có hạn 7 ngày và xoay vòng sau mỗi lần dùng. Mật khẩu khi đăng ký, đăng nhập và đổi mật khẩu có giới hạn 72 byte UTF-8. App trả `413` khi JSON body vượt trần HTTP đã cấu hình. Nếu chỉ trường `data` vượt 2 MiB trong một body vẫn nằm trong trần HTTP của app, API trả `400`. [Giới hạn request body](docs/adr/0020-http-request-body-limits.md)

`GET /api/v1/diagrams/{id}/versions` nhận `page` và `size` theo cặp. Bỏ cả hai để lấy toàn bộ lịch sử. Khi phân trang, `page` bắt đầu từ 0, `size` từ 1 đến 100 và phản hồi có `X-Total-Count`.

1. `POST /api/v1/diagrams/{id}/exports` với `format` là `JSON`, `SVG` hoặc `PNG`. API trả `202 Accepted` và `Location` của tác vụ.
2. `GET /api/v1/diagrams/{id}/exports/{jobId}` để kiểm tra trạng thái.
3. `GET /api/v1/diagrams/{id}/exports/{jobId}/download` để tải kết quả khi tác vụ `COMPLETED`.

API kiểm tra `VIEW` trên sơ đồ hiện tại khi đọc trạng thái và tải kết quả. Nếu sơ đồ hiện công khai nhưng snapshot Export được tạo lúc sơ đồ còn riêng tư, hai GET yêu cầu thêm `VIEW_HISTORY`. Bearer JWT, share token và người gọi anonymous đều chịu kiểm tra quyền tương ứng.

Sau khi đổi tài liệu API, xuất YAML runtime ra file tạm và đối chiếu trước khi đồng bộ snapshot. Đổi cổng nếu cụm đang chạy với `APP_PORT` khác.

```powershell
$runtimeSpec = Join-Path ([IO.Path]::GetTempPath()) ("diagramio-openapi-" + [Guid]::NewGuid() + ".yaml")
curl.exe -fsS -o $runtimeSpec http://localhost:8080/v3/api-docs.yaml
if ($LASTEXITCODE -eq 0) { git diff --no-index -- docs/openapi.yaml $runtimeSpec }
```

Exit code `0` của diff nghĩa là hai nội dung giống nhau và `1` nghĩa là có khác biệt. Rà soát thay đổi hợp đồng trước khi cập nhật `docs/openapi.yaml`. Để chạy bộ test cục bộ, dùng `.\mvnw.cmd test` với JDK 21 và Docker khả dụng cho các bài dùng Testcontainers.

## Kết quả Before/After

Benchmark #26 dùng commit `63c436a`, phiên `20261212T093045Z` trên Kaggle 4 vCPU và 31 GiB RAM. Các tiến trình chia sẻ cùng host. Mỗi cặp cấu hình–kịch bản có một lượt chính. C0 là đối chứng dựng lại trong chính phiên #26.

| Kịch bản | So sánh | Kết quả |
| --- | --- | --- |
| S1 — Ghi và khôi phục | C0 → C1 | RPS 51,02 → 78,14, p95 189,09 → 122,88 ms |
| S2 — Danh sách và tìm kiếm | C0 → C1 | p95 3.975,05 → 11,71 ms, dropped iterations 173 → 0 |
| S3 — Đọc tập sơ đồ nóng | C0 → C2 | p95 49,80 → 32,15 ms, giảm 35,45% |
| S4 — Đọc khi có auth flood | C0 → C3 | p95 luồng đọc hợp lệ 5.681,45 → 32,94 ms, 1.021/1.080 request flood nhận `429` |

C1, C2 và C3 là các cấu hình khác nhau. Mỗi so sánh có thể thay đổi nhiều chiến thuật cùng lúc và phản ánh mức tải đã thử. Để xác định công suất tối đa cần đo ở các mức tải khác. Kết quả thuộc commit `63c436a`. Phép đo Async Export #28 có workload riêng, và chưa có phép chạy lại đầy đủ S1–S4 trên HEAD `e012f84` dùng để lập báo cáo.

Các cải tiến giảm độ trễ rõ rệt trong những kịch bản đã đo. S3 chưa đạt mục tiêu giảm p95 ít nhất 50%, một số phép đo vượt ngưỡng Gateway overhead, và hai replica trên cùng host chưa đủ để kết luận về scale-out sang nhiều máy. Xem [báo cáo Before/After](docs/phase2/report.md) để biết điều kiện đo và đối chiếu tám QAS.

[Baseline k6 #6](docs/phase2/baseline-c0.md) tại `9b92baa` và mốc Locust Phase 1 tại `ca41f27` trong [ADR-0003](docs/adr/0003-k6-load-testing-v2-and-sql-baseline.md) là các mốc lịch sử. Tỷ lệ cải thiện trong bảng dùng đối chứng cùng phiên #26.

## Tài liệu liên quan

- [OpenAPI](docs/openapi.yaml) và [luồng nghiệp vụ](docs/luong-nghiep-vu.md)
- [Đặc tả kiến trúc và QAS Phase 2](docs/phase2/README.md)
- [Báo cáo Before/After](docs/phase2/report.md), [baseline #6](docs/phase2/baseline-c0.md) và [final benchmark #26](docs/phase2/final-benchmark-issue-26.md)
- [Danh mục ADR](docs/adr/README.md) và [ADR-0023 về Async Export](docs/adr/0023-async-diagram-export-queue.md)
- [Hướng dẫn kiểm thử tải, gồm S5 cho Async Export](loadtest/README.md)
