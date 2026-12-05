-- Kích hoạt pg_trgm và tạo GIN trigram index cho tìm kiếm tiêu đề không phân biệt hoa thường (Issue #8)
-- Tương thích Docker postgres:15-alpine/16, Kaggle PostgreSQL 16 và Testcontainers.

CREATE EXTENSION IF NOT EXISTS pg_trgm;

CREATE INDEX idx_diagrams_title_lower_trgm
    ON diagrams USING GIN (LOWER(title) gin_trgm_ops);
