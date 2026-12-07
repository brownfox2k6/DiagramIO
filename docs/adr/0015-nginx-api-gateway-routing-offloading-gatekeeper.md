# ADR-0015: Triển khai API Gateway Nginx (Routing, Offloading, Gatekeeper) & Failover

- **Trạng thái:** Proposed
- **Ngày:** 2026-12-07
- **Người đề xuất / Track:** Track 2 — HTTP & Gateway
- **QAS / ASR liên quan:** `QAS-AVAIL-01`, `QAS-SCALE-01`, `ASR-05`
- **Ticket liên quan:** [#18](https://github.com/brownfox2k6/DiagramIO/issues/18)

---

## 1. Bối cảnh & Vấn đề (Context & Problem Statement)

Ở Baseline Phase 1, client gọi thẳng vào một container `app` duy nhất; đồng thời `postgres` (`5432`) và `redis` (`6379`) mở trực tiếp cổng ra host ngoài. Nếu container `app` duy nhất gặp sự cố hoặc đang khởi động lại, toàn bộ dịch vụ mất khả năng truy cập (Single Point of Failure).

Khi chạy cụm `Nginx + >= 2 app replicas` trên cùng một máy 4 vCPU (Kaggle / local Docker), tổng CPU vật lý không tăng lên; do đó mục tiêu kiến trúc của Gateway không phải "nhân đôi thông lượng thô", mà là:
1. **Availability & Active Redundancy Failover:** Khi một bản `app` dừng đột ngột, lưu lượng tự động chuyển sang bản còn sống trong `<= 5 s` mà không sập toàn cục.
2. **Gateway Offloading:** Dồn nén Gzip và xử lý keepalive tại biên Nginx, tắt Gzip ở tầng JVM (`FEATURE_GZIP=false`) khi chạy sau Gateway để tránh nén trùng, đồng thời truyền đầy đủ `X-Forwarded-*` (gồm cả cổng ngoài cho `shareUrl`).
3. **Gatekeeper:** Cô lập PostgreSQL, Redis và các bản sao `app` vào mạng Docker nội bộ, không phơi bày cổng ra host ngoài; chặn body vượt ngưỡng (`3m`) và chặn truy cập công khai vào `/actuator/prometheus`.

## 2. Bằng chứng & QAS / ASR liên quan (Evidence & Related QAS / ASR)

- **QAS-AVAIL-01 / ASR-05:** Tự động phát hiện bản sao lỗi và chuyển mạch trong `<= 5 s` với `0` gián đoạn toàn cục nhờ Active Redundancy và Redis/PostgreSQL dùng chung.
- **QAS-SCALE-01:** `0` cổng PostgreSQL/Redis/app mở ra host ở cấu hình cụm chuẩn; `shareUrl` giữ đúng địa chỉ ngoài của Gateway; giữ mức tăng độ trễ biên trung thực (`~1–5 ms` trên localhost) để bóc tách rõ ràng ở đợt benchmark `#26`.
- **Thực chứng kiểm thử thực tế:**
  - **262/262 tests** của toàn bộ 7 bộ E2E Phase 1 (`AuthE2eTest`, `UserE2eTest`, `DiagramE2eTest`, `ShareE2eTest`, `VersionE2eTest`, `HealthE2eTest`, `CrossCuttingE2eTest`) chạy xanh `100%` khi trỏ trực tiếp qua cổng Nginx API Gateway (`-De2e.baseUrl=http://localhost:18080`, 2 bản `app` + `FEATURE_READ_CACHE=true`, `FEATURE_SHARE_TOKEN_CACHE=true`, `FEATURE_ETAG=true`, `FEATURE_GZIP=false`).
  - `scripts/verify-gateway-failover.sh`:
    - `postgres`, `redis`, và 2 bản `app` không mở cổng host (`5432/tcp`, `6379/tcp`, `8080/tcp` nội bộ); chỉ `gateway` mở `18080->80`.
    - `/actuator/prometheus` trả `403`, `/actuator/health/readiness` trả `200`, body `> 3m` trả `413` ngay tại Nginx.
    - Phản hồi JSON `> 2048B` trả `Content-Encoding: gzip` từ Nginx; `shareUrl` trả về `http://localhost:18080/api/v1/shares/<token>` và truy cập `200 OK`.
    - Khi thực hiện `docker kill` 1 container `app`, Nginx chuyển tải sang bản còn lại và phục hồi `200 OK` cho cả `/diagrams/{id}` và `shareUrl` sau **`2304 ms`** (`<= 5000 ms`).

## 3. Phương án được chọn (Decision Outcome / Chosen Option)

Triển khai `nginx:1.27-alpine` (`nginx/nginx.conf`) làm API Gateway trước 2 bản sao stateless `app` (`deploy.replicas: 2`) trong `docker-compose.yml`:

1. **Gateway Routing (`upstream diagramio_backend`):**
   - Dùng Docker embedded DNS `resolver 127.0.0.11 valid=5s ipv6=off` cùng `zone diagramio_backend 64k`, `least_conn`, `server app:8080 resolve max_fails=2 fail_timeout=5s`, và `keepalive 32`.
   - Cấu hình `proxy_next_upstream error timeout http_502 http_503` (`proxy_next_upstream_tries 2`, `proxy_next_upstream_timeout 5s`). **Không** bật `non_idempotent` để đảm bảo các thao tác ghi (`POST`/`PUT`/`PATCH`) không bị retry mù sau khi đã gửi body; với `GET`/`HEAD` hoặc lỗi kết nối trước khi gửi dữ liệu, Nginx tự chuyển sang bản còn sống trong `<= 5 s`.
2. **Gateway Offloading:**
   - Bật `gzip on; gzip_vary on; gzip_proxied any; gzip_comp_level 5; gzip_min_length 2048; gzip_types application/json application/problem+json;` tại Nginx và giữ mặc định `FEATURE_GZIP=false` ở các container `app`.
   - Truyền đủ `Host $http_host`, `X-Real-IP`, `X-Forwarded-For`, `X-Forwarded-Proto $scheme`, `X-Forwarded-Host $http_host`, `X-Forwarded-Port $forwarded_port` (tách cổng thực từ `$http_host` bằng `map`) để phối hợp với `server.forward-headers-strategy: framework` sinh `shareUrl` và `Location` chính xác.
3. **Gatekeeper:**
   - `docker-compose.yml` chuẩn bỏ `ports:` khỏi `postgres`, `redis`, `app` (chỉ giữ `expose`), chỉ `gateway` mở `${APP_PORT:-8080}:80`. Các cổng DB/Redis cho phát triển IDE được tách riêng sang `docker-compose.dev.yml`.
   - Nginx đặt `server_tokens off`, `client_max_body_size 3m` (vẫn cho phép payload kiểm thử `> 2 MB` tới lớp validation `400` của Spring Boot), cho phép exact match `/actuator/health`, `/actuator/health/liveness`, `/actuator/health/readiness`, và trả `403` cho `/actuator/prometheus` cùng các `/actuator/*` khác.

## 4. Các phương án đã cân nhắc nhưng loại (Considered & Rejected Alternatives)

### Phương án A: Dùng Spring Cloud Gateway (Java) thay cho Nginx
- **Mô tả ngắn:** Viết một microservice Java Spring Cloud Gateway làm điểm vào trước các bản `app`.
- **Lý do loại:** Một JVM Gateway riêng chiếm thêm ~300–512 MB RAM và tải GC đáng kể trên máy 4 vCPU Kaggle, trong khi Nginx C event-loop chỉ tốn vài chục MB RAM, hỗ trợ `gzip`, `keepalive`, DNS `resolve` và `client_max_body_size` tự nhiên với chi phí CPU thấp nhất.

### Phương án B: Bật `proxy_next_upstream ... non_idempotent` cho toàn bộ request
- **Mô tả ngắn:** Cho phép Nginx retry cả request `POST`/`PATCH` đã gửi thân request khi gặp timeout hoặc `502`.
- **Lý do loại:** Nếu bản sao đầu đã nhận request tạo sơ đồ / tạo phiên bản / khôi phục và đang xử lý gần xong trước khi rớt phản hồi, việc gửi lại nguyên vẹn request `POST` sang bản sao thứ hai có thể gây tạo trùng bản ghi hoặc lệch trạng thái. Chỉ dùng `error timeout http_502 http_503` (an toàn cho idempotent `GET`/`HEAD` và lỗi TCP trước khi truyền body).

### Phương án C: Bật song song Gzip ở cả Nginx và Tomcat (`FEATURE_GZIP=true`)
- **Mô tả ngắn:** Để JVM tự nén Gzip như cấu hình ứng dụng độc lập khi đứng sau Gateway.
- **Lý do loại:** Gây lãng phí CPU trên 4 vCPU hoặc buộc Nginx phải giải nén/bỏ qua tối ưu tầng biên. Tắt Gzip ở JVM khi đứng sau Nginx giúp dồn toàn bộ chi phí nén sang một điểm chuyên trách tại biên (Gateway Offloading).

## 5. Hệ quả & Đánh đổi (Consequences & Trade-offs)

### Tích cực (Benefits)
- Loại bỏ Single Point of Failure ở tầng `app`: mất 1 replica tự động chuyển sang replica còn lại trong `<= 5 s` (`2304 ms` thực đo), cache/share-token/DB vẫn đồng bộ qua Redis & PostgreSQL dùng chung.
- Bảo vệ toàn bộ dữ liệu backend (`postgres`, `redis`, `app`) sau mạng nội bộ Docker và chặn body quá cỡ / `/actuator/prometheus` ngay tại biên.
- Mọi hợp đồng Phase 1 (`shareUrl`, `Location`, `ETag`, `If-None-Match`, `X-Share-Token`, `X-Total-Count`) đi xuyên suốt qua Gateway nguyên vẹn.

### Tiêu cực & Đánh đổi (Costs, Risks & Mitigations)
- **Đánh đổi:** Thêm 1 hop mạng nội bộ qua Nginx làm tăng nhẹ độ trễ `p50`/`p95` (khoảng `1–5 ms` trên localhost) và tốn một phần nhỏ CPU từ ngân sách 4 vCPU.
- **Biện pháp giảm thiểu:** Bật `keepalive 32` tới `diagramio_backend` để tái sử dụng kết nối TCP nội bộ, tắt nén trùng ở JVM (`FEATURE_GZIP=false`), và cam kết đo bóc tách trung thực **Gateway Latency Overhead** (`Direct 1 app` vs `Via Nginx`) trong kịch bản benchmark `#26`.

## 6. Cách kiểm chứng & Tiêu chí nghiệm thu (Verification & Compliance)

- **Kiểm thử tự động:**
  - `GatewayConfigTest`: xác nhận cấu hình routing/offloading/gatekeeper trong `nginx/nginx.conf` và tính cô lập cổng của `docker-compose.yml` vs `docker-compose.dev.yml`.
  - Toàn bộ 7 lớp E2E Phase 1 (`262` tests) chạy qua `-De2e.baseUrl=http://localhost:18080` trên cụm Nginx Gateway đạt `0` failures/errors.
  - `./scripts/verify-gateway-failover.sh`: kiểm tra tự động Gatekeeper (`403`/`413`/0 port lộ), Gzip biên, `shareUrl`, và `docker kill` failover `<= 5 s`.
  - Toàn bộ unit/ArchUnit (Java 21 Docker) và Testcontainers E2E/Integration suite xanh 100%.
- **Đo kiểm định lượng:** Đo tách bạch **Gateway Latency Overhead** (`Direct` vs `Via Nginx` trên `1 app` và `2 apps`) và tỷ lệ lỗi failover trong đợt benchmark tổng hợp (`#26`).
