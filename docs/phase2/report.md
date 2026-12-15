# Báo cáo đánh giá kiến trúc DiagramIO — Phase 2

## Tóm tắt kết quả

DiagramIO là backend REST API quản lý sơ đồ UML/ERD, lịch sử phiên bản và chia sẻ theo quyền. Phase 2 tập trung cải thiện hiệu năng với dữ liệu JSONB lớn, bảo vệ tài nguyên xác thực và duy trì dịch vụ khi mất một bản sao ứng dụng. Nhóm giữ **Layered Modular Monolith**, tách nghiệp vụ khỏi hạ tầng qua Ports & Adapters, kết hợp Nginx Gateway, PostgreSQL và Redis dùng chung.

| Kịch bản | Cặp đối chứng #26 | Kết quả nổi bật |
| --- | --- | --- |
| S1 — Ghi và khôi phục | C0 → C1 | RPS **51,02 → 78,14** (+53,16%); p95 **189,09 → 122,88 ms** (−35,02%). |
| S2 — Danh sách và tìm kiếm | C0 → C1 | p95 **3.975,05 → 11,71 ms** (−99,71%); dropped iterations 173 → 0. |
| S3 — Đọc sơ đồ nóng | C0 → C2 | Hit rate **99,00%** cho mỗi cache; SQL calls 3.003 → 33; p95 giảm 35,45%, chưa đạt mục tiêu 50%. |
| S4 — Đọc khi có auth flood | C0 → C3 | p95 luồng đọc hợp lệ **5.681,45 → 32,94 ms**; 1.021/1.080 request flood nhận `429`. |

Lượt S3 failover tiếp tục phục vụ khi dừng một JVM: 1.500 phản hồi `200`/`304`, không có dropped iterations. Các ngưỡng độ trễ đọc nóng, HTTP body và Gateway overhead vẫn chưa đạt; xem [đối chiếu đầy đủ tám QAS](#4-đối-chiếu-tám-qas). Các cặp đối chứng thuộc [benchmark #26](final-benchmark-issue-26.md) tại `63c436a`, không phải một cấu hình After duy nhất hay phép đo trên bản bàn giao hiện tại.

## Mục lục

- [1. Bài toán và mục tiêu](#1-bài-toán-và-mục-tiêu)
- [2. Thiết kế kiến trúc Phase 2](#2-thiết-kế-kiến-trúc-phase-2)
- [3. Đánh giá thực nghiệm Before/After](#3-đánh-giá-thực-nghiệm-beforeafter)
- [4. Đối chiếu tám QAS](#4-đối-chiếu-tám-qas)
- [5. Trade-offs, hạn chế và hướng cải tiến](#5-trade-offs-hạn-chế-và-hướng-cải-tiến)
- [6. Kết luận và bàn giao](#6-kết-luận-và-bàn-giao)
- [Phụ lục minh chứng](report-evidence.md): [A. Phương pháp](report-evidence.md#a-phương-pháp-và-quy-ước-tính) · [B. Số liệu bổ trợ](report-evidence.md#b-biểu-đồ-và-số-liệu-bổ-trợ) · [C. QAS chi tiết](report-evidence.md#c-đánh-giá-chi-tiết-từng-tiêu-chí-qas) · [D. Nguồn và tái lập](report-evidence.md#d-nguồn-bằng-chứng-và-khả-năng-tái-lập) · [E. Trade-offs chi tiết](report-evidence.md#e-trade-offs-và-kế-hoạch-kiểm-chứng)

## 1. Bài toán và mục tiêu

Khi sơ đồ lớn, việc nạp và truyền JSONB dư thừa làm tăng chi phí truy vấn, ghi và khôi phục; các lượt đọc lặp gây tải lên PostgreSQL. Auth flood khiến BCrypt cạnh tranh CPU với nghiệp vụ. Việc thêm replica đòi hỏi trạng thái hỗ trợ dùng chung và cơ chế duy trì phục vụ khi một JVM dừng.

Nhóm áp dụng phương pháp **Attribute-Driven Design (ADD)**: từ các yêu cầu trọng yếu về kiến trúc (ASR) xác định các kịch bản thuộc tính chất lượng (QAS), chọn chiến thuật và mẫu kiến trúc, sau đó đánh giá bằng thực nghiệm. Sáu ASR và tám QAS được định nghĩa trong [đặc tả Phase 2](README.md); các quyết định và phương án thay thế được ghi trong [ADR](../adr/README.md).

**Ràng buộc phải bảo toàn.** Phase 2 giữ hợp đồng `/api/v1`, ranh giới ba tầng, xác thực tập trung qua `Caller` và `DiagramAccess`, optimistic locking (`409 Conflict`), snapshot bất biến và restore nguyên tử. Thu hồi hoặc hạ quyền link phải có hiệu lực từ request kế tiếp trên mọi replica. Đây là các yêu cầu thiết kế, không phải tuyên bố tất cả đã đạt trong mọi điều kiện; bằng chứng và khoảng trống được đối chiếu tại [mục 4](#4-đối-chiếu-tám-qas).

## 2. Thiết kế kiến trúc Phase 2

### 2.1. Ranh giới nghiệp vụ và dữ liệu

Nhóm giữ **Layered Modular Monolith**: các module nghiệp vụ nằm trong cùng ứng dụng, sử dụng một PostgreSQL primary để duy trì giao dịch và kiểm quyền nhất quán. Bên trong ứng dụng, nguyên tắc **Dependency Inversion** đảo hướng phụ thuộc của tầng truy cập dữ liệu: domain định nghĩa hợp đồng, infrastructure hiện thực hợp đồng. Hướng phụ thuộc mã nguồn là `api → domain ← infrastructure`; `config` lắp ghép các thành phần.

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

*Hình 1. Hướng phụ thuộc mã nguồn. Đường nét đứt `implements` chỉ quan hệ hiện thực interface; khi chạy, service gọi adapter thông qua interface của domain.*

| Tầng | Trách nhiệm và bằng chứng |
| --- | --- |
| API | Nhận HTTP, validate DTO, nhận caller và ánh xạ kết quả/lỗi; không gọi trực tiếp tầng dữ liệu. [Mã nguồn](../../src/main/java/com/diagramio/api/) |
| Domain | Giữ quy tắc nghiệp vụ, phân quyền, phiên bản; khai báo repository, cache port và `TransactionRunner`. Ví dụ: [DiagramService](../../src/main/java/com/diagramio/domain/diagram/DiagramService.java), [DiagramRepository](../../src/main/java/com/diagramio/domain/diagram/DiagramRepository.java). |
| Infrastructure | Hiện thực port, mapping entity, JPA/Hibernate, SQL native, Redis và giao dịch. Ví dụ: [DiagramRepositoryAdapter](../../src/main/java/com/diagramio/infrastructure/diagram/DiagramRepositoryAdapter.java). |
| Config | Lắp ghép service và adapter bằng Spring; cấu hình bảo mật, feature flags và OpenAPI. [Mã nguồn](../../src/main/java/com/diagramio/config/) |

**Kiểm chứng ranh giới bằng ArchUnit.** [ArchitectureTest](../../src/test/java/com/diagramio/ArchitectureTest.java) có bốn quy tắc: domain không phụ thuộc các framework bị cấm (Spring, JPA, Servlet, Hibernate, Micrometer, Lettuce, Resilience4j); domain không phụ thuộc API, infrastructure hoặc config; API không phụ thuộc trực tiếp infrastructure; infrastructure không phụ thuộc API. Đây là kiểm tra dependency tự động, không chỉ dựa trên tên package. Full suite cục bộ gồm 964 test đều đạt ([D.3](report-evidence.md#d3-kiểm-thử-cục-bộ-trước-bàn-giao)); chưa ghi kết quả riêng của lớp này trong báo cáo. Các tối ưu SQL/JSONB vẫn gắn với PostgreSQL ở infrastructure.

**Ví dụ bảo toàn nghiệp vụ — cập nhật và khôi phục sơ đồ.** Khi bật Write Optimization, `DiagramService` kiểm quyền và đối chiếu version qua metadata; adapter thực hiện conditional UPDATE; khi version không còn khớp, lỗi nghiệp vụ được API ánh xạ thành `409 Conflict`. Với restore, `DiagramVersionService` kiểm quyền, dùng `TransactionRunner` đặt ranh giới giao dịch, khóa dòng, lưu snapshot dự phòng rồi áp dụng phiên bản đích trong cùng giao dịch; PostgreSQL sao chép JSONB tại chỗ và cache được xóa sau commit. Cơ chế lưu trữ thay đổi mà quy tắc nghiệp vụ không chuyển xuống controller hoặc phụ thuộc JPA. [DiagramVersionService](../../src/main/java/com/diagramio/domain/version/DiagramVersionService.java) · [TransactionTemplateRunner](../../src/main/java/com/diagramio/infrastructure/TransactionTemplateRunner.java) · [ADR-0016](../adr/0016-postgresql-write-path-optimization.md) · [ADR-0010](../adr/0010-redis-cache-aside-and-after-commit-eviction.md)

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

*Hình 2. Đường xử lý C0 và topology triển khai hiện tại. C0 là baseline tái dựng, chỉ minh họa đường request. C4 Gateway-N của #26 có Gateway và hai JVM với Redis khi bật cờ, nhưng chạy native trên Kaggle, chưa có Export worker. Worker thuộc phần mở rộng #28 sau phiên đo.*

| Thành phần | Vai trò |
| --- | --- |
| Nginx Gateway | Routing, Offloading (gzip), Gatekeeper (cổng truy cập, giới hạn body, chuyển forwarded headers). |
| Hai replica API | Chạy cùng ứng dụng, kiểm quyền và giao dịch theo cùng hợp đồng; không lưu session cục bộ để cân bằng tải. |
| PostgreSQL | Nguồn trạng thái nghiệp vụ; giao dịch, chỉ mục, projection và hàng đợi Export. |
| Redis | Cache-Aside và bộ đếm Rate Limiting dùng chung khi bật cờ; không phải nguồn dữ liệu nghiệp vụ. |
| Export worker | JVM riêng, profile `export-worker`, không mở HTTP; nhận tác vụ qua PostgreSQL. |

[Dockerfile](../../Dockerfile) dùng multi-stage build (Maven đóng gói JAR, JRE chạy ứng dụng), có target API và Export worker, chạy bằng user non-root. [Compose chuẩn](../../docker-compose.yml) định nghĩa **5 service, 6 container**; Gateway publish cổng, app/DB/Redis nằm trong mạng nội bộ. Healthcheck, graceful shutdown và `exec java` hỗ trợ vận hành. Override [dev](../../docker-compose.dev.yml) mở cổng dữ liệu cho phát triển; [prod](../../docker-compose.prod.yml) yêu cầu cấu hình secret. Hướng dẫn chạy: [README dự án](../../README.md#chạy-nhanh).

**Bằng chứng triển khai:** hai image build thành công, cả ba cấu hình Compose hợp lệ; đã khởi động cụm API qua Gateway và xuất OpenAPI HTTP `200`. Chưa xác minh runtime toàn cụm có worker trong cùng lượt bàn giao, hoặc startup production. Đây là bằng chứng hiện trạng, không khẳng định chính xác thời điểm khắc phục từng thiếu sót Phase 1. [D.3](report-evidence.md#d3-kiểm-thử-cục-bộ-trước-bàn-giao)

### 2.3. Từ yêu cầu chất lượng đến quyết định kiến trúc

| Vấn đề / ASR | Chiến thuật kiến trúc (SEI) | Mẫu hoặc cơ chế triển khai | QAS / bằng chứng |
| --- | --- | --- | --- |
| ASR-01/02: JSONB dư thừa, truy vấn chậm | Reduce Computational Overhead; Increase Resource Efficiency | CQRS-lite (read projection), B-tree/GIN, conditional UPDATE và in-DB copy | PERF-01/02; [S1](#34-s1--đường-ghi-và-khôi-phục), [S2](#35-s2--danh-sách-tìm-kiếm-và-lịch-sử) |
| ASR-03: đọc lặp, truyền payload lớn | Maintain Multiple Copies of Data; Revoke Access; Reduce Demand | Cache-Aside, after-commit eviction, ETag/`304`, gzip | PERF-03, SEC-02; [S3](#36-s3--đọc-sơ-đồ-nóng) |
| ASR-04: auth flood, replay và input không hợp lệ | Throttle / Rate Limit; Manage Event Arrival; Validate Input; Detect Intrusion | Redis Rate Limiting (Fixed Window theo endpoint/IP), BCrypt Bulkhead + Load Shedding, Token Family, kiểm tra body/secret | SEC-01/02; [S4](#37-s4--đọc-khi-có-auth-flood), [QAS](#4-đối-chiếu-tám-qas) |
| ASR-05: mất replica, chi phí proxy | Active Redundancy; Removal from Service; Ping/Echo & Monitor | Stateless Replicas, Gateway Routing/Offloading/Gatekeeper, Health Endpoint Monitoring, Graceful Shutdown | AVAIL-01, SCALE-01; [Gateway](#38-gateway-và-chi-phí-thêm-replica), [Failover](#39-failover-redis-fallback-và-drain) |
| ASR-06: khả năng đo và triển khai | Defer Binding; Restrict Dependencies; Encapsulate | Feature Toggle, Ports & Adapters, ArchUnit, Actuator/Prometheus | DEPLOY-01; [D.3](report-evidence.md#d3-kiểm-thử-cục-bộ-trước-bàn-giao) |

Nguồn thuật ngữ và ánh xạ: [đặc tả ADD, ASR và SEI Tactics](README.md). CQRS-lite ở đây là projection dữ liệu đọc trong cùng PostgreSQL, không phải hệ thống CQRS với hai kho dữ liệu độc lập. #28 bổ sung **Introduce Concurrency / Queue-Based Load Leveling** và khả năng Competing Consumers: API trả `202`, worker claim job bằng `FOR UPDATE SKIP LOCKED`. Phép đo S5 thuộc #28 riêng; mã QAS/ASR trực tiếp của ADR-0023 vẫn cần nhóm xác nhận. [ADR-0023](../adr/0023-async-diagram-export-queue.md) · [Kết quả #28](../../benchmarks/issue-28/kaggle-j10eblem/report.md)

### 2.4. Quy trình thiết kế và kiểm chứng

Đặc tả ADD tổ chức Gate M0 (QAS, Feature Flags, CI, Observability, baseline #6), ba Track (dữ liệu, cache/Gateway, bảo mật) rồi Gate Final (#26, #27 và mở rộng #28). [23 ADR](../adr/README.md) lưu bối cảnh, bằng chứng, quyết định, phương án loại, hệ quả và cách kiểm chứng. Feature Flags hỗ trợ đo ablation trên cùng bản build; Actuator/Prometheus cung cấp health probes, HTTP histogram và metrics để giải thích kết quả. Các hiện vật này cho phép truy vết từ yêu cầu tới thiết kế, triển khai và đánh giá.

## 3. Đánh giá thực nghiệm Before/After

**Môi trường:** benchmark #26, phiên `20261212T093045Z`, commit `63c436a`, Kaggle CPU 4 vCPU/31 GiB RAM; PostgreSQL 16.16, Redis 7.0.15, Nginx 1.24.0 và k6 2.4.0 chạy native trên cùng host. Ma trận gồm 28 lượt chính (7 cấu hình × 4 kịch bản, mỗi lượt 60 giây) và một lượt failover riêng. C0 là đối chứng tái dựng trên cùng mã nguồn và phiên đo, không đồng nhất với Phase 1 nguyên bản. [Báo cáo #26](final-benchmark-issue-26.md) · [Phương pháp chi tiết](report-evidence.md#a-phương-pháp-và-quy-ước-tính)

| Cấu hình | Nhóm thay đổi so với trước |
| --- | --- |
| C0 | Một JVM, tám cờ OFF, chỉ mục baseline tái dựng. |
| C1 | Write Optimization, List Projection, chỉ mục V4/V5. |
| C2 | Thêm Redis cache sơ đồ/share token, ETag và gzip tại app. |
| C3 | Thêm Rate Limiting và BCrypt Bulkhead. |
| C4 Direct / Gateway-1 / Gateway-N | Direct giống C3 (lượt đo riêng); Gateway thêm Nginx, chuyển gzip ra biên, lần lượt 1 và 2 JVM. |

| Kịch bản | Workload và tải đích |
| --- | --- |
| S1 | Ghi/snapshot/restore và chia sẻ, closed model, 4 VU. |
| S2 | Danh sách và tìm kiếm sử dụng trang đầu với `size=20`; lịch sử phiên bản không phân trang. Open model, 20 vòng/s. |
| S3 | Đọc nóng qua share token, open model, 25 vòng/s. |
| S4 | Luồng GET hợp lệ 12 vòng/s + auth flood 18 vòng/s. |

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

Đơn vị p95 là ms; RPS là HTTP request/giây, gồm cả phản hồi từ chối và có thể gồm setup. S1 là tải đóng nên vòng nhanh hơn phát được nhiều request hơn; RPS S2–S4 chủ yếu phản ánh điểm tải đã thử, không phải công suất tối đa. p95 S4 trong bảng/biểu đồ là **HTTP tổng thể**; `legit_p95_ms` được phân tích riêng tại mục 3.7. [Quy ước tính](report-evidence.md#a5-chỉ-số-và-quy-ước-tính-toán)

### 3.3. Dropped iterations và mã phản hồi

C0 bỏ 173 vòng S2 và 380 vòng S4 (281 legit, 99 flood); 26 lượt còn lại không bỏ vòng. Cả 28 lượt ghi 0 HTTP `500` và 0 lỗi transport/gateway được theo dõi (mã 0, 502, 504). `429` là từ chối dự kiến, không phải lỗi máy chủ. Chưa có đủ kết quả chi tiết mọi k6 checks để kết luận toàn bộ request thỏa các assertion. [Summary](../../benchmarks/final/20261212T093045Z/summary.csv) · [Phân bố status C3/S4](../../benchmarks/final/20261212T093045Z/C3/S4/run-1/http-status-by-scenario.json)

### 3.4. S1 — Đường ghi và khôi phục

**Write Optimization:** cập nhật có điều kiện theo version và sao chép JSONB trực tiếp trong PostgreSQL, giảm việc truyền dữ liệu qua JVM.

![S1 — RPS và p95 HTTP theo bảy cấu hình](report-assets/s1-before-after.png)

Nhận xét:

- C0 → C1: RPS tăng 53,16%, p95 giảm 35,02%.
- Số câu SQL/vòng giảm từ 23,114 xuống 21,151; kiểm thử riêng PUT giảm từ 3 xuống 2 câu SQL.
- Kết quả phản ánh hiệu quả tổng hợp của C1, chưa đo riêng lượng dữ liệu truyền qua JDBC và CPU serialization.

[ADR-0016](../adr/0016-postgresql-write-path-optimization.md) · [Số liệu chi tiết](report-evidence.md#b2-nguồn-số-liệu-s1s4-và-kết-quả-fixture)

### 3.5. S2 — Danh sách, tìm kiếm và lịch sử

**CQRS-lite / Read Model Projection + Index Table:** chỉ lấy metadata cần thiết, dùng B-tree cho lọc/sắp xếp và GIN `pg_trgm` cho tìm kiếm tiêu đề.

![S2 — RPS và p95 HTTP theo bảy cấu hình; p95 dùng trục log](report-assets/s2-before-after.png)

Nhận xét:

- C0 → C1: p95 giảm từ 3.975,05 xuống 11,71 ms (99,71%).
- Dropped iterations giảm từ 173 xuống 0; số câu SQL/GET giảm từ 3,455 xuống 2,150.
- Kiểm thử riêng xác nhận hiệu quả của projection và index. Chưa có execution plan đầy đủ trên dữ liệu #26 và chưa đo lịch sử có phân trang.

[ADR-0004](../adr/0004-cqrs-lite-diagram-list-projection.md) · [ADR-0007](../adr/0007-btree-indexes-for-diagram-lists-and-shares.md) · [ADR-0008](../adr/0008-pg-trgm-gin-index-for-title-search.md) · [Số liệu chi tiết](report-evidence.md#b2-nguồn-số-liệu-s1s4-và-kết-quả-fixture)

### 3.6. S3 — Đọc sơ đồ nóng

**Cache-Aside + ETag + Gzip:** sử dụng Redis để giảm truy vấn lặp, trả `304` khi nội dung không đổi sau khi kiểm quyền và nén phản hồi JSON lớn.

![S3 — RPS và p95 HTTP theo bảy cấu hình](report-assets/s3-before-after.png)

Nhận xét:

- Ở C2, cache hit đạt 99% cho cả cache sơ đồ và share token. Tổng SQL calls giảm từ 3.003 xuống 33 so với C0.
- Ghi nhận 1.199 phản hồi `304`, lượng dữ liệu HTTP nhận giảm 83,27% so với C0. Kiểm thử gzip riêng giảm 96,40% kích thước body.
- C0 → C2: p95 giảm 35,45%, chưa đạt mục tiêu 50%. p95 nội bộ của `304` nằm trong khoảng (22,37; 27,96] ms, vượt ngưỡng 15 ms.
- RSS Redis tăng từ 12,97 lên 35,98 MiB (C1 → C2).

[ADR-0010](../adr/0010-redis-cache-aside-and-after-commit-eviction.md) · [ADR-0011](../adr/0011-redis-share-token-cache-and-immediate-revocation.md) · [ADR-0012](../adr/0012-http-etag-conditional-requests.md) · [ADR-0013](../adr/0013-http-gzip-compression.md) · [Số liệu chi tiết](report-evidence.md#b2-nguồn-số-liệu-s1s4-và-kết-quả-fixture)

### 3.7. S4 — Đọc khi có auth flood

**Rate Limiting + Bulkhead / Load Shedding:** giới hạn yêu cầu xác thực theo IP và endpoint, giới hạn số phép BCrypt chạy đồng thời và giữ nguyên BCrypt strength 10.

![S4 — RPS và p95 HTTP tổng thể theo bảy cấu hình; p95 dùng trục log](report-assets/s4-before-after.png)

Nhận xét:

- C0 → C3: p95 luồng đọc hợp lệ giảm từ 5.681,45 xuống 32,94 ms (99,42%).
- C3 phục vụ thành công 721 yêu cầu đọc hợp lệ; 1.021/1.080 yêu cầu flood nhận `429` (94,54%), không có dropped iterations.
- C2 → C3: SQL calls giảm 64,22%, CPU JVM trung bình giảm 24,58%.
- Chưa ghi nhận `503` do Bulkhead bão hòa và chưa kiểm chứng luồng ghi hợp lệ dưới auth flood.

[ADR-0017](../adr/0017-redis-distributed-auth-rate-limiting.md) · [ADR-0018](../adr/0018-bcrypt-bulkhead-load-shedding.md) · [Số liệu chi tiết](report-evidence.md#b2-nguồn-số-liệu-s1s4-và-kết-quả-fixture)

### 3.8. Gateway và chi phí thêm replica

Ngưỡng overhead cho từng p50/p95 là mức tăng **≤5 ms hoặc ≤10%**. Direct và Gateway-1 chạy một JVM; Gateway-N hai JVM cùng host. Gateway chuyển gzip từ app ra Nginx nên đây là so sánh đầu cuối của hai cấu hình, không phải chi phí proxy thuần.

| Cặp đối chứng | Các phân vị không đạt ngưỡng |
| --- | --- |
| Direct → Gateway-1 | p50/p95 S3 và p95 S4. |
| Direct → Gateway-N | p50/p95 S1, p50/p95 S3 và p95 S4. |

S3 Direct→Gateway-1 giảm `data_received` 96,45% nhưng p95 tăng 14,28 ms (43,78%). Gateway-1→Gateway-N giữ 25,01 RPS, RSS JVM tăng 781,76→1.244,30 MiB (+59,17%); chưa chứng minh scale-out tăng công suất trên nhiều máy. [Bảng overhead và tài nguyên](report-evidence.md#b3-gateway-và-tài-nguyên-tiến-trình) · [ADR-0015](../adr/0015-nginx-api-gateway-routing-offloading-gatekeeper.md)

### 3.9. Failover, Redis fallback và drain

**Active Redundancy / Health Endpoint Monitoring.** Lượt S3 dừng một JVM bằng SIGTERM native: 1.500 request đều trả `200`/`304`, 0 dropped iterations, 30/30 probe readiness `UP`, 972 phản hồi từ mẫu đầu tiên chỉ còn một JVM. Mốc 1,012 s là lần probe đầu tiên thấy JVM đã thoát, không phải thời gian chuyển mạch chính xác. Phép thử Docker lịch sử phục hồi HTTP `200` sau 2.304 ms. Redis vẫn hoạt động ở lượt #26; fallback và fail-open đã có mã/test fixture nhưng chưa đo outage dưới tải, thời gian drain cũng chưa đo. [Failover #26](final-benchmark-issue-26.md#failover-c4-gateway-n) · [Timeline và cấu hình](report-evidence.md#b4-failover-redis-fallback-và-graceful-shutdown)

### 3.10. S5 — Xuất sơ đồ bất đồng bộ

**Queue-Based Load Leveling:** API đưa tác vụ xuất vào hàng đợi PostgreSQL và trả `202 Accepted`. Worker xử lý JSON, SVG và PNG trên JVM riêng.

Benchmark trên Kaggle CPU 4 vCPU, tải 8 vòng đọc/sửa mỗi giây trong 60 giây mỗi lượt.

| Chỉ số | Đối chứng | Có tải xuất |
| --- | ---: | ---: |
| p95 đọc (ms) | 9,76 | 7,12 |
| p95 sửa (ms) | 22,37 | 19,18 |
| Tỷ lệ đọc/sửa thành công | 100% | 100% |
| Dropped iterations | 0 | 0 |

Nhận xét:

- Cả 39 tác vụ xuất đều hoàn tất và tải được.
- Cặp đo Kaggle đạt mục tiêu p95 đọc/sửa không tăng quá 20%.
- Phép đo Windows chưa đạt mục tiêu: p95 đọc và sửa đều tăng. API và worker vẫn cạnh tranh tài nguyên khi chạy chung máy.

S5 thuộc benchmark #28 riêng, trên nền commit `6ce3494`, không thuộc ma trận C0–C4 của #26.

[ADR-0023](../adr/0023-async-diagram-export-queue.md) · [Kết quả benchmark #28](../../benchmarks/issue-28/kaggle-j10eblem/report.md)

## 4. Đối chiếu tám QAS

Đánh giá theo hợp đồng [QAS Phase 2](README.md), trên từng ngưỡng và phạm vi bằng chứng. Một tiêu chí bắt buộc đã xác định trượt ngưỡng dẫn tới kết luận Chưa đạt mục tiêu; thiếu bằng chứng không được coi là đã đạt. Bảng dưới tóm tắt tiêu chí quyết định, toàn bộ 46 đánh giá được giữ tại [phụ lục C](report-evidence.md#c-đánh-giá-chi-tiết-từng-tiêu-chí-qas).

| QAS | Mục tiêu chính | Bằng chứng và khoảng trống | Kết luận |
| --- | --- | --- | --- |
| [QAS-PERF-01](report-evidence.md#qas-perf-01--hiệu-năng-đường-ghi) | RPS/p95 cải thiện; byte JDBC giảm ≥50%, CPU serialization ≥30%; giữ bất biến | S1 +53,16% RPS, −35,02% p95; PUT fixture 3→2 SQL; thiếu đo JDBC, serialization và bất biến đầy đủ dưới tải. | Đạt một phần |
| [QAS-PERF-02](report-evidence.md#qas-perf-02--hiệu-năng-danh-sách-tìm-kiếm-và-lịch-sử) | p95 giảm ≥60%; danh sách ≤2 SQL, không đọc `data`; plan dùng index | S2 −99,71% p95, fixture 2 SQL/0 đọc `data`; chưa đủ plan dataset #26 và đo lịch sử phân trang. | Đạt một phần |
| [QAS-PERF-03](report-evidence.md#qas-perf-03--hiệu-năng-đọc-sơ-đồ-nóng) | Hit từng cache ≥80%, SELECT giảm ≥80%, gzip ≥65%, p95 `304` <15 ms và p95 S3 giảm ≥50% | Hit 99,00%, gzip fixture −96,40%; chưa tách SELECT, p95 `304` (22,37; 27,96] ms, p95 S3 giảm 35,45%. | Chưa đạt mục tiêu |
| [QAS-SEC-01](report-evidence.md#qas-sec-01--bảo-vệ-dịch-vụ-khi-tranh-chấp-tài-nguyên) | `429`/`503` đúng hợp đồng, không `500`, bảo vệ đọc/ghi hợp lệ | 1.021 flood nhận `429`; legit p95 32,94 ms ở C3; chưa kích hoạt shedding, chưa đo ghi và đủ header/body dưới tải. | Đạt một phần |
| [QAS-SEC-02](report-evidence.md#qas-sec-02--thu-hồi-quyền-replay-và-phòng-thủ-chiều-sâu) | Thu hồi/hạ quyền tức thì, chặn replay và toàn HTTP body >2 MB bằng `413`, kiểm tra mật khẩu/secret | Có token family, validator, fixture thu hồi; trần HTTP thực tế 3 MiB, riêng `data` >2 MiB trả `400` dưới trần. Cần kiểm chứng hai JVM và production. | Chưa đạt mục tiêu |
| [QAS-AVAIL-01](report-evidence.md#qas-avail-01--failover-và-redis-fallback) | Chuyển mạch ≤5 s, drain ≤30 s, lỗi ≤0,5%; Redis fallback <100 ms | Failover 1.500 phản hồi hợp lệ; 30/30 probe UP; chưa đo chính xác chuyển mạch, drain và Redis outage. | Đạt một phần |
| [QAS-SCALE-01](report-evidence.md#qas-scale-01--gatekeeper-và-gateway-overhead) | Cô lập cổng dữ liệu, E2E qua Gateway, từng p50/p95 tăng ≤5 ms hoặc ≤10% | Có topology, E2E lịch sử; p95 S3 Direct→G1 +14,28 ms/+43,78% và các trường hợp trượt khác; E2E cục bộ không qua Gateway. | Chưa đạt mục tiêu |
| [QAS-DEPLOY-01](report-evidence.md#qas-deploy-01--feature-flags-observability-và-ci) | Tám cờ OFF tái lập C0, Phase 1 E2E 100%, observability và CI xanh | 964/964 full suite; 269/269 nhóm E2E OFF; build API/worker và Compose hợp lệ. Chưa tái lập đúng C0, kiểm chứng telemetry đầy đủ và CI tại SHA nghiệm thu. | Đạt một phần |

## 5. Trade-offs, hạn chế và hướng cải tiến

### 5.1. Chi phí của các quyết định kiến trúc

| Quyết định | Lợi ích và đánh đổi |
| --- | --- |
| Monolith phân tầng + adapter | Giữ restore trong một giao dịch và nghiệp vụ độc lập framework; các module vẫn chia sẻ JVM, pool DB và vòng đời triển khai. SQL native tăng phụ thuộc PostgreSQL. |
| Projection + B-tree/GIN | S2 giảm mạnh p95 và SQL. Chỉ mục tốn dung lượng, công duy trì khi ghi; chưa đo riêng chi phí ghi/WAL của V4/V5. Pagination offset sâu và COUNT vẫn có chi phí. |
| Cache-Aside + ETag/gzip | S3 giảm truy vấn và byte; Redis RSS tăng 12,97→35,98 MiB (C1→C2, +177,39% theo mẫu gốc). Eviction lỗi sau commit có thể giữ quyền cũ; TTL 300 s không thay thế yêu cầu thu hồi tức thì. |
| Rate Limiting + Bulkhead | Giảm cạnh tranh CPU trong S4 nhưng `429`/`503` có thể ảnh hưởng người dùng hợp lệ. IP chung NAT chia sẻ hạn mức; fail-open tăng rủi ro khi Redis lỗi. Chưa có shedding thực đo S4. |
| Gateway + replica | Failover một JVM có bằng chứng; thêm proxy và replica tăng chi phí độ trễ/tài nguyên ở một số workload. PostgreSQL, Gateway và host vẫn là thành phần dùng chung. |
| Feature Flags, observability, worker | Cho phép đo và điều khiển chiến thuật; tăng tổ hợp cấu hình cần test. Export worker tách luồng HTTP nhưng chia sẻ PostgreSQL, cần đánh giá tải DB; #28 có phép đo riêng. |

[Trade-offs theo từng ADR và kế hoạch kiểm chứng](report-evidence.md#e-trade-offs-và-kế-hoạch-kiểm-chứng)

### 5.2. Phương án đã cân nhắc

| Phương án | Lý do chưa chọn |
| --- | --- |
| Microservices | Tách miền có thể mở rộng độc lập, nhưng tăng giao tiếp mạng và độ phức tạp bảo toàn kiểm quyền, giao dịch restore; chưa có nhu cầu đủ lớn so với ngân sách 4 vCPU. |
| Event Sourcing | Có lợi cho audit/replay, nhưng API hiện lưu toàn trạng thái và snapshot; projection bất đồng bộ làm phức tạp đọc sau ghi, restore và ETag. |
| Database Sharding | Phân tán tải ghi, nhưng truy vấn danh sách public, theo chủ và share token khó chọn shard; chưa có bằng chứng primary đã đạt giới hạn sau tối ưu. |
| Sidecar | Hữu ích cho chính sách theo workload; trên một host và runtime Java đồng nhất, thêm proxy mỗi replica làm tăng tiến trình, chặng gọi và tài nguyên. |

[ADR-0001 — phương án và lý do lựa chọn](../adr/0001-layered-modular-monolith-api-gateway-shared-redis.md). Điều kiện xem xét lại từng phương án được lưu ở [phụ lục E](report-evidence.md#e-trade-offs-và-kế-hoạch-kiểm-chứng).

### 5.3. Giới hạn thực nghiệm và hướng cải tiến

Kết quả #26 chỉ có một lượt cho mỗi cấu hình–kịch bản; k6 chia sẻ CPU với hệ thống và có dấu hiệu bão hòa ở một số lượt S1. C0→C1 và Direct→Gateway thay đồng thời nhiều yếu tố. Chưa chạy lại đầy đủ S1–S4 trên mã nguồn sau #28. Không suy diễn các kết quả này thành giới hạn công suất hay hiệu quả scale-out nhiều máy.

| Ưu tiên | Hướng cải tiến và phép kiểm chứng |
| --- | --- |
| 1 — Tính đúng đắn và nghiệm thu | Kiểm thử revoke/downgrade qua hai JVM kể cả eviction lỗi; thống nhất trần toàn HTTP body; đo failover, drain và Redis outage; xác nhận CI, startup production và E2E qua Gateway tại SHA nghiệm thu. |
| 1 — Độ tin cậy thực nghiệm | Lặp mỗi cấu hình–kịch bản, tách tài nguyên phát tải, lưu dữ liệu thô và cấu hình hiệu lực; đo lại tại SHA nghiệm thu khi cần đối chiếu. |
| 2 — Hiệu năng và bảo mật | Phân rã latency `304`; tách riêng tác động của proxy khỏi nén; bổ sung luồng ghi hợp lệ và ca Bulkhead bão hòa. |
| 3 — Giải thích chi phí | Đo byte JDBC, CPU serialization, chi phí ghi/WAL và kích thước từng chỉ mục. |

[Giới hạn phương pháp](report-evidence.md#a6-giới-hạn-của-phiên-đo) · [Kế hoạch chi tiết và ngưỡng](report-evidence.md#e-trade-offs-và-kế-hoạch-kiểm-chứng)

## 6. Kết luận và bàn giao

Trong Phase 2, nhóm giữ kiến trúc Layered Modular Monolith, tách biệt nghiệp vụ khỏi hạ tầng và hoàn thiện việc đóng gói ứng dụng bằng Docker.

Kết quả thực nghiệm cho thấy projection, chỉ mục, cache và Rate Limiting cải thiện đáng kể hiệu năng của các kịch bản đã đo. Gateway cùng hai bản sao ứng dụng giúp duy trì dịch vụ khi một JVM dừng.

Hệ thống vẫn cần cải thiện độ trễ đọc nóng, giới hạn HTTP body và chi phí Gateway để đáp ứng đầy đủ các QAS đã đặt ra.

| Hạng mục | Kết quả kiểm chứng cục bộ |
| --- | --- |
| Full test suite | 964/964 test đạt. |
| E2E với tám thuộc tính JVM đặt `false` | 269/269 test đạt, gọi trực tiếp ứng dụng. |
| OpenAPI | Test hồi quy 1/1 đạt; snapshot khớp YAML sinh từ runtime. |
| Docker | Build thành công image API và Export worker. |
| Docker Compose | Cấu hình chuẩn, dev và prod đều hợp lệ. |
| ADR | 23 ADR Accepted theo quy ước nhóm; metadata ADR-0023 còn cần xác nhận. |

Các lượt kiểm thử được thống kê riêng vì có ca trùng nhau. Kiểm thử cục bộ ngày 15/12/2026 sử dụng working tree trên nền commit `e012f84` cùng các thay đổi Issue #27.

CI tại commit nghiệm thu, startup production và runtime toàn cụm có worker vẫn cần được kiểm chứng riêng.

[Báo cáo kiểm thử cục bộ](report-evidence.md#d3-kiểm-thử-cục-bộ-trước-bàn-giao) · [README](../../README.md) · [OpenAPI](../openapi.yaml) · [ADR index](../adr/README.md)
