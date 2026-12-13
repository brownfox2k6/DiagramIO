# DiagramIO #28 — Benchmark trên Kaggle

- Nhánh mã nguồn: 28-async-diagram-export
- Commit nền: 6ce3494a070f22f5ce3f6b9e02bbe8ef133ccf10
- Môi trường: Kaggle CPU, 4 vCPU
- Tải đọc/sửa: 8 vòng/giây trong 60s mỗi lượt
- Tải xuất bổ sung: 2 lô mỗi 10 giây, mỗi lô có JSON, SVG và PNG
- Ngưỡng: p95 đọc và sửa tăng tối đa 20%

| Chỉ số | Đối chứng | Có tải xuất | Thay đổi |
| --- | ---: | ---: | ---: |
| p95 đọc | 9.76 ms | 7.12 ms | -27.02% |
| p95 sửa | 22.37 ms | 19.18 ms | -14.28% |
| Tỷ lệ đọc/sửa thành công | 100.0% | 100.0% | — |
| Lượt k6 bỏ | 0 | 0 | — |

Tác vụ xuất đã thử: 39. Tỷ lệ thành công: 100.0%.

Kết luận cho cặp đo này: **ĐẠT**.
