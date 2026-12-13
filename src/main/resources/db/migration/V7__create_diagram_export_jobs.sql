CREATE TABLE diagram_export_jobs (
    id UUID PRIMARY KEY,
    diagram_id UUID NOT NULL REFERENCES diagrams(id) ON DELETE CASCADE,
    format VARCHAR(4) NOT NULL CHECK (format IN ('JSON', 'SVG', 'PNG')),
    status VARCHAR(10) NOT NULL DEFAULT 'PENDING'
        CHECK (status IN ('PENDING', 'PROCESSING', 'COMPLETED', 'FAILED')),
    public_snapshot BOOLEAN NOT NULL,
    snapshot TEXT CHECK (octet_length(snapshot) <= 4194304),
    result BYTEA CHECK (octet_length(result) <= 4194304),
    attempts INTEGER NOT NULL DEFAULT 0,
    -- Earliest retry time for PENDING or lease expiration for PROCESSING.
    available_at TIMESTAMPTZ NOT NULL DEFAULT statement_timestamp(),
    expires_at TIMESTAMPTZ NOT NULL DEFAULT statement_timestamp() + INTERVAL '15 minutes',
    CHECK ((status IN ('PENDING', 'PROCESSING')) = (snapshot IS NOT NULL)),
    CHECK ((status = 'COMPLETED') = (result IS NOT NULL))
);

CREATE INDEX idx_export_jobs_available ON diagram_export_jobs (available_at, id)
    WHERE status IN ('PENDING', 'PROCESSING');
CREATE INDEX idx_export_jobs_diagram ON diagram_export_jobs (diagram_id);
