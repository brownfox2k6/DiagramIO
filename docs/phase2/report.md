# Báo cáo đánh giá kiến trúc DiagramIO (Phase 2)

## Tóm tắt kết quả

DiagramIO là backend REST API quản lý sơ đồ UML/ERD, lịch sử phiên bản và chia sẻ theo quyền. Khi sơ đồ JSONB lớn tới 2 MB, hệ thống gặp bốn nút thắt: truy vấn và ghi nặng, đọc lặp sơ đồ nóng, tranh chấp CPU do BCrypt auth flood và điểm lỗi đơn khi chạy một bản sao. Nhóm giữ mô hình Layered Modular Monolith, tách nghiệp vụ khỏi hạ tầng qua Ports & Adapters (khóa tự động bằng ArchUnit), kết hợp Nginx Gateway, PostgreSQL và Redis dùng chung.

| Kịch bản | Cặp đo #26 | Kết quả |
| --- | --- | --- |
| S1: Ghi và khôi phục | C0 sang C1 | RPS từ 51,02 lên 78,14 (+53,16%); p95 từ 189,09 xuống 122,88 ms (−35,02%). |
| S2: Danh sách và tìm kiếm | C0 sang C1 | p95 từ 3.975,05 xuống 11,71 ms (−99,71%); dropped iterations từ 173 về 0. |
| S3: Đọc sơ đồ nóng | C0 sang C2 | Cache hit 99,00% cho mỗi cache; SQL calls từ 3.003 xuống 33; p95 giảm 35,45% (chưa chạm ngưỡng 50%). |
| S4: Đọc khi có auth flood | C0 sang C3 | p95 luồng đọc hợp lệ từ 5.681,45 xuống 32,94 ms (−99,42%); 1.021/1.080 request flood nhận `429`. |

Trong lượt failover S3, khi dừng một JVM đang nhận tải, hệ thống vẫn trả đủ 1.500/1.500 phản hồi `200`/`304` và không bỏ vòng nào (`0` dropped iterations). Phép đo mở rộng S5 (Async Export) hoàn tất 39/39 tác vụ xuất trên worker riêng, giữ p95 đọc và sửa tăng dưới 20%. Hai mục tiêu chưa đạt ngưỡng là độ trễ đọc nóng S3 (`QAS-PERF-03`) và độ trễ biên của Nginx Gateway (`QAS-SCALE-01`); chi tiết nằm ở [mục 4](#4-đối-chiếu-tám-qas).

## Mục lục

- [1. Bài toán và mục tiêu](#1-bài-toán-và-mục-tiêu)
- [2. Thiết kế kiến trúc Phase 2](#2-thiết-kế-kiến-trúc-phase-2)
- [3. Đánh giá thực nghiệm Before/After](#3-đánh-giá-thực-nghiệm-beforeafter)
- [4. Đối chiếu tám QAS](#4-đối-chiếu-tám-qas)
- [5. Đánh đổi, hạn chế và hướng cải tiến](#5-đánh-đổi-hạn-chế-và-hướng-cải-tiến)
- [6. Kết luận và bàn giao](#6-kết-luận-và-bàn-giao)
- [Phụ lục minh chứng](report-evidence.md): [A. Phương pháp](report-evidence.md#a-phương-pháp-và-quy-ước-tính) · [B. Số liệu bổ trợ](report-evidence.md#b-biểu-đồ-và-số-liệu-bổ-trợ) · [C. QAS chi tiết](report-evidence.md#c-đánh-giá-chi-tiết-từng-tiêu-chí-qas) · [D. Nguồn và tái lập](report-evidence.md#d-nguồn-bằng-chứng-và-khả-năng-tái-lập) · [E. Trade-offs chi tiết](report-evidence.md#e-trade-offs-và-kế-hoạch-kiểm-chứng)

## 1. Bài toán và mục tiêu

Với sơ đồ lớn, nạp và truyền cột JSONB dư thừa làm chậm các đường truy vấn, ghi và khôi phục. Các lượt đọc lặp dồn tải xuống PostgreSQL. Auth flood khiến BCrypt chiếm CPU của các API nghiệp vụ. Khi chạy nhiều replica, ứng dụng cần trạng thái dùng chung và cơ chế giữ dịch vụ sống lúc một JVM dừng.

Nhóm thiết kế theo Attribute-Driven Design (ADD): từ yêu cầu trọng yếu (ASR) rút ra kịch bản thuộc tính chất lượng (QAS), chọn chiến thuật và mẫu kiến trúc, rồi đo kiểm chứng. Sáu ASR và tám QAS nằm trong [đặc tả Phase 2](README.md). Các quyết định cùng phương án đã loại ghi trong [23 ADR](../adr/README.md).

Phase 2 giữ nguyên các ràng buộc từ Phase 1: hợp đồng `/api/v1`, ranh giới ba tầng, xác thực tập trung qua `Caller` và `DiagramAccess`, optimistic locking (`409 Conflict`), snapshot bất biến và restore nguyên tử. Khi thu hồi hoặc hạ quyền link chia sẻ, thay đổi phải có hiệu lực ngay ở request kế tiếp trên mọi replica.

## 2. Thiết kế kiến trúc Phase 2

### 2.1. Ranh giới nghiệp vụ và dữ liệu

Nhóm giữ Layered Modular Monolith. Các module nghiệp vụ ở chung một ứng dụng và dùng chung một PostgreSQL primary để giữ giao dịch và kiểm quyền nhất quán. Tầng truy cập dữ liệu đảo hướng phụ thuộc theo Dependency Inversion: domain khai báo interface, infrastructure hiện thực interface đó. Hướng phụ thuộc mã nguồn là `api -> domain <- infrastructure`, còn `config` lắp ghép các thành phần.

```mermaid
flowchart TD
    API["API: Controller, DTO"]
    subgraph D["Domain — Java thuần"]
        S["DiagramService"]
        P["DiagramRepository (interface)"]
        S -->|sử dụng| P
    end
    subgraph I["Infrastructure"]
        A["DiagramRepositoryAdapter"]
        J["JPA / Hibernate / SQL"]
        A --> J
    end
    API --> S
    A -. implements .-> P
    J --> DB[("PostgreSQL")]
    C["Config: Dependency Injection"] -. lắp ghép .-> S
    C -. lắp ghép .-> A
```

*Hình 1. Hướng phụ thuộc mã nguồn. Đường nét đứt `implements` chỉ quan hệ hiện thực interface; lúc chạy, service gọi adapter qua interface của domain.*

| Tầng | Trách nhiệm và bằng chứng |
| --- | --- |
| API | Nhận HTTP, kiểm tra DTO, nhận caller và ánh xạ kết quả hoặc lỗi; không gọi thẳng tầng dữ liệu. [Mã nguồn](../../src/main/java/com/diagramio/api/) |
| Domain | Giữ quy tắc nghiệp vụ, phân quyền, phiên bản; khai báo repository, cache port và `TransactionRunner`. Ví dụ: [DiagramService](../../src/main/java/com/diagramio/domain/diagram/DiagramService.java), [DiagramRepository](../../src/main/java/com/diagramio/domain/diagram/DiagramRepository.java). |
| Infrastructure | Hiện thực port, ánh xạ entity, JPA/Hibernate, SQL native, Redis và giao dịch. Ví dụ: [DiagramRepositoryAdapter](../../src/main/java/com/diagramio/infrastructure/diagram/DiagramRepositoryAdapter.java). |
| Config | Lắp ghép service và adapter bằng Spring; cấu hình bảo mật, feature flags và OpenAPI. [Mã nguồn](../../src/main/java/com/diagramio/config/) |

[ArchitectureTest](../../src/test/java/com/diagramio/ArchitectureTest.java) chạy cùng toàn bộ bộ test (964/964 tests đạt, [D.3](report-evidence.md#d3-kiểm-thử-cục-bộ-trước-bàn-giao)) và khóa bốn quy tắc. Domain không được import Spring, JPA, Servlet, Hibernate, Micrometer, Lettuce hay Resilience4j. Domain không phụ thuộc API, infrastructure hay config. API không gọi thẳng infrastructure, và infrastructure không phụ thuộc API. Mọi tối ưu SQL/JSONB đều nằm trong infrastructure.

Luồng cập nhật và khôi phục minh họa cách tách nghiệp vụ khỏi hạ tầng. Khi bật Write Optimization, `DiagramService` kiểm quyền và so `version` qua metadata, rồi adapter chạy conditional `UPDATE`. Nếu `version` lệch, API ánh xạ lỗi nghiệp vụ thành `409 Conflict`. Với restore, `DiagramVersionService` mở giao dịch qua `TransactionRunner`, khóa dòng, lưu snapshot dự phòng rồi áp phiên bản đích trong cùng một giao dịch. PostgreSQL sao chép JSONB tại chỗ và cache chỉ bị xóa sau khi commit. [DiagramVersionService](../../src/main/java/com/diagramio/domain/version/DiagramVersionService.java) · [TransactionTemplateRunner](../../src/main/java/com/diagramio/infrastructure/TransactionTemplateRunner.java) · [ADR-0016](../adr/0016-postgresql-write-path-optimization.md) · [ADR-0010](../adr/0010-redis-cache-aside-and-after-commit-eviction.md)

### 2.2. Topology, đóng gói và triển khai

```mermaid
flowchart TD
    subgraph B["C0 — đối chứng tái dựng #26"]
        direction TB
        CB["Client / k6"] --> AB["Một JVM API"]
        AB --> PB[("PostgreSQL")]
    end
    subgraph F["Kiến trúc bàn giao — Docker Compose chuẩn"]
        direction TB
        CF["Client / Swagger"] --> GW["Nginx Gateway"]
        GW --> A1["API replica 1"]
        GW --> A2["API replica 2"]
        A1 --> PG[("PostgreSQL")]
        A2 --> PG
        A1 -->|cache / rate limit khi bật| R[("Redis dùng chung")]
        A2 --> R
        W["Export worker"] -->|claim job / lưu kết quả| PG
    end
```

*Hình 2. Đường xử lý C0 và topology bàn giao. Cụm C4 Gateway-N trong phiên đo #26 chạy Nginx, hai JVM và Redis native trên Kaggle. Export worker (#28) là phần mở rộng chạy trên JVM riêng.*

| Thành phần | Vai trò |
| --- | --- |
| Nginx Gateway | Routing, Offloading (gzip), Gatekeeper (cổng truy cập, giới hạn body, chuyển forwarded headers). |
| Hai replica API | Chạy cùng mã ứng dụng, kiểm quyền và giao dịch theo cùng hợp đồng; không giữ session cục bộ. |
| PostgreSQL | Nguồn dữ liệu nghiệp vụ, giao dịch, chỉ mục, projection và hàng đợi Export. |
| Redis | Cache-Aside và bộ đếm Rate Limiting dùng chung khi bật cờ; không giữ dữ liệu gốc. |
| Export worker | JVM riêng, profile `export-worker`, không mở HTTP; nhận tác vụ qua PostgreSQL. |

[Dockerfile](../../Dockerfile) dùng multi-stage build (Maven đóng gói JAR, JRE chạy ứng dụng) với hai target API và Export worker, chạy bằng user non-root. [Compose chuẩn](../../docker-compose.yml) khai báo 5 service và 6 container. Chỉ Gateway mở cổng ra host; app, DB và Redis nằm trong mạng nội bộ. Cả hai image đều build thành công, ba cấu hình Compose (`default`, `dev`, `prod`) hợp lệ và cụm API qua Gateway trả OpenAPI HTTP `200` ([D.3](report-evidence.md#d3-kiểm-thử-cục-bộ-trước-bàn-giao)).

### 2.3. Từ yêu cầu chất lượng đến quyết định kiến trúc

| Vấn đề / ASR | Chiến thuật kiến trúc (SEI) | Mẫu hoặc cơ chế dùng | QAS / bằng chứng |
| --- | --- | --- | --- |
| ASR-01/02: JSONB dư thừa, truy vấn chậm | Reduce Computational Overhead; Increase Resource Efficiency | CQRS-lite (read projection), B-tree/GIN, conditional UPDATE và in-DB copy | PERF-01/02; [S1](#34-s1-đường-ghi-và-khôi-phục), [S2](#35-s2-danh-sách-tìm-kiếm-và-lịch-sử) |
| ASR-03: đọc lặp, truyền payload lớn | Maintain Multiple Copies of Data; Revoke Access; Reduce Demand | Cache-Aside, after-commit eviction, ETag/`304`, gzip | PERF-03, SEC-02; [S3](#36-s3-đọc-sơ-đồ-nóng) |
| ASR-04: auth flood, replay và input không hợp lệ | Throttle / Rate Limit; Manage Event Arrival; Validate Input; Detect Intrusion | Redis Rate Limiting (Fixed Window theo endpoint/IP), BCrypt Bulkhead + Load Shedding, Token Family, kiểm tra body/secret | SEC-01/02; [S4](#37-s4-đọc-khi-có-auth-flood), [QAS](#4-đối-chiếu-tám-qas) |
| ASR-05: mất replica, chi phí proxy | Active Redundancy; Removal from Service; Ping/Echo & Monitor | Stateless Replicas, Gateway Routing/Offloading/Gatekeeper, Health Endpoint Monitoring, Graceful Shutdown | AVAIL-01, SCALE-01; [Gateway](#38-gateway-và-chi-phí-thêm-replica), [Failover](#39-failover-redis-fallback-và-drain) |
| ASR-06: khả năng đo và triển khai | Defer Binding; Restrict Dependencies; Encapsulate | Feature Toggle, Ports & Adapters, ArchUnit, Actuator/Prometheus | DEPLOY-01; [D.3](report-evidence.md#d3-kiểm-thử-cục-bộ-trước-bàn-giao) |

Nguồn thuật ngữ và ánh xạ nằm trong [đặc tả ADD, ASR và SEI Tactics](README.md). CQRS-lite ở đây là read projection trong cùng PostgreSQL, không tách hai kho dữ liệu. Phần mở rộng `#28` thêm hàng đợi xuất bất đồng bộ theo Queue-Based Load Leveling: API trả `202`, worker nhận tác vụ bằng `FOR UPDATE SKIP LOCKED` ([ADR-0023](../adr/0023-async-diagram-export-queue.md)).

### 2.4. Quy trình thiết kế và kiểm chứng

Nhóm chia tiến độ theo Gate M0 (QAS, Feature Flags, CI, Observability, baseline `#6`), ba Track song song (Dữ liệu, Cache/Gateway, Bảo mật) rồi Gate Final (`#26`, `#27` và phần mở rộng `#28`). Bộ [23 ADR](../adr/README.md) ghi bối cảnh, bằng chứng, quyết định, phương án loại (gồm cả quyết định giữ nguyên C0 ở [ADR-0022](../adr/0022-retain-raw-json-serialization.md)), hệ quả và cách kiểm chứng. Feature Flags cho phép đo Ablation trên cùng bản build. Actuator và Prometheus cung cấp số liệu để giải thích kết quả.

## 3. Đánh giá thực nghiệm Before/After

Toàn bộ ma trận S1-S4 và lượt failover (`#26`, phiên `20261212T093045Z`, 28 lượt chính, mỗi lượt 60 giây) chạy tại commit `63c436a` trên Kaggle CPU 4 vCPU, 31 GiB RAM. PostgreSQL 16.16, Redis 7.0.15, Nginx 1.24.0 và k6 2.4.0 chạy native trên cùng máy; C0 là đối chứng dựng lại trong cùng phiên. Phần mở rộng S5 Async Export (`#28`) đo riêng tại `6ce3494` trên cùng cấu hình Kaggle CPU với worker chạy JVM riêng, không nằm trên đường xử lý của S1-S4. Bản bàn giao (`e012f84` và `#27`) chỉ hoàn thiện tài liệu và chạy lại toàn bộ kiểm thử cục bộ (964/964 tests). [Báo cáo #26](final-benchmark-issue-26.md) · [Phương pháp chi tiết](report-evidence.md#a-phương-pháp-và-quy-ước-tính)

| Cấu hình | Thay đổi so với bước trước |
| --- | --- |
| C0 | Một JVM, tám cờ OFF, chỉ mục baseline tái dựng. |
| C1 | Write Optimization, List Projection, chỉ mục V4/V5. |
| C2 | Thêm Redis cache sơ đồ và share token, ETag, gzip tại app. |
| C3 | Thêm Rate Limiting và BCrypt Bulkhead. |
| C4 Direct / Gateway-1 / Gateway-N | Direct giống C3 (lượt đo riêng); Gateway thêm Nginx, chuyển gzip ra biên, lần lượt 1 và 2 JVM. |

| Kịch bản | Workload và tải đích |
| --- | --- |
| S1 | Ghi, snapshot, restore và chia sẻ, closed model, 4 VU. |
| S2 | Danh sách và tìm kiếm trang đầu (`size=20`); lịch sử phiên bản không phân trang. Open model, 20 vòng/s. |
| S3 | Đọc nóng qua share token, open model, 25 vòng/s. |
| S4 | Luồng GET hợp lệ 12 vòng/s và auth flood 18 vòng/s. |

[Ma trận đầy đủ](report-evidence.md#a3-ma-trận-cấu-hình-c0c4) · [Workload](report-evidence.md#a4-workload-s1s4) · [Nguồn số liệu](../../benchmarks/final/20261212T093045Z/summary.csv)

### 3.1. Thông lượng HTTP (RPS)

| Cấu hình | S1 | S2 | S3 | S4 |
| --- | ---: | ---: | ---: | ---: |
| C0 | 51,02 | 16,57 | 25,01 | 22,73 |
| C1 | 78,14 | 19,71 | 25,00 | 29,62 |
| C2 | 61,72 | 19,71 | 25,01 | 29,62 |
| C3 | 67,79 | 19,55 | 25,01 | 29,60 |
| C4 Direct | 58,51 | 19,69 | 25,00 | 29,56 |
| C4 Gateway-1 | 64,73 | 19,69 | 25,01 | 29,56 |
| C4 Gateway-N | 51,41 | 19,56 | 25,01 | 29,38 |

### 3.2. Độ trễ p95

| Cấu hình | S1 | S2 | S3 | S4 |
| --- | ---: | ---: | ---: | ---: |
| C0 | 189,09 | 3.975,05 | 49,80 | 4.790,02 |
| C1 | 122,88 | 11,71 | 48,95 | 118,26 |
| C2 | 144,71 | 13,87 | 32,15 | 116,23 |
| C3 | 139,42 | 16,66 | 39,11 | 31,71 |
| C4 Direct | 156,38 | 14,40 | 32,61 | 35,03 |
| C4 Gateway-1 | 143,87 | 14,44 | 46,88 | 40,40 |
| C4 Gateway-N | 179,01 | 18,43 | 45,57 | 65,14 |

Đơn vị p95 là ms. RPS tính theo HTTP request/giây, gồm cả phản hồi từ chối và có thể tính cả setup. S1 là tải đóng nên vòng chạy nhanh hơn sẽ phát nhiều request hơn. RPS của S2-S4 chủ yếu phản ánh mức tải đã thử, không phải công suất tối đa. Số p95 của S4 ở bảng và biểu đồ là HTTP tổng thể; `legit_p95_ms` tách riêng ở mục 3.7. [Quy ước tính](report-evidence.md#a5-chỉ-số-và-quy-ước-tính-toán)

### 3.3. Dropped iterations và mã phản hồi

C0 bỏ 173 vòng S2 và 380 vòng S4 (281 legit, 99 flood). 26 lượt còn lại không bỏ vòng nào. Cả 28 lượt ghi nhận `0` lỗi HTTP `500` và `0` lỗi transport/gateway được theo dõi (`0`, `502`, `504`). Mã `429` là phản hồi chặn dự kiến, không phải lỗi máy chủ. [Summary](../../benchmarks/final/20261212T093045Z/summary.csv) · [Phân bố status C3/S4](../../benchmarks/final/20261212T093045Z/C3/S4/run-1/http-status-by-scenario.json)

### 3.4. S1: Đường ghi và khôi phục

Write Optimization cập nhật có điều kiện theo `version` và sao chép JSONB trực tiếp trong PostgreSQL để bớt dữ liệu đi qua JVM.

![S1: RPS và p95 HTTP theo bảy cấu hình](report-assets/s1-before-after.png)

Từ C0 sang C1, RPS tăng 53,16% và p95 giảm 35,02%. Số câu SQL mỗi vòng giảm từ `23,114` xuống `21,151`. Kiểm thử riêng cho PUT giảm từ `3` xuống `2` câu SQL. Kết quả này phản ánh tác động gộp của C1; nhóm chưa đo tách riêng byte JDBC và CPU serialization. [ADR-0016](../adr/0016-postgresql-write-path-optimization.md) · [Số liệu chi tiết](report-evidence.md#b2-nguồn-số-liệu-s1s4-và-kết-quả-fixture)

### 3.5. S2: Danh sách, tìm kiếm và lịch sử

CQRS-lite projection chỉ đọc các cột metadata cần thiết, kết hợp B-tree cho lọc/sắp xếp và GIN `pg_trgm` cho tìm kiếm tiêu đề.

![S2: RPS và p95 HTTP theo bảy cấu hình, p95 dùng trục log](report-assets/s2-before-after.png)

Từ C0 sang C1, p95 giảm từ 3.975,05 xuống 11,71 ms (−99,71%). Dropped iterations giảm từ 173 về 0, còn số câu SQL mỗi GET giảm từ `3,455` xuống `2,150`. Kiểm thử fixture xác nhận hiệu quả của projection và index. Nhóm chưa lưu đủ `EXPLAIN ANALYZE` trên dataset `#26` và chưa đo riêng lịch sử có phân trang. [ADR-0004](../adr/0004-cqrs-lite-diagram-list-projection.md) · [ADR-0007](../adr/0007-btree-indexes-for-diagram-lists-and-shares.md) · [ADR-0008](../adr/0008-pg-trgm-gin-index-for-title-search.md) · [Số liệu chi tiết](report-evidence.md#b2-nguồn-số-liệu-s1s4-và-kết-quả-fixture)

### 3.6. S3: Đọc sơ đồ nóng

Redis Cache-Aside cắt các lượt truy vấn lặp, `ETag`/`If-None-Match` trả `304` khi nội dung không đổi sau lúc kiểm quyền, còn gzip nén phản hồi JSON lớn.

![S3: RPS và p95 HTTP theo bảy cấu hình](report-assets/s3-before-after.png)

Ở C2, cache hit đạt 99,00% cho cả cache sơ đồ và share token. Tổng số câu SQL giảm từ 3.003 xuống 33 (−98,90% so với C0). Hệ thống trả `1.199` phản hồi `304`, cắt 83,27% dung lượng HTTP nhận về (kiểm thử gzip riêng giảm 96,40% kích thước body). Tuy vậy, p95 chỉ giảm 35,45%, thấp hơn mốc 50%. Độ trễ p95 nội bộ của `304` nằm trong `(22,37; 27,96]` ms, vượt ngưỡng 15 ms, vì nút thắt đã chuyển từ PostgreSQL sang CPU xử lý HTTP và mạng loopback trên cùng máy 4 vCPU. RSS của Redis tăng từ `12,97` lên `35,98` MiB (C1 sang C2). [ADR-0010](../adr/0010-redis-cache-aside-and-after-commit-eviction.md) · [ADR-0011](../adr/0011-redis-share-token-cache-and-immediate-revocation.md) · [ADR-0012](../adr/0012-http-etag-conditional-requests.md) · [ADR-0013](../adr/0013-http-gzip-compression.md) · [Số liệu chi tiết](report-evidence.md#b2-nguồn-số-liệu-s1s4-và-kết-quả-fixture)

### 3.7. S4: Đọc khi có auth flood

Redis Rate Limiting chặn theo IP và endpoint, đi cùng BCrypt Bulkhead để khóa trần số phép băm đồng thời mà vẫn giữ nguyên BCrypt strength 10.

![S4: RPS và p95 HTTP tổng thể theo bảy cấu hình, p95 dùng trục log](report-assets/s4-before-after.png)

Từ C0 sang C3, p95 luồng đọc hợp lệ giảm từ 5.681,45 xuống 32,94 ms (−99,42%). C3 phục vụ đủ 721 yêu cầu đọc hợp lệ, chặn 1.021/1.080 yêu cầu flood bằng `429` (94,54%) và không bỏ vòng nào. So với C2, SQL calls giảm 64,22% và CPU JVM trung bình giảm 24,58%. Vì rate limiter chặn phần lớn flood trước khi chạm Bulkhead nên lượt đo chưa phát sinh `503`, và nhóm chưa thử luồng ghi hợp lệ dưới auth flood. [ADR-0017](../adr/0017-redis-distributed-auth-rate-limiting.md) · [ADR-0018](../adr/0018-bcrypt-bulkhead-load-shedding.md) · [Số liệu chi tiết](report-evidence.md#b2-nguồn-số-liệu-s1s4-và-kết-quả-fixture)

### 3.8. Gateway và chi phí thêm replica

Ngưỡng overhead cho từng p50 và p95 là mức tăng ≤5 ms hoặc ≤10%. Direct và Gateway-1 chạy một JVM; Gateway-N chạy hai JVM trên cùng máy. Vì Gateway gánh thêm gzip thay cho app, đây là so sánh đầu cuối của hai cấu hình, không phải chi phí proxy thuần.

| Cặp đo | Các phân vị vượt ngưỡng |
| --- | --- |
| Direct sang Gateway-1 | p50/p95 S3 và p95 S4. |
| Direct sang Gateway-N | p50/p95 S1, p50/p95 S3 và p95 S4. |

Trên S3, Direct sang Gateway-1 giảm 96,45% `data_received` nhờ gzip tại biên, nhưng p95 tăng `14,28 ms` (+43,78%). Chuyển từ Gateway-1 sang Gateway-N giữ `25,01` RPS trong khi RSS JVM tăng từ `781,76` lên `1.244,30` MiB (+59,17%). Mức tăng tài nguyên này phản ánh giới hạn khi chạy hai JVM trên cùng một host 4 vCPU. [Bảng overhead và tài nguyên](report-evidence.md#b3-gateway-và-tài-nguyên-tiến-trình) · [ADR-0015](../adr/0015-nginx-api-gateway-routing-offloading-gatekeeper.md)

### 3.9. Failover, Redis fallback và drain

Ở lượt S3 failover, nhóm gửi SIGTERM dừng một JVM native đang chạy tải. Hệ thống vẫn trả đủ 1.500/1.500 request `200`/`304`, không bỏ vòng nào (`0` dropped iterations), đạt `30/30` probe readiness `UP`, trong đó `972` phản hồi đến từ thời điểm chỉ còn một JVM. Mốc `1,012 s` là lần probe đầu tiên thấy JVM đã thoát. Phép thử Docker trước đó phục hồi HTTP `200` sau `2.304 ms`. Mã nguồn và test fixture đã có cho Redis fallback và fail-open, nhưng nhóm chưa đo khi ngắt Redis dưới tải thật và chưa đo riêng thời gian drain. [Failover #26](final-benchmark-issue-26.md#failover-c4-gateway-n) · [Timeline và cấu hình](report-evidence.md#b4-failover-redis-fallback-và-graceful-shutdown)

### 3.10. S5: Xuất sơ đồ bất đồng bộ

API đưa tác vụ xuất vào hàng đợi PostgreSQL và trả `202 Accepted`. Worker xử lý JSON, SVG và PNG trên JVM riêng. Benchmark chạy trên Kaggle CPU 4 vCPU với tải 8 vòng đọc và sửa mỗi giây trong 60 giây mỗi lượt:

| Chỉ số | Đối chứng | Có tải xuất |
| --- | ---: | ---: |
| p95 đọc (ms) | 9,76 | 7,12 |
| p95 sửa (ms) | 22,37 | 19,18 |
| Tỷ lệ đọc và sửa thành công | 100% | 100% |
| Dropped iterations | 0 | 0 |

Cả 39/39 tác vụ xuất đều chạy xong và tải được. Cặp đo Kaggle đạt mục tiêu p95 đọc và sửa không tăng quá 20%. Trên máy Windows cục bộ, p95 có tăng do API và worker dùng chung CPU. [ADR-0023](../adr/0023-async-diagram-export-queue.md) · [Kết quả benchmark #28](../../benchmarks/issue-28/kaggle-j10eblem/report.md)

## 4. Đối chiếu tám QAS

Nhóm đối chiếu kết quả đo với 46 tiêu chí con trong [đặc tả QAS Phase 2](README.md) (chi tiết từng tiêu chí ở [phụ lục C](report-evidence.md#c-đánh-giá-chi-tiết-từng-tiêu-chí-qas)).

| QAS | Mục tiêu chính | Kết quả và bằng chứng | Khoảng trống hoặc điều chỉnh | Trạng thái |
| --- | --- | --- | --- | --- |
| [QAS-PERF-01](report-evidence.md#qas-perf-01--hiệu-năng-đường-ghi) | Cải thiện RPS/p95 đường ghi; giảm chở JSONB và giữ bất biến | S1 RPS +53,16%, p95 −35,02%; PUT fixture giảm `3` xuống `2` SQL. | Chưa đo riêng byte JDBC và CPU serialization dưới tải. | Đạt mục tiêu chính *(thiếu đo phụ)* |
| [QAS-PERF-02](report-evidence.md#qas-perf-02--hiệu-năng-danh-sách-tìm-kiếm-và-lịch-sử) | p95 giảm ≥60%; danh sách ≤2 SQL, không đọc `data`; dùng index | S2 p95 −99,71%, dropped `173` về `0`; fixture xác nhận 2 SQL và 0 đọc `data`. | Chưa lưu đủ `EXPLAIN ANALYZE` trên dataset `#26` và đo phân trang lịch sử. | Đạt mục tiêu chính *(thiếu đo phụ)* |
| [QAS-PERF-03](report-evidence.md#qas-perf-03--hiệu-năng-đọc-sơ-đồ-nóng) | Hit ≥80%, giảm SELECT ≥80%, gzip ≥65%, p95 `304` <15 ms, p95 S3 giảm ≥50% | Hit 99,00%, SQL giảm 98,90%, gzip fixture −96,40%, byte nhận −83,27%. | p95 S3 giảm 35,45% (<50%); p95 `304` `(22,37; 27,96]` ms (>15 ms). | Chưa đạt ngưỡng độ trễ |
| [QAS-SEC-01](report-evidence.md#qas-sec-01--bảo-vệ-dịch-vụ-khi-tranh-chấp-tài-nguyên) | Chặn flood `429`/`503`, `0` lỗi `500`, bảo vệ luồng hợp lệ | p95 đọc hợp lệ từ 5.681 xuống 32,94 ms (−99,42%); 1.021/1.080 flood nhận `429`, `0` lỗi `500`. | Chưa kích hoạt `503` Bulkhead do Rate Limit chặn trước; chưa đo luồng ghi dưới flood. | Đạt mục tiêu chính *(thiếu đo phụ)* |
| [QAS-SEC-02](report-evidence.md#qas-sec-02--thu-hồi-quyền-replay-và-phòng-thủ-chiều-sâu) | Thu hồi tức thì, chặn replay, chặn body quá cỡ (`413`), mật khẩu/secret | Có Token Family, secret validator, test fixture thu hồi tức thì và chặn 72-byte. | Đổi thiết kế theo `ADR-0020`: nâng trần HTTP lên `3 MiB` (`413`) để đủ chỗ cho wrapper và `data` `2 MiB` (`400`), khác mốc `2 MB` ban đầu; cần test thu hồi qua 2 JVM thật. | Điều chỉnh đặc tả (`ADR-0020`) *(thiếu test 2 JVM)* |
| [QAS-AVAIL-01](report-evidence.md#qas-avail-01--failover-và-redis-fallback) | Failover ≤5 s, drain ≤30 s, lỗi ≤0,5%; Redis fallback <100 ms | Failover S3 phục vụ 1.500/1.500 `200`/`304`, `0` dropped, `30/30` probe `UP`. | Chưa đo riêng thời gian drain và Redis outage dưới tải thật. | Đạt mục tiêu chính *(thiếu đo phụ)* |
| [QAS-SCALE-01](report-evidence.md#qas-scale-01--gatekeeper-và-gateway-overhead) | Cô lập cổng dữ liệu, E2E qua Gateway, overhead ≤5 ms hoặc ≤10% | Cô lập cổng DB/Redis trong mạng Docker nội bộ; có E2E lịch sử qua Gateway. | p95 S3 Direct sang G1 tăng `+14,28 ms` (+43,78%) do Nginx gánh thêm gzip trên cùng 4 vCPU. | Chưa đạt ngưỡng overhead |
| [QAS-DEPLOY-01](report-evidence.md#qas-deploy-01--feature-flags-observability-và-ci) | 8 cờ OFF tái lập hành vi C0, Phase 1 E2E 100%, observability và CI | 964/964 full suite; 269/269 E2E với 8 cờ OFF; build API/worker và Compose hợp lệ. | Cần kiểm tra lại CI xanh tại commit nghiệm thu cuối và chạy thử full cụm có worker. | Đạt mục tiêu chính *(thiếu xác nhận cuối)* |

## 5. Đánh đổi, hạn chế và hướng cải tiến

### 5.1. Chi phí của các quyết định kiến trúc

| Quyết định | Lợi ích và đánh đổi |
| --- | --- |
| Monolith phân tầng + adapter | Giữ restore trong một giao dịch và nghiệp vụ tách framework; các module vẫn dùng chung JVM, pool DB và chu kỳ triển khai. SQL native làm tăng phụ thuộc vào PostgreSQL. |
| Projection + B-tree/GIN | S2 giảm 99,71% p95 và giảm số SQL. Chỉ mục tốn ổ đĩa và công cập nhật khi ghi; chưa đo riêng chi phí ghi/WAL của V4/V5. Offset sâu và COUNT vẫn tốn tài nguyên. |
| Cache-Aside + ETag/gzip | S3 giảm 98,90% SQL và 83,27% byte; Redis RSS tăng từ `12,97` lên `35,98` MiB (C1 sang C2). Nếu xóa cache lỗi sau commit, quyền cũ có thể tồn tại tới hết TTL 300 s. |
| Rate Limiting + Bulkhead | Giảm tranh chấp CPU ở S4, nhưng `429`/`503` có thể chạm người dùng hợp lệ. Client chung NAT dùng chung hạn mức; fail-open tăng rủi ro khi Redis lỗi. |
| Gateway + replica | Failover một JVM đã chạy thử (1.500/1.500); thêm proxy và replica tốn thêm độ trễ và RAM trên cùng máy. PostgreSQL, Gateway và host vẫn là thành phần dùng chung. |
| Feature Flags, observability, worker | Cho phép đo Ablation và bật/tắt từng chiến thuật; tăng số tổ hợp cấu hình cần test. Export worker tách khỏi luồng HTTP nhưng vẫn chia sẻ PostgreSQL, cần đo tải DB ở quy mô lớn hơn. |

[Trade-offs theo từng ADR và kế hoạch kiểm chứng](report-evidence.md#e-trade-offs-và-kế-hoạch-kiểm-chứng)

### 5.2. Phương án đã cân nhắc

| Phương án | Lý do chưa chọn |
| --- | --- |
| Microservices | Tách miền giúp mở rộng riêng, nhưng tăng gọi mạng và làm phức tạp phần kiểm quyền cùng giao dịch restore; chưa cần thiết trong ngân sách 4 vCPU. |
| Event Sourcing | Hợp với bài toán audit và replay, nhưng API hiện lưu toàn trạng thái và snapshot; projection bất đồng bộ làm khó đọc sau ghi, restore và ETag. |
| Database Sharding | Chia nhỏ tải ghi, nhưng truy vấn danh sách public, theo chủ sở hữu và share token khó chọn khóa shard; primary sau tối ưu chưa chạm trần. |
| Sidecar | Hữu ích khi cần chính sách riêng cho từng workload; trên một host với runtime Java đồng nhất, đặt thêm proxy cho mỗi replica chỉ tăng tiến trình, chặng gọi và RAM. |

[ADR-0001: phương án và lý do lựa chọn](../adr/0001-layered-modular-monolith-api-gateway-shared-redis.md). Điều kiện xem xét lại từng phương án nằm ở [phụ lục E](report-evidence.md#e-trade-offs-và-kế-hoạch-kiểm-chứng).

### 5.3. Giới hạn thực nghiệm và hướng cải tiến

Mỗi cặp cấu hình và kịch bản trong `#26` chỉ chạy một lượt 60 giây trên cùng máy 4 vCPU. Tiến trình k6 chia sẻ CPU với hệ thống và có dấu hiệu bão hòa nhẹ ở vài lượt S1. Ngoài ra, bước C0 sang C1 và Direct sang Gateway cùng lúc đổi nhiều biến. Do đó các con số trên chưa kết luận được công suất tối đa hay hiệu quả scale-out sang nhiều máy.

| Ưu tiên | Hướng cải tiến và phép đo tiếp theo |
| --- | --- |
| 1: Nghiệm thu và độ tin cậy | Kiểm thử thu hồi và hạ quyền qua hai JVM thật; đo thời gian drain và ngắt Redis dưới tải; chạy lặp nhiều lượt và tách máy phát tải. |
| 2: Hiệu năng và bảo mật | Phân rã độ trễ `304`; tách riêng chi phí proxy khỏi nén gzip ở Nginx; đo thêm luồng ghi hợp lệ và ca Bulkhead bão hòa (`503`). |
| 3: Chi phí ẩn | Đo byte JDBC, CPU serialization, chi phí ghi/WAL và dung lượng từng chỉ mục V4/V5. |

[Giới hạn phương pháp](report-evidence.md#a6-giới-hạn-của-phiên-đo) · [Kế hoạch chi tiết và ngưỡng](report-evidence.md#e-trade-offs-và-kế-hoạch-kiểm-chứng)

## 6. Kết luận và bàn giao

Phase 2 giữ Layered Modular Monolith với ranh giới ba tầng khóa bằng ArchUnit, bổ sung cụm hai bản sao sau Nginx Gateway, Redis dùng chung và Export worker bất đồng bộ. Trên Kaggle 4 vCPU, S2 giảm 99,71% p95, S4 giảm 99,42% p95 luồng đọc hợp lệ, S1 tăng 53,16% RPS, failover trả đủ 1.500/1.500 request và S5 xong 39/39 tác vụ xuất. Hai ngưỡng chưa đạt là độ trễ đọc nóng S3 (`QAS-PERF-03`) và độ trễ biên Gateway (`QAS-SCALE-01`).

### Đối chiếu yêu cầu Phase 2 (`2026.md`)

| Yêu cầu đề bài | Kết quả bàn giao |
| --- | --- |
| Đề xuất kiến trúc từ đánh giá hệ thống hoặc đặc tả | 6 ASR, 8 QAS và 23 ADR gắn trực tiếp với các nút thắt Phase 1 ([đặc tả](README.md), [ADR](../adr/README.md)). |
| Đánh giá Before/After và giải thích nguyên nhân | Ma trận Ablation C0-C4 (S1-S4), failover và S5 kèm phân tích đánh đổi. |
| Đánh giá trên một cấu hình phần cứng cố định | Toàn bộ số liệu chính chạy trên Kaggle CPU 4 vCPU, 31 GiB RAM. |
| Xây dựng kiến trúc phù hợp bài toán | 964/964 tests, 269/269 Phase 1 E2E (8 flags OFF), ArchUnit, OpenAPI khớp runtime, Docker Compose 5 service và 6 container. |

| Hạng mục kiểm chứng cục bộ (15/12/2026) | Kết quả |
| --- | --- |
| Full test suite | `964/964` test đạt. |
| E2E Phase 1 với 8 Feature Flags đặt `false` | `269/269` test đạt (gọi trực tiếp ứng dụng). |
| OpenAPI | Test hồi quy `1/1` đạt; snapshot khớp YAML sinh từ runtime. |
| Docker và Docker Compose | Build thành công image API và Export worker; hợp lệ cả 3 cấu hình (`default`, `dev`, `prod`). |
| ADR | `23` ADR ở trạng thái Accepted. |

[Báo cáo kiểm thử cục bộ](report-evidence.md#d3-kiểm-thử-cục-bộ-trước-bàn-giao) · [README](../../README.md) · [OpenAPI](../openapi.yaml) · [ADR index](../adr/README.md)
