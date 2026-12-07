-- B-tree indexes cho truy vấn danh sách sơ đồ & link chia sẻ (Issue #7)
-- Không chỉnh sửa V1–V3; không đánh index B-tree trên cột data (JSONB).

CREATE INDEX idx_diagrams_owner_updated_at
    ON diagrams (owner_id, updated_at DESC, id DESC);

CREATE INDEX idx_diagrams_owner_type_updated_at
    ON diagrams (owner_id, diagram_type, updated_at DESC, id DESC);

CREATE INDEX idx_diagrams_public_updated_at
    ON diagrams (updated_at DESC, id DESC)
    WHERE is_public = TRUE;

CREATE INDEX idx_diagram_shares_diagram_id
    ON diagram_shares (diagram_id);

-- idx_diagrams_owner(owner_id) trong V1 đã được bao phủ bởi leftmost prefix của idx_diagrams_owner_updated_at
DROP INDEX IF EXISTS idx_diagrams_owner;
