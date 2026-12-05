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
 * Xác minh PostgreSQL Query Planner tự nhiên chọn B-tree indexes (không tắt enable_seqscan)
 * trên tập dữ liệu thực tế >= 2.000 dòng sau VACUUM ANALYZE.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Testcontainers(disabledWithoutDocker = true)
class BtreeIndexPlanIntegrationTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15-alpine");

    private static final UUID TARGET_OWNER_ID = UUID.fromString("aaaaaaaa-0000-0000-0000-000000000001");
    private static final UUID TARGET_DIAGRAM_ID = UUID.fromString("bbbbbbbb-0000-0000-0000-000000000001");
    private static final int TOTAL_USERS = 50;
    private static final int TOTAL_DIAGRAMS = 2500;
    private static final int TARGET_OWNER_DIAGRAMS = 80;
    private static final int PUBLIC_DIAGRAMS = 50;
    private static final int TOTAL_SHARES = 2500;
    private static final int TARGET_DIAGRAM_SHARES = 5;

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
            userIds.add(UUID.nameUUIDFromBytes(("seed-user-" + i).getBytes()));
        }

        jdbcTemplate.batchUpdate(
                "INSERT INTO users (id, username, email, password_hash) VALUES (?, ?, ?, ?) ON CONFLICT DO NOTHING",
                userIds,
                50,
                (ps, userId) -> {
                    String suffix = userId.toString().substring(0, 8);
                    ps.setObject(1, userId);
                    ps.setString(2, "user_" + suffix);
                    ps.setString(3, "user_" + suffix + "@example.com");
                    ps.setString(4, "$2a$10$dummyhashfortestingonly0000000000000000000000000000");
                });

        List<UUID> diagramIds = new ArrayList<>(TOTAL_DIAGRAMS);
        diagramIds.add(TARGET_DIAGRAM_ID);
        for (int i = 1; i < TOTAL_DIAGRAMS; i++) {
            diagramIds.add(UUID.nameUUIDFromBytes(("seed-diagram-" + i).getBytes()));
        }

        List<Object[]> diagramRows = new ArrayList<>(TOTAL_DIAGRAMS);
        for (int i = 0; i < TOTAL_DIAGRAMS; i++) {
            UUID diagramId = diagramIds.get(i);
            UUID ownerId = (i < TARGET_OWNER_DIAGRAMS)
                    ? TARGET_OWNER_ID
                    : userIds.get(1 + (i % (TOTAL_USERS - 1)));
            String diagramType = (i % 2 == 0) ? "UML" : "ERD";
            boolean isPublic = i < PUBLIC_DIAGRAMS;
            Instant updatedAt = baseTime.plus(i, ChronoUnit.SECONDS);
            diagramRows.add(new Object[] {
                    diagramId,
                    "IndexSeed-" + i,
                    diagramType,
                    "{\"nodes\": [{\"id\": \"n" + i + "\"}], \"edges\": []}",
                    1,
                    isPublic,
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

        List<Object[]> shareRows = new ArrayList<>(TOTAL_SHARES);
        for (int i = 0; i < TOTAL_SHARES; i++) {
            UUID diagramId = (i < TARGET_DIAGRAM_SHARES)
                    ? TARGET_DIAGRAM_ID
                    : diagramIds.get(1 + (i % (TOTAL_DIAGRAMS - 1)));
            UUID shareId = UUID.nameUUIDFromBytes(("seed-share-" + i).getBytes());
            String token = String.format("tok-%060d", i);
            String role = (i % 2 == 0) ? "view" : "edit";
            shareRows.add(new Object[] {
                    shareId,
                    diagramId,
                    token,
                    role,
                    Timestamp.from(baseTime.plus(i, ChronoUnit.SECONDS))
            });
        }

        jdbcTemplate.batchUpdate(
                "INSERT INTO diagram_shares (id, diagram_id, share_token, role, created_at) VALUES (?, ?, ?, ?, ?)",
                shareRows,
                250,
                (ps, row) -> {
                    ps.setObject(1, row[0]);
                    ps.setObject(2, row[1]);
                    ps.setString(3, (String) row[2]);
                    ps.setString(4, (String) row[3]);
                    ps.setTimestamp(5, (Timestamp) row[4]);
                });

        jdbcTemplate.execute("VACUUM ANALYZE diagrams");
        jdbcTemplate.execute("VACUUM ANALYZE diagram_shares");
    }

    @Test
    void ownerListUsesOwnerUpdatedAtIndexWithoutSort() {
        assertDiagramListUsesIndexWithoutSort(
                "WHERE owner_id = ?",
                "idx_diagrams_owner_updated_at",
                TARGET_OWNER_ID);
    }

    @Test
    void ownerTypeListUsesOwnerTypeUpdatedAtIndexWithoutSort() {
        assertDiagramListUsesIndexWithoutSort(
                "WHERE owner_id = ? AND diagram_type = ?",
                "idx_diagrams_owner_type_updated_at",
                TARGET_OWNER_ID, "UML");
    }

    @Test
    void publicListUsesPartialPublicIndexWithoutSort() {
        assertDiagramListUsesIndexWithoutSort(
                "WHERE is_public = TRUE",
                "idx_diagrams_public_updated_at");
    }

    private void assertDiagramListUsesIndexWithoutSort(String whereClause, String expectedIndex, Object... args) {
        String plan = explainAnalyze(
                """
                SELECT id, title, diagram_type, version, is_public, owner_id, updated_by, created_at, updated_at
                FROM diagrams
                """ + whereClause + "\nORDER BY updated_at DESC, id DESC\nLIMIT 20",
                args);
        assertThat(plan).contains(expectedIndex);
        assertThat(plan).containsAnyOf("Index Scan", "Index Only Scan");
        assertThat(plan).doesNotContain("Seq Scan");
        assertThat(plan).doesNotContain("Sort Key:");
    }

    @Test
    void shareLookupByDiagramIdUsesForeignKeyIndex() {
        String plan = explainAnalyze(
                """
                SELECT id, diagram_id, share_token, role, created_at
                FROM diagram_shares
                WHERE diagram_id = ?
                """,
                TARGET_DIAGRAM_ID);

        assertThat(plan).contains("idx_diagram_shares_diagram_id");
        assertThat(plan).containsAnyOf("Index Scan", "Index Only Scan", "Bitmap Index Scan");
        assertThat(plan).doesNotContain("Seq Scan");
    }

    @Test
    void schemaHasExpectedBtreeIndexesAndDropsRedundantOwnerIndex() {
        List<String> diagramIndexes = jdbcTemplate.queryForList(
                "SELECT indexname FROM pg_indexes WHERE schemaname = 'public' AND tablename = 'diagrams'",
                String.class);
        List<String> shareIndexes = jdbcTemplate.queryForList(
                "SELECT indexname FROM pg_indexes WHERE schemaname = 'public' AND tablename = 'diagram_shares'",
                String.class);

        assertThat(diagramIndexes).contains(
                "idx_diagrams_owner_updated_at",
                "idx_diagrams_owner_type_updated_at",
                "idx_diagrams_public_updated_at");
        assertThat(diagramIndexes).doesNotContain("idx_diagrams_owner");
        assertThat(shareIndexes).contains("idx_diagram_shares_diagram_id");

        List<String> diagramIndexDefs = jdbcTemplate.queryForList(
                "SELECT indexdef FROM pg_indexes WHERE schemaname = 'public' AND tablename = 'diagrams'",
                String.class);
        assertThat(diagramIndexDefs).noneMatch(def -> def.toLowerCase().contains("(data)") || def.toLowerCase().contains(" data,") || def.toLowerCase().contains(" data)"));
    }

    private String explainAnalyze(String sql, Object... args) {
        List<String> lines = jdbcTemplate.queryForList("EXPLAIN (ANALYZE, BUFFERS) " + sql, String.class, args);
        return String.join("\n", lines);
    }
}
