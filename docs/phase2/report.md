# Báo cáo đánh giá kiến trúc DiagramIO — Phase 2

## Tóm tắt kết quả

DiagramIO là backend REST API quản lý sơ đồ UML/ERD, lịch sử phiên bản và chia sẻ theo quyền. Phase 2 tập trung giải quyết bốn nhóm nút thắt cốt lõi khi sơ đồ JSONB phình lớn tới 2 MB: truy vấn/ghi dữ liệu nặng, đọc lặp sơ đồ nóng, tranh chấp CPU do BCrypt auth flood và điểm lỗi đơn của triển khai single-instance. Nhóm giữ **Layered Modular Monolith**, tách nghiệp vụ khỏi hạ tầng qua Ports & Adapters (kiểm chứng tự động bằng ArchUnit), kết hợp Nginx Gateway, PostgreSQL và Redis dùng chung.

| Kịch bản | Cặp đối chứng #26 | Kết quả nổi bật |
| --- | --- | --- |
| S1 — Ghi và khôi phục | C0 → C1 | RPS **51,02 → 78,14** (+53,16%); p95 **189,09 → 122,88 ms** (−35,02%). |
| S2 — Danh sách và tìm kiếm | C0 → C1 | p95 **3.975,05 → 11,71 ms** (−99,71%); dropped iterations `173 → 0`. |
| S3 — Đọc sơ đồ nóng | C0 → C2 | Cache hit **99,00%** cho mỗi cache; SQL calls `3.003 → 33`; p95 **−35,45%** (chưa chạm ngưỡng 50%). |
| S4 — Đọc khi có auth flood | C0 → C3 | p95 luồng đọc hợp lệ **5.681,45 → 32,94 ms** (−99,42%); `1.021/1.080` request flood nhận `429`. |

Trong phép thử failover S3, dừng một JVM đang nhận tải vẫn duy trì **1.500/1.500** phản hồi `200`/`304` với `0` dropped iterations. Phép thử mở rộng S5 (Async Export) hoàn tất **39/39** tác vụ xuất trên worker riêng mà không kéo p95 đọc/sửa vượt ngưỡng +20%. Các mục tiêu chưa đạt ngưỡng tập trung ở độ trễ đọc nóng S3 (`QAS-PERF-03`) và chi phí biên của Nginx Gateway (`QAS-SCALE-01`); chi tiết đối chiếu nằm tại [mục 4](#4-đối-chiếu-tám-qas).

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

Nhóm áp dụng phương pháp **Attribute-Driven Design (ADD)**: từ các yêu cầu trọng yếu về kiến trúc (ASR) xác định các kịch bản thuộc tính chất lượng (QAS), chọn chiến thuật và mẫu kiến trúc, sau đó đánh giá bằng thực nghiệm. Sáu ASR và tám QAS được định nghĩa trong [đặc tả Phase 2](README.md); các quyết định và phương án thay thế được ghi trong [23 ADR](../adr/README.md).

**Ràng buộc phải bảo toàn.** Phase 2 giữ nguyên hợp đồng `/api/v1`, ranh giới ba tầng, xác thực tập trung qua `Caller` và `DiagramAccess`, optimistic locking (`409 Conflict`), snapshot bất biến, restore nguyên tử và hiệu lực thu hồi/hạ quyền link ngay từ request kế tiếp trên mọi replica.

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

**Kiểm chứng ranh giới bằng ArchUnit.** [ArchitectureTest](../../src/test/java/com/diagramio/ArchitectureTest.java) khóa bốn quy tắc tự động trong toàn bộ test suite (964/964 tests đạt, [D.3](report-evidence.md#d3-kiểm-thử-cục-bộ-trước-bàn-giao)): domain không phụ thuộc framework bị cấm (Spring, JPA, Servlet, Hibernate, Micrometer, Lettuce, Resilience4j); domain không phụ thuộc API, infrastructure hoặc config; API không phụ thuộc trực tiếp infrastructure; infrastructure không phụ thuộc API. Các tối ưu SQL/JSONB được cô lập hoàn toàn trong infrastructure.

**Ví dụ bảo toàn nghiệp vụ — cập nhật và khôi phục sơ đồ.** Khi bật Write Optimization, `DiagramService` kiểm quyền và đối chiếu version qua metadata; adapter thực hiện conditional `UPDATE`; khi version lệch, lỗi nghiệp vụ được API ánh xạ thành `409 Conflict`. Với restore, `DiagramVersionService` dùng `TransactionRunner` đặt ranh giới giao dịch, khóa dòng, lưu snapshot dự phòng rồi áp dụng phiên bản đích trong cùng giao dịch; PostgreSQL sao chép JSONB tại chỗ và cache chỉ bị xóa sau commit. [DiagramVersionService](../../src/main/java/com/diagramio/domain/version/DiagramVersionService.java) · [TransactionTemplateRunner](../../src/main/java/com/diagramio/infrastructure/TransactionTemplateRunner.java) · [ADR-0016](../adr/0016-postgresql-write-path-optimization.md) · [ADR-0010](../adr/0010-redis-cache-aside-and-after-commit-eviction.md)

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

*Hình 2. Đường xử lý C0 và topology triển khai bàn giao. Cụm C4 Gateway-N trong phiên đo #26 chạy Nginx + 2 JVM + Redis native trên Kaggle; Export worker (#28) là phần mở rộng chạy JVM riêng.*

| Thành phần | Vai trò |
| --- | --- |
| Nginx Gateway | Routing, Offloading (gzip), Gatekeeper (cổng truy cập, giới hạn body, chuyển forwarded headers). |
| Hai replica API | Chạy cùng ứng dụng, kiểm quyền và giao dịch theo cùng hợp đồng; không lưu session cục bộ để cân bằng tải. |
| PostgreSQL | Nguồn trạng thái nghiệp vụ; giao dịch, chỉ mục, projection và hàng đợi Export. |
| Redis | Cache-Aside và bộ đếm Rate Limiting dùng chung khi bật cờ; không phải nguồn dữ liệu nghiệp vụ. |
| Export worker | JVM riêng, profile `export-worker`, không mở HTTP; nhận tác vụ qua PostgreSQL. |

[Dockerfile](../../Dockerfile) dùng multi-stage build (Maven đóng gói JAR, JRE chạy ứng dụng) với target API và Export worker, chạy bằng user non-root. [Compose chuẩn](../../docker-compose.yml) định nghĩa **5 service, 6 container**; chỉ Gateway publish cổng, app/DB/Redis nằm trong mạng nội bộ. Hai image build thành công, cả ba cấu hình Compose (`default`, `dev`, `prod`) hợp lệ và cụm API qua Gateway xuất OpenAPI HTTP `200` ([D.3](report-evidence.md#d3-kiểm-thử-cục-bộ-trước-bàn-giao)).

### 2.3. Từ yêu cầu chất lượng đến quyết định kiến trúc

| Vấn đề / ASR | Chiến thuật kiến trúc (SEI) | Mẫu hoặc cơ chế triển khai | QAS / bằng chứng |
| --- | --- | --- | --- |
| ASR-01/02: JSONB dư thừa, truy vấn chậm | Reduce Computational Overhead; Increase Resource Efficiency | CQRS-lite (read projection), B-tree/GIN, conditional UPDATE và in-DB copy | PERF-01/02; [S1](#34-s1--đường-ghi-và-khôi-phục), [S2](#35-s2--danh-sách-tìm-kiếm-và-lịch-sử) |
| ASR-03: đọc lặp, truyền payload lớn | Maintain Multiple Copies of Data; Revoke Access; Reduce Demand | Cache-Aside, after-commit eviction, ETag/`304`, gzip | PERF-03, SEC-02; [S3](#36-s3--đọc-sơ-đồ-nóng) |
| ASR-04: auth flood, replay và input không hợp lệ | Throttle / Rate Limit; Manage Event Arrival; Validate Input; Detect Intrusion | Redis Rate Limiting (Fixed Window theo endpoint/IP), BCrypt Bulkhead + Load Shedding, Token Family, kiểm tra body/secret | SEC-01/02; [S4](#37-s4--đọc-khi-có-auth-flood), [QAS](#4-đối-chiếu-tám-qas) |
| ASR-05: mất replica, chi phí proxy | Active Redundancy; Removal from Service; Ping/Echo & Monitor | Stateless Replicas, Gateway Routing/Offloading/Gatekeeper, Health Endpoint Monitoring, Graceful Shutdown | AVAIL-01, SCALE-01; [Gateway](#38-gateway-và-chi-phí-thêm-replica), [Failover](#39-failover-redis-fallback-và-drain) |
| ASR-06: khả năng đo và triển khai | Defer Binding; Restrict Dependencies; Encapsulate | Feature Toggle, Ports & Adapters, ArchUnit, Actuator/Prometheus | DEPLOY-01; [D.3](report-evidence.md#d3-kiểm-thử-cục-bộ-trước-bàn-giao) |

Nguồn thuật ngữ và ánh xạ: [đặc tả ADD, ASR và SEI Tactics](README.md). CQRS-lite là projection dữ liệu đọc trong cùng PostgreSQL, không phải hai kho dữ liệu độc lập. `#28` bổ sung **Introduce Concurrency / Queue-Based Load Leveling** (API trả `202`, worker claim job bằng `FOR UPDATE SKIP LOCKED`, [ADR-0023](../adr/0023-async-diagram-export-queue.md)).

### 2.4. Quy trình thiết kế và kiểm chứng

Đặc tả ADD tổ chức Gate M0 (QAS, Feature Flags, CI, Observability, baseline `#6`), ba Track song song (Dữ liệu, Cache/Gateway, Bảo mật) rồi Gate Final (`#26`, `#27` và mở rộng `#28`). [23 ADR](../adr/README.md) lưu bối cảnh, bằng chứng, quyết định, phương án loại (gồm cả quyết định giữ nguyên C0 ở [ADR-0022](../adr/0022-retain-raw-json-serialization.md)), hệ quả và cách kiểm chứng. Feature Flags cho phép đo Ablation trên cùng bản build; Actuator/Prometheus xuất metrics giải thích kết quả.

## 3. Đánh giá thực nghiệm Before/After

> **Phạm vi và mốc dữ liệu thực nghiệm:** Toàn bộ ma trận S1–S4 và failover (`#26`, phiên `20261212T093045Z`, 28 lượt chính × 60 giây) được đo chốt tại commit `63c436a` trên **Kaggle CPU 4 vCPU / 31 GiB RAM** (PostgreSQL 16.16, Redis 7.0.15, Nginx 1.24.0, k6 2.4.0 chạy native trên cùng host; C0 là đối chứng tái dựng trong cùng phiên đo). Phần mở rộng S5 Async Export (`#28`) đo độc lập tại `6ce3494` trên cùng cấu hình Kaggle CPU với worker chạy JVM riêng, không thay đổi critical path của S1–S4. Bản bàn giao (`e012f84` + `#27`) chỉ hoàn thiện tài liệu và kiểm thử cục bộ (964/964 tests). [Báo cáo #26](final-benchmark-issue-26.md) · [Phương pháp chi tiết](report-evidence.md#a-phương-pháp-và-quy-ước-tính)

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
| S2 | Danh sách và tìm kiếm trang đầu (`size=20`); lịch sử phiên bản không phân trang. Open model, 20 vòng/s. |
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

C0 bỏ 173 vòng S2 và 380 vòng S4 (281 legit, 99 flood); 26 lượt còn lại không bỏ vòng. Cả 28 lượt ghi `0` HTTP `500` và `0` lỗi transport/gateway được theo dõi (mã `0`, `502`, `504`). `429` là từ chối dự kiến, không phải lỗi máy chủ. [Summary](../../benchmarks/final/20261212T093045Z/summary.csv) · [Phân bố status C3/S4](../../benchmarks/final/20261212T093045Z/C3/S4/run-1/http-status-by-scenario.json)

### 3.4. S1 — Đường ghi và khôi phục

**Write Optimization:** cập nhật có điều kiện theo version và sao chép JSONB trực tiếp trong PostgreSQL, giảm việc truyền dữ liệu qua JVM.

![S1 — RPS và p95 HTTP theo bảy cấu hình](report-assets/s1-before-after.png)

Nhận xét:

- C0 → C1: RPS tăng **53,16%**, p95 giảm **35,02%**.
- Số câu SQL/vòng giảm từ `23,114` xuống `21,151`; kiểm thử riêng PUT giảm từ `3` xuống `2` câu SQL.
- Kết quả phản ánh hiệu quả tổng hợp của C1; chưa đo tách riêng byte JDBC và CPU serialization.

[ADR-0016](../adr/0016-postgresql-write-path-optimization.md) · [Số liệu chi tiết](report-evidence.md#b2-nguồn-số-liệu-s1s4-và-kết-quả-fixture)

### 3.5. S2 — Danh sách, tìm kiếm và lịch sử

**CQRS-lite / Read Model Projection + Index Table:** chỉ lấy metadata cần thiết, dùng B-tree cho lọc/sắp xếp và GIN `pg_trgm` cho tìm kiếm tiêu đề.

![S2 — RPS và p95 HTTP theo bảy cấu hình; p95 dùng trục log](report-assets/s2-before-after.png)

Nhận xét:

- C0 → C1: p95 giảm từ **3.975,05 xuống 11,71 ms** (**−99,71%**).
- Dropped iterations giảm từ **173 xuống 0**; số câu SQL/GET giảm từ `3,455` xuống `2,150`.
- Kiểm thử fixture xác nhận hiệu quả của projection và index; chưa thu thập `EXPLAIN ANALYZE` đầy đủ trên dataset `#26` và chưa đo lịch sử có phân trang.

[ADR-0004](../adr/0004-cqrs-lite-diagram-list-projection.md) · [ADR-0007](../adr/0007-btree-indexes-for-diagram-lists-and-shares.md) · [ADR-0008](../adr/0008-pg-trgm-gin-index-for-title-search.md) · [Số liệu chi tiết](report-evidence.md#b2-nguồn-số-liệu-s1s4-và-kết-quả-fixture)

### 3.6. S3 — Đọc sơ đồ nóng

**Cache-Aside + ETag + Gzip:** sử dụng Redis để giảm truy vấn lặp, trả `304` khi nội dung không đổi sau khi kiểm quyền và nén phản hồi JSON lớn.

![S3 — RPS và p95 HTTP theo bảy cấu hình](report-assets/s3-before-after.png)

Nhận xét:

- Ở C2, cache hit đạt **99,00%** cho cả cache sơ đồ và share token. Tổng SQL calls giảm từ **3.003 xuống 33** (−98,90%) so với C0.
- Ghi nhận `1.199` phản hồi `304`, lượng dữ liệu HTTP nhận giảm **83,27%** so với C0. Kiểm thử gzip riêng giảm **96,40%** kích thước body.
- C0 → C2: p95 giảm **35,45%**, chưa đạt mục tiêu 50%; p95 nội bộ của `304` nằm trong `(22,37; 27,96]` ms (vượt ngưỡng 15 ms) do nút thắt chuyển từ PostgreSQL sang CPU xử lý HTTP/mạng loopback trên cùng host 4 vCPU.
- RSS Redis tăng từ `12,97` lên `35,98` MiB (C1 → C2).

[ADR-0010](../adr/0010-redis-cache-aside-and-after-commit-eviction.md) · [ADR-0011](../adr/0011-redis-share-token-cache-and-immediate-revocation.md) · [ADR-0012](../adr/0012-http-etag-conditional-requests.md) · [ADR-0013](../adr/0013-http-gzip-compression.md) · [Số liệu chi tiết](report-evidence.md#b2-nguồn-số-liệu-s1s4-và-kết-quả-fixture)

### 3.7. S4 — Đọc khi có auth flood

**Rate Limiting + Bulkhead / Load Shedding:** giới hạn yêu cầu xác thực theo IP và endpoint, giới hạn số phép BCrypt chạy đồng thời và giữ nguyên BCrypt strength 10.

![S4 — RPS và p95 HTTP tổng thể theo bảy cấu hình; p95 dùng trục log](report-assets/s4-before-after.png)

Nhận xét:

- C0 → C3: p95 luồng đọc hợp lệ giảm từ **5.681,45 xuống 32,94 ms** (**−99,42%**).
- C3 phục vụ thành công **721** yêu cầu đọc hợp lệ; **1.021/1.080** yêu cầu flood nhận `429` (94,54%), `0` dropped iterations.
- C2 → C3: SQL calls giảm **64,22%**, CPU JVM trung bình giảm **24,58%**.
- Rate limiter chặn sớm phần lớn flood trước khi chạm Bulkhead nên chưa ghi nhận `503` do Bulkhead bão hòa, và chưa kiểm chứng luồng ghi hợp lệ dưới auth flood.

[ADR-0017](../adr/0017-redis-distributed-auth-rate-limiting.md) · [ADR-0018](../adr/0018-bcrypt-bulkhead-load-shedding.md) · [Số liệu chi tiết](report-evidence.md#b2-nguồn-số-liệu-s1s4-và-kết-quả-fixture)

### 3.8. Gateway và chi phí thêm replica

Ngưỡng overhead cho từng p50/p95 là mức tăng **≤5 ms hoặc ≤10%**. Direct và Gateway-1 chạy một JVM; Gateway-N hai JVM cùng host. Gateway chuyển gzip từ app ra Nginx nên đây là so sánh đầu cuối của hai cấu hình, không phải chi phí proxy thuần.

| Cặp đối chứng | Các phân vị vượt ngưỡng |
| --- | --- |
| Direct → Gateway-1 | p50/p95 S3 và p95 S4. |
| Direct → Gateway-N | p50/p95 S1, p50/p95 S3 và p95 S4. |

S3 Direct→Gateway-1 giảm `data_received` **96,45%** nhờ gzip tại biên nhưng p95 tăng `14,28 ms` (`+43,78%`). Gateway-1→Gateway-N giữ `25,01` RPS, RSS JVM tăng `781,76 → 1.244,30` MiB (`+59,17%`), phản ánh đúng giới hạn vật lý khi nhân bản 2 JVM trên cùng một host 4 vCPU. [Bảng overhead và tài nguyên](report-evidence.md#b3-gateway-và-tài-nguyên-tiến-trình) · [ADR-0015](../adr/0015-nginx-api-gateway-routing-offloading-gatekeeper.md)

### 3.9. Failover, Redis fallback và drain

**Active Redundancy / Health Endpoint Monitoring.** Lượt S3 dừng một JVM bằng SIGTERM native: **1.500/1.500** request trả `200`/`304`, `0` dropped iterations, `30/30` probe readiness `UP`, `972` phản hồi từ mẫu đầu tiên chỉ còn một JVM. Mốc `1,012 s` là lần probe đầu tiên thấy JVM đã thoát; phép thử Docker lịch sử phục hồi HTTP `200` sau `2.304 ms`. Cơ chế Redis fallback và fail-open đã có mã và test fixture, nhưng chưa đo outage dưới tải và chưa đo riêng thời gian drain. [Failover #26](final-benchmark-issue-26.md#failover-c4-gateway-n) · [Timeline và cấu hình](report-evidence.md#b4-failover-redis-fallback-và-graceful-shutdown)

### 3.10. S5 — Xuất sơ đồ bất đồng bộ

**Queue-Based Load Leveling:** API đưa tác vụ xuất vào hàng đợi PostgreSQL và trả `202 Accepted`. Worker xử lý JSON, SVG và PNG trên JVM riêng. Benchmark trên Kaggle CPU 4 vCPU, tải 8 vòng đọc/sửa mỗi giây trong 60 giây mỗi lượt:

| Chỉ số | Đối chứng | Có tải xuất |
| --- | ---: | ---: |
| p95 đọc (ms) | 9,76 | 7,12 |
| p95 sửa (ms) | 22,37 | 19,18 |
| Tỷ lệ đọc/sửa thành công | 100% | 100% |
| Dropped iterations | 0 | 0 |

Cả **39/39** tác vụ xuất đều hoàn tất và tải được; cặp đo Kaggle đạt mục tiêu p95 đọc/sửa không tăng quá 20% (phép đo cục bộ trên Windows p95 có tăng do API và worker chia sẻ tài nguyên cùng máy). [ADR-0023](../adr/0023-async-diagram-export-queue.md) · [Kết quả benchmark #28](../../benchmarks/issue-28/kaggle-j10eblem/report.md)

## 4. Đối chiếu tám QAS

Đánh giá dựa trên hợp đồng [QAS Phase 2](README.md) gồm 46 tiêu chí con (chi tiết đầy đủ tại [phụ lục C](report-evidence.md#c-đánh-giá-chi-tiết-từng-tiêu-chí-qas)). Để phản ánh trung thực cả hiệu quả đạt được lẫn khoảng trống kiểm chứng, bảng dưới tách rõ **kết quả mục tiêu chính** và **tiêu chí bổ sung / điều chỉnh thiết kế**:

| QAS | Mục tiêu chính | Kết quả đạt được & bằng chứng | Khoảng trống / Điều chỉnh | Trạng thái |
| --- | --- | --- | --- | --- |
| [QAS-PERF-01](report-evidence.md#qas-perf-01--hiệu-năng-đường-ghi) | Cải thiện RPS/p95 đường ghi; giảm chở JSONB và giữ bất biến | S1 RPS **+53,16%**, p95 **−35,02%**; PUT fixture giảm `3 → 2` SQL. | Chưa đo riêng byte JDBC và CPU serialization dưới tải. | **Đạt mục tiêu chính** *(thiếu đo phụ)* |
| [QAS-PERF-02](report-evidence.md#qas-perf-02--hiệu-năng-danh-sách-tìm-kiếm-và-lịch-sử) | p95 giảm ≥60%; danh sách ≤2 SQL, không đọc `data`; dùng index | S2 p95 **−99,71%**, dropped `173 → 0`; fixture xác nhận 2 SQL / 0 đọc `data`. | Chưa lưu đủ `EXPLAIN ANALYZE` trên dataset `#26` và đo phân trang lịch sử. | **Đạt mục tiêu chính** *(thiếu đo phụ)* |
| [QAS-PERF-03](report-evidence.md#qas-perf-03--hiệu-năng-đọc-sơ-đồ-nóng) | Hit ≥80%, giảm SELECT ≥80%, gzip ≥65%, p95 `304` <15 ms, p95 S3 giảm ≥50% | Hit **99,00%**, SQL giảm **98,90%**, gzip fixture **−96,40%**, byte nhận **−83,27%**. | p95 S3 giảm **35,45%** (<50%); p95 `304` `(22,37; 27,96]` ms (>15 ms). | **Chưa đạt ngưỡng độ trễ** |
| [QAS-SEC-01](report-evidence.md#qas-sec-01--bảo-vệ-dịch-vụ-khi-tranh-chấp-tài-nguyên) | Chặn flood `429`/`503`, `0` lỗi `500`, bảo vệ luồng hợp lệ | p95 đọc hợp lệ **5.681 → 32,94 ms** (−99,42%); `1.021/1.080` flood nhận `429`, `0` `500`. | Chưa kích hoạt `503` Bulkhead do Rate Limit chặn trước; chưa đo luồng ghi dưới flood. | **Đạt mục tiêu chính** *(thiếu đo phụ)* |
| [QAS-SEC-02](report-evidence.md#qas-sec-02--thu-hồi-quyền-replay-và-phòng-thủ-chiều-sâu) | Thu hồi tức thì, chặn replay, chặn body quá cỡ (`413`), mật khẩu/secret | Có Token Family, secret validator, test fixture thu hồi tức thì và chặn 72-byte. | **Điều chỉnh thiết kế (`ADR-0020`):** nâng trần HTTP lên `3 MiB` (`413`) để chứa wrapper + `data` `2 MiB` (`400`), lệch mốc `2 MB` ban đầu; cần test thu hồi qua 2 JVM thật. | **Điều chỉnh đặc tả (`ADR-0020`)** *(thiếu test 2 JVM)* |
| [QAS-AVAIL-01](report-evidence.md#qas-avail-01--failover-và-redis-fallback) | Failover ≤5 s, drain ≤30 s, lỗi ≤0,5%; Redis fallback <100 ms | Failover S3 phục vụ **1.500/1.500** `200`/`304`, `0` dropped, `30/30` probe `UP`. | Chưa đo tách riêng thời gian drain và Redis outage dưới tải thật. | **Đạt mục tiêu chính** *(thiếu đo phụ)* |
| [QAS-SCALE-01](report-evidence.md#qas-scale-01--gatekeeper-và-gateway-overhead) | Cô lập cổng dữ liệu, E2E qua Gateway, overhead ≤5 ms hoặc ≤10% | Cô lập cổng DB/Redis trong mạng Docker nội bộ; có E2E lịch sử qua Gateway. | p95 S3 Direct→G1 tăng `+14,28 ms` (`+43,78%`) do Nginx gánh thêm gzip trên cùng 4 vCPU. | **Chưa đạt ngưỡng overhead** |
| [QAS-DEPLOY-01](report-evidence.md#qas-deploy-01--feature-flags-observability-và-ci) | 8 cờ OFF tái lập hành vi C0, Phase 1 E2E 100%, observability & CI | **964/964** full suite; **269/269** E2E với 8 cờ OFF; build API/worker & Compose hợp lệ. | Cần xác nhận lại CI xanh tại commit nghiệm thu cuối và kiểm chứng runtime full cụm có worker. | **Đạt mục tiêu chính** *(thiếu xác nhận cuối)* |

## 5. Trade-offs, hạn chế và hướng cải tiến

### 5.1. Chi phí của các quyết định kiến trúc

| Quyết định | Lợi ích và đánh đổi |
| --- | --- |
| Monolith phân tầng + adapter | Giữ restore trong một giao dịch và nghiệp vụ độc lập framework; các module vẫn chia sẻ JVM, pool DB và vòng đời triển khai. SQL native tăng phụ thuộc PostgreSQL. |
| Projection + B-tree/GIN | S2 giảm 99,71% p95 và giảm số SQL. Chỉ mục tốn dung lượng, công duy trì khi ghi; chưa đo riêng chi phí ghi/WAL của V4/V5. Pagination offset sâu và COUNT vẫn có chi phí. |
| Cache-Aside + ETag/gzip | S3 giảm 98,90% SQL và 83,27% byte; Redis RSS tăng `12,97 → 35,98` MiB (C1 → C2). Eviction lỗi sau commit có thể giữ quyền cũ; TTL 300 s không thay thế yêu cầu thu hồi tức thì. |
| Rate Limiting + Bulkhead | Giảm cạnh tranh CPU trong S4 nhưng `429`/`503` có thể ảnh hưởng người dùng hợp lệ. IP chung NAT chia sẻ hạn mức; fail-open tăng rủi ro khi Redis lỗi. |
| Gateway + replica | Failover một JVM có bằng chứng (1.500/1.500); thêm proxy và replica tăng chi phí độ trễ/tài nguyên ở một số workload trên cùng host. PostgreSQL, Gateway và host vẫn là thành phần dùng chung. |
| Feature Flags, observability, worker | Cho phép đo Ablation và điều khiển chiến thuật; tăng tổ hợp cấu hình cần test. Export worker tách luồng HTTP nhưng chia sẻ PostgreSQL, cần đánh giá tải DB ở quy mô lớn hơn. |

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

Mỗi cấu hình–kịch bản trong `#26` chạy một lượt chính 60 giây trên cùng host 4 vCPU (k6 chia sẻ CPU với hệ thống và có dấu hiệu bão hòa nhẹ ở một số lượt S1), đồng thời `C0 → C1` và `Direct → Gateway` thay đổi đồng thời nhiều yếu tố. Do đó không suy diễn các số liệu này thành công suất cực đại hay hiệu quả scale-out đa máy.

| Ưu tiên | Hướng cải tiến và phép kiểm chứng tiếp theo |
| --- | --- |
| 1 — Nghiệm thu & độ tin cậy | Kiểm thử revoke/downgrade qua hai JVM thật; đo failover drain và Redis outage dưới tải; lặp nhiều lượt đo tách host phát tải. |
| 2 — Hiệu năng & bảo mật | Phân rã latency `304`; tách riêng chi phí proxy khỏi nén gzip tại Nginx; bổ sung luồng ghi hợp lệ và kịch bản Bulkhead bão hòa (`503`). |
| 3 — Định lượng chi phí ẩn | Đo byte JDBC, CPU serialization, chi phí ghi/WAL và dung lượng từng chỉ mục V4/V5. |

[Giới hạn phương pháp](report-evidence.md#a6-giới-hạn-của-phiên-đo) · [Kế hoạch chi tiết và ngưỡng](report-evidence.md#e-trade-offs-và-kế-hoạch-kiểm-chứng)

## 6. Kết luận và bàn giao

Phase 2 giữ nguyên **Layered Modular Monolith** với ranh giới ba tầng kiểm chứng bằng ArchUnit, mở rộng sang cụm đa bản sao sau Nginx Gateway, Redis dùng chung và Export worker bất đồng bộ. Thực nghiệm trên Kaggle 4 vCPU xác nhận các cải tiến trọng tâm mang lại hiệu quả lớn (S2 giảm 99,71% p95, S4 giảm 99,42% p95 luồng đọc hợp lệ, S1 tăng 53,16% RPS, failover 1.500/1.500 request, S5 hoàn tất 39/39 tác vụ xuất), đồng thời chỉ rõ các ngưỡng còn chưa đạt (`QAS-PERF-03`, `QAS-SCALE-01`) cùng nguyên nhân kỹ thuật.

### Đối chiếu yêu cầu Phase 2 (`2026.md`)

| Yêu cầu đề bài | Kết quả bàn giao |
| --- | --- |
| Đề xuất kiến trúc từ đánh giá hệ thống / đặc tả | 6 ASR, 8 QAS và 23 ADR truy vết trực tiếp từ nút thắt Phase 1 ([đặc tả](README.md), [ADR](../adr/README.md)). |
| Đánh giá Before/After và lý giải nguyên nhân | Ma trận Ablation `C0 → C4` (S1–S4), failover và S5 kèm phân tích trade-off. |
| Đánh giá trên một cấu hình phần cứng cố định | Toàn bộ số liệu chính chạy trên **Kaggle CPU 4 vCPU / 31 GiB RAM**. |
| Triển khai kiến trúc phù hợp bài toán | 964/964 tests, 269/269 Phase 1 E2E (8 flags OFF), ArchUnit, OpenAPI khớp runtime, Docker Compose 5 service / 6 container. |

| Hạng mục kiểm chứng cục bộ (15/12/2026) | Kết quả |
| --- | --- |
| Full test suite | `964/964` test đạt. |
| E2E Phase 1 với 8 Feature Flags đặt `false` | `269/269` test đạt (gọi trực tiếp ứng dụng). |
| OpenAPI | Test hồi quy `1/1` đạt; snapshot khớp YAML sinh từ runtime. |
| Docker & Docker Compose | Build thành công image API và Export worker; hợp lệ cả 3 cấu hình (`default`, `dev`, `prod`). |
| ADR | `23` ADR ở trạng thái Accepted. |

[Báo cáo kiểm thử cục bộ](report-evidence.md#d3-kiểm-thử-cục-bộ-trước-bàn-giao) · [README](../../README.md) · [OpenAPI](../openapi.yaml) · [ADR index](../adr/README.md)
