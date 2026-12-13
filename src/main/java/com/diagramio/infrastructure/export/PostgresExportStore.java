package com.diagramio.infrastructure.export;

import com.diagramio.domain.diagram.DiagramData;
import com.diagramio.domain.exception.ConflictException;
import com.diagramio.domain.exception.ServiceBusyException;
import com.diagramio.domain.export.ExportFormat;
import com.diagramio.domain.export.ExportJob;
import com.diagramio.domain.export.ExportJobRepository;
import com.diagramio.domain.export.ExportQueuePort;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

public class PostgresExportStore implements ExportJobRepository, ExportQueuePort {

    private static final long ADMISSION_LOCK = 28001;
    private static final int MAX_JOBS = 64;
    private static final int MAX_ATTEMPTS = 3;
    private static final int MAX_SNAPSHOT_BYTES = 4 * 1024 * 1024;

    private final JdbcTemplate jdbc;

    public PostgresExportStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void enqueue(UUID diagramId, ExportJob job, int expectedVersion) {
        jdbc.query("SELECT pg_advisory_xact_lock(?)", result -> {}, ADMISSION_LOCK);
        Long count = jdbc.queryForObject("SELECT count(*) FROM diagram_export_jobs", Long.class);
        if (count != null && count >= MAX_JOBS) {
            throw new ServiceBusyException("Export storage is full. Try again later.");
        }
        int inserted = jdbc.update("""
                INSERT INTO diagram_export_jobs (id, diagram_id, format, public_snapshot, snapshot)
                SELECT ?, id, ?, is_public, data::text FROM diagrams
                WHERE id = ? AND version = ? AND is_public = ? AND octet_length(data::text) <= ?
                FOR SHARE
                """, job.id(), job.format().name(), diagramId, expectedVersion, job.publicSnapshot(), MAX_SNAPSHOT_BYTES);
        if (inserted == 0) {
            throw new ConflictException("Diagram changed or exceeds the export snapshot size limit");
        }
    }

    @Override
    public Optional<ExportJob> find(UUID diagramId, UUID jobId) {
        return jdbc.query("""
                SELECT format, status, public_snapshot FROM diagram_export_jobs
                WHERE id = ? AND diagram_id = ? AND expires_at > statement_timestamp()
                """, (row, index) -> new ExportJob(jobId, ExportFormat.valueOf(row.getString("format")),
                        ExportJob.Status.valueOf(row.getString("status")), row.getBoolean("public_snapshot")), jobId, diagramId).stream().findFirst();
    }

    @Override
    public Optional<byte[]> findCompletedResult(UUID diagramId, UUID jobId) {
        return jdbc.query("""
                SELECT result FROM diagram_export_jobs
                WHERE id = ? AND diagram_id = ? AND status = 'COMPLETED'
                    AND expires_at > statement_timestamp()
                """, (row, index) -> row.getBytes("result"), jobId, diagramId).stream().findFirst();
    }

    @Override
    public Optional<Claim> claim() {
        return jdbc.query("""
                WITH next_job AS (
                    SELECT id FROM diagram_export_jobs
                    WHERE status IN ('PENDING', 'PROCESSING')
                        AND available_at <= statement_timestamp()
                        AND expires_at > statement_timestamp() AND attempts < ?
                    ORDER BY available_at, id
                    LIMIT 1 FOR UPDATE SKIP LOCKED
                )
                UPDATE diagram_export_jobs job
                SET status = 'PROCESSING', attempts = attempts + 1,
                    available_at = statement_timestamp() + INTERVAL '2 minutes'
                FROM next_job
                WHERE job.id = next_job.id
                RETURNING job.id, job.format, job.snapshot, job.attempts
                """, (row, index) -> new Claim(row.getObject("id", UUID.class),
                        ExportFormat.valueOf(row.getString("format")),
                        DiagramData.fromStorage(row.getString("snapshot")), row.getInt("attempts")),
                MAX_ATTEMPTS).stream().findFirst();
    }

    @Override
    public void complete(Claim claim, byte[] result) {
        jdbc.update("""
                UPDATE diagram_export_jobs
                SET status = 'COMPLETED', result = ?, snapshot = NULL,
                    expires_at = statement_timestamp() + INTERVAL '10 minutes'
                WHERE id = ? AND attempts = ? AND status = 'PROCESSING'
                    AND available_at > statement_timestamp() AND expires_at > statement_timestamp()
                """, result, claim.id(), claim.attempt());
    }

    @Override
    public void retryOrFail(Claim claim) {
        jdbc.update("""
                UPDATE diagram_export_jobs
                SET status = CASE WHEN attempts < ? THEN 'PENDING' ELSE 'FAILED' END,
                    snapshot = CASE WHEN attempts < ? THEN snapshot ELSE NULL END,
                    available_at = statement_timestamp() + attempts * INTERVAL '2 seconds'
                WHERE id = ? AND attempts = ? AND status = 'PROCESSING'
                    AND available_at > statement_timestamp() AND expires_at > statement_timestamp()
                """, MAX_ATTEMPTS, MAX_ATTEMPTS, claim.id(), claim.attempt());
    }

    @Override
    public void removeExpired() {
        jdbc.update("""
                UPDATE diagram_export_jobs
                SET status = 'FAILED', snapshot = NULL
                WHERE status = 'PROCESSING' AND attempts >= ? AND available_at <= statement_timestamp()
                """, MAX_ATTEMPTS);
        jdbc.update("DELETE FROM diagram_export_jobs WHERE expires_at <= statement_timestamp()");
    }
}
