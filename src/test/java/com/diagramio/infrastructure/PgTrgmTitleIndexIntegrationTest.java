package com.diagramio.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Xác minh PostgreSQL kích hoạt extension pg_trgm và Query Planner tự nhiên chọn
 * GIN trigram index (không tắt enable_seqscan) cho tìm kiếm tiêu đề sơ đồ.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Testcontainers(disabledWithoutDocker = true)
class PgTrgmTitleIndexIntegrationTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15-alpine");

    private static final UUID TARGET_OWNER_ID = UUID.fromString("cccccccc-0000-0000-0000-000000000001");
    private static final int TOTAL_USERS = 10;
    private static final int TARGET_OWNER_DIAGRAMS = 2000;
    private static final int TOTAL_DIAGRAMS = 2500;

    private static final AtomicBoolean SEEDED = new AtomicBoolean(false);

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void seedDatasetOnce() {
        if (SEEDED.compareAndSet(false, true)) {
            seedData();
        }
    }

    private void seedData() {
        Instant baseTime = Instant.parse("2026-01-01T00:00:00Z");

        List<UUID> userIds = new ArrayList<>(TOTAL_USERS);
        userIds.add(TARGET_OWNER_ID);
        for (int i = 1; i < TOTAL_USERS; i++) {
            userIds.add(UUID.nameUUIDFromBytes(("trgm-user-" + i).getBytes()));
        }

        jdbcTemplate.batchUpdate(
                "INSERT INTO users (id, username, email, password_hash) VALUES (?, ?, ?, ?) ON CONFLICT DO NOTHING",
                userIds,
                50,
                (ps, userId) -> {
                    String suffix = userId.toString().substring(0, 8);
                    ps.setObject(1, userId);
                    ps.setString(2, "trgm_" + suffix);
                    ps.setString(3, "trgm_" + suffix + "@example.com");
                    ps.setString(4, "$2a$10$dummyhashfortestingonly0000000000000000000000000000");
                });

        List<Object[]> diagramRows = new ArrayList<>(TOTAL_DIAGRAMS);
        for (int i = 0; i < TOTAL_DIAGRAMS; i++) {
            UUID diagramId = UUID.nameUUIDFromBytes(("trgm-diagram-" + i).getBytes());
            boolean isTargetOwner = i < TARGET_OWNER_DIAGRAMS;
            UUID ownerId = isTargetOwner
                    ? TARGET_OWNER_ID
                    : userIds.get(1 + (i % (TOTAL_USERS - 1)));
            String title;
            if (!isTargetOwner) {
                title = "Other Owner Diagram #" + i;
            } else if (i < 5) {
                title = "Payment Microservices Architecture #" + i;
            } else if (i < 10) {
                title = "Sơ đồ Đồ Án môn học #" + i;
            } else {
                title = "Inventory Workflow Module #" + i;
            }
            String diagramType = (i % 2 == 0) ? "UML" : "ERD";
            Instant updatedAt = baseTime.plus(i, ChronoUnit.SECONDS);
            diagramRows.add(new Object[] {
                    diagramId,
                    title,
                    diagramType,
                    "{\"nodes\": [], \"edges\": []}",
                    1,
                    false,
                    ownerId,
                    ownerId,
                    Timestamp.from(updatedAt),
                    Timestamp.from(updatedAt)
            });
        }

        jdbcTemplate.batchUpdate(
                """
                INSERT INTO diagrams (id, title, diagram_type, data, version, is_public, owner_id, updated_by, created_at, updated_at)
                VALUES (?, ?, ?, ?::jsonb, ?, ?, ?, ?, ?, ?)
                """,
                diagramRows,
                250,
                (ps, row) -> {
                    ps.setObject(1, row[0]);
                    ps.setString(2, (String) row[1]);
                    ps.setString(3, (String) row[2]);
                    ps.setString(4, (String) row[3]);
                    ps.setInt(5, (Integer) row[4]);
                    ps.setBoolean(6, (Boolean) row[5]);
                    ps.setObject(7, row[6]);
                    ps.setObject(8, row[7]);
                    ps.setTimestamp(9, (Timestamp) row[8]);
                    ps.setTimestamp(10, (Timestamp) row[9]);
                });

        jdbcTemplate.execute("VACUUM ANALYZE diagrams");
    }

    @Test
    void titleSearchUsesPgTrgmGinIndex() {
        assertTitleSearchUsesGinIndex("%microservices%");
    }

    @Test
    void vietnameseTitleSearchUsesPgTrgmGinIndex() {
        assertTitleSearchUsesGinIndex("%đồ án%");
    }

    private void assertTitleSearchUsesGinIndex(String likePattern) {
        String plan = explainTitleSearch(likePattern);
        assertThat(plan).contains("idx_diagrams_title_lower_trgm");
        assertThat(plan).containsAnyOf("Bitmap Index Scan", "Index Scan");
        assertThat(plan).doesNotContain("Seq Scan");
    }

    @Test
    void pgTrgmExtensionAndGinIndexExist() {
        List<String> extensions = jdbcTemplate.queryForList(
                "SELECT extname FROM pg_extension WHERE extname = 'pg_trgm'",
                String.class);
        assertThat(extensions).containsExactly("pg_trgm");

        List<String> indexDefs = jdbcTemplate.queryForList(
                "SELECT indexdef FROM pg_indexes WHERE schemaname = 'public' AND tablename = 'diagrams' AND indexname = 'idx_diagrams_title_lower_trgm'",
                String.class);
        assertThat(indexDefs).singleElement().satisfies(def -> {
            assertThat(def).containsIgnoringCase("USING gin");
            assertThat(def).contains("gin_trgm_ops");
        });
    }

    private String explainTitleSearch(String likePattern) {
        String sql = """
                EXPLAIN (ANALYZE, BUFFERS)
                SELECT id, title, diagram_type, version, is_public, owner_id, updated_by, created_at, updated_at
                FROM diagrams
                WHERE owner_id = ? AND LOWER(title) LIKE LOWER(?) ESCAPE '\\'
                ORDER BY updated_at DESC, id DESC
                LIMIT 20
                """;
        List<String> lines = jdbcTemplate.queryForList(sql, String.class, TARGET_OWNER_ID, likePattern);
        return String.join("\n", lines);
    }
}
