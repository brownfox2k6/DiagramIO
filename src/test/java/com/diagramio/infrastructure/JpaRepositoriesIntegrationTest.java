package com.diagramio.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.diagramio.domain.access.ShareRole;
import com.diagramio.domain.diagram.Diagram;
import com.diagramio.domain.diagram.DiagramData;
import com.diagramio.domain.diagram.DiagramSummary;
import com.diagramio.domain.diagram.DiagramSummaryPage;
import com.diagramio.domain.diagram.DiagramType;
import com.diagramio.domain.exception.ConflictException;
import com.diagramio.domain.exception.OptimisticLockConflictException;
import com.diagramio.domain.share.DiagramShare;
import com.diagramio.domain.version.DiagramVersion;
import com.diagramio.infrastructure.diagram.DiagramMapper;
import com.diagramio.infrastructure.diagram.DiagramRepositoryAdapter;
import com.diagramio.infrastructure.share.DiagramShareMapper;
import com.diagramio.infrastructure.share.DiagramShareRepositoryAdapter;
import com.diagramio.infrastructure.version.DiagramVersionRepositoryAdapter;
import jakarta.persistence.EntityManager;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Chạy Flyway + Hibernate (ddl-auto: validate) trên PostgreSQL thật.
 * Bỏ qua khi máy không có Docker.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({DiagramRepositoryAdapter.class, DiagramMapper.class, DiagramVersionRepositoryAdapter.class,
        DiagramShareRepositoryAdapter.class, DiagramShareMapper.class})
@Testcontainers(disabledWithoutDocker = true)
class JpaRepositoriesIntegrationTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15-alpine");

    /** Người dùng mẫu được seed trong V2. */
    private static final UUID SEED_USER = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final DiagramData DATA = DiagramData.fromStorage("{\"nodes\": [{\"id\": \"n1\"}], \"edges\": []}");

    @Autowired
    private DiagramRepositoryAdapter diagramRepository;

    @Autowired
    private DiagramVersionRepositoryAdapter versionRepository;

    @Autowired
    private DiagramShareRepositoryAdapter shareRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private EntityManager entityManager;

    @Test
    void savesAndReadsSnapshotsNewestFirst() {
        Diagram diagram = newDiagram();
        versionRepository.save(snapshot(diagram.getId(), 1));
        DiagramVersion second = versionRepository.save(snapshot(diagram.getId(), 2));

        List<DiagramVersion> versions = versionRepository.findByDiagramId(diagram.getId());

        assertThat(versions).extracting(DiagramVersion::versionNumber).containsExactly(2, 1);
        assertThat(versionRepository.maxVersionNumber(diagram.getId())).isEqualTo(2);
        assertThat(versionRepository.findByIdAndDiagramId(second.id(), diagram.getId()))
                .get().satisfies(v -> {
                    assertThat(v.data().json()).contains("\"n1\"");
                    assertThat(v.createdBy()).isEqualTo(SEED_USER);
                });
    }

    @Test
    void maxVersionNumberIsZeroWithoutSnapshots() {
        assertThat(versionRepository.maxVersionNumber(newDiagram().getId())).isZero();
    }

    @Test
    void versionIsNotFoundThroughAnotherDiagram() {
        Diagram diagram = newDiagram();
        DiagramVersion v = versionRepository.save(snapshot(diagram.getId(), 1));

        assertThat(versionRepository.findByIdAndDiagramId(v.id(), newDiagram().getId())).isEmpty();
    }

    @Test
    void duplicateVersionNumberIsConflict() {
        Diagram diagram = newDiagram();
        versionRepository.save(snapshot(diagram.getId(), 1));

        assertThatThrownBy(() -> versionRepository.save(snapshot(diagram.getId(), 1)))
                .isInstanceOf(ConflictException.class);
    }

    @Test
    void updateWithExpectedVersionSucceeds() {
        Diagram diagram = newDiagram();
        diagram.setData(DiagramData.fromStorage("{\"nodes\": [], \"edges\": [{\"id\": \"e1\"}]}"));

        Diagram saved = diagramRepository.save(diagram);

        assertThat(saved.getVersion()).isEqualTo(2);
        Diagram stored = diagramRepository.findById(diagram.getId()).orElseThrow();
        assertThat(stored.getVersion()).isEqualTo(2);
        assertThat(stored.getData().json()).contains("\"e1\"");
    }

    @Test
    void staleUpdateIsRejectedAndRowIsUnchanged() {
        Diagram diagram = newDiagram();
        // Người khác đã lưu trước => CSDL lên version 2
        Diagram other = diagramRepository.findById(diagram.getId()).orElseThrow();
        other.setTitle("Renamed by someone else");
        diagramRepository.save(other);

        diagram.setData(DiagramData.fromStorage("{\"nodes\": [], \"edges\": []}")); // vẫn giữ version 1 đã đọc

        assertThatThrownBy(() -> diagramRepository.save(diagram))
                .isInstanceOf(OptimisticLockConflictException.class)
                .hasMessage("Diagram version conflict: requested 1, current 2");
        Diagram stored = diagramRepository.findById(diagram.getId()).orElseThrow();
        assertThat(stored.getVersion()).isEqualTo(2);
        assertThat(stored.getData().json()).contains("\"n1\"");
    }

    @Test
    void updateRoleChangesRoleOfExistingShare() {
        DiagramShare share = newShare(newDiagram().getId());

        assertThat(shareRepository.updateRole(share.getId(), share.getDiagramId(), ShareRole.EDIT)).isTrue();
        assertThat(shareRepository.findById(share.getId())).get()
                .extracting(DiagramShare::getRole).isEqualTo(ShareRole.EDIT);
    }

    @Test
    void roleUpdateAfterRevokeDoesNotRecreateTheLink() {
        DiagramShare share = newShare(newDiagram().getId());
        shareRepository.deleteById(share.getId());

        assertThat(shareRepository.updateRole(share.getId(), share.getDiagramId(), ShareRole.EDIT)).isFalse();
        assertThat(shareRepository.findByShareToken(share.getShareToken())).isEmpty();
    }

    @Test
    void roleUpdateThroughAnotherDiagramMatchesNothing() {
        DiagramShare share = newShare(newDiagram().getId());

        assertThat(shareRepository.updateRole(share.getId(), newDiagram().getId(), ShareRole.EDIT)).isFalse();
        assertThat(shareRepository.findById(share.getId())).get()
                .extracting(DiagramShare::getRole).isEqualTo(ShareRole.VIEW);
    }

    @Test
    void legacyListQueriesOrderByUpdatedAtDescThenIdDesc() {
        Diagram olderUmlPublic = newDiagram("Older UML", DiagramType.UML, true);
        Diagram newerErdPrivate = newDiagram("Newer ERD", DiagramType.ERD, false);
        Diagram newerUmlPublic = newDiagram("Newer UML", DiagramType.UML, true);

        Instant tOld = Instant.parse("2099-01-01T00:00:00Z");
        Instant tNew = Instant.parse("2099-02-01T00:00:00Z");
        setUpdatedAt(olderUmlPublic.getId(), tOld);
        setUpdatedAt(newerErdPrivate.getId(), tNew);
        setUpdatedAt(newerUmlPublic.getId(), tNew);
        entityManager.flush();
        entityManager.clear();

        List<UUID> expectedTiedOrder = idsDescending(newerErdPrivate, newerUmlPublic);

        List<Diagram> allMine = diagramRepository.findByOwnerId(SEED_USER, null, "", 0, 10);
        assertThat(allMine).extracting(Diagram::getId)
                .containsExactly(expectedTiedOrder.get(0), expectedTiedOrder.get(1), olderUmlPublic.getId());

        List<Diagram> umlMine = diagramRepository.findByOwnerId(SEED_USER, DiagramType.UML, "", 0, 10);
        assertThat(umlMine).extracting(Diagram::getId)
                .containsExactly(newerUmlPublic.getId(), olderUmlPublic.getId());

        List<Diagram> pub = diagramRepository.findPublicDiagrams(0, 10);
        assertThat(pub).extracting(Diagram::getId)
                .containsExactly(newerUmlPublic.getId(), olderUmlPublic.getId());
    }

    @Test
    void summaryListQueriesSupportAllFilterCombinationsAndConsistentOrder() {
        Diagram d1 = newDiagram("Shop 100% Schema", DiagramType.ERD, true);
        Diagram d2 = newDiagram("Shop 100x Flow", DiagramType.UML, false);
        Diagram d3 = newDiagram("Billing UML", DiagramType.UML, true);

        Instant tOld = Instant.parse("2099-01-01T00:00:00Z");
        Instant tNew = Instant.parse("2099-02-01T00:00:00Z");
        setUpdatedAt(d1.getId(), tOld);
        setUpdatedAt(d2.getId(), tNew);
        setUpdatedAt(d3.getId(), tNew);
        entityManager.flush();
        entityManager.clear();

        List<UUID> expectedNewTie = idsDescending(d2, d3);

        DiagramSummaryPage all = diagramRepository.findSummaryPageByOwnerId(SEED_USER, null, "", 0, 10);
        assertThat(all.totalElements()).isEqualTo(3);
        assertThat(all.items()).extracting(DiagramSummary::id)
                .containsExactly(expectedNewTie.get(0), expectedNewTie.get(1), d1.getId());

        DiagramSummaryPage umlOnly = diagramRepository.findSummaryPageByOwnerId(SEED_USER, DiagramType.UML, "", 0, 10);
        assertThat(umlOnly.totalElements()).isEqualTo(2);
        assertThat(umlOnly.items()).extracting(DiagramSummary::id)
                .containsExactlyElementsOf(expectedNewTie);

        DiagramSummaryPage percentTitle = diagramRepository.findSummaryPageByOwnerId(SEED_USER, null, "100%", 0, 10);
        assertThat(percentTitle.totalElements()).isEqualTo(1);
        assertThat(percentTitle.items()).extracting(DiagramSummary::id).containsExactly(d1.getId());

        DiagramSummaryPage erdShop = diagramRepository.findSummaryPageByOwnerId(SEED_USER, DiagramType.ERD, "shop", 0, 10);
        assertThat(erdShop.totalElements()).isEqualTo(1);
        assertThat(erdShop.items()).extracting(DiagramSummary::id).containsExactly(d1.getId());

        DiagramSummaryPage pub = diagramRepository.findPublicSummaryPage(0, 10);
        assertThat(pub.totalElements()).isEqualTo(2);
        assertThat(pub.items()).extracting(DiagramSummary::id).containsExactly(d3.getId(), d1.getId());
    }

    @Test
    void deletingDiagramCascadesToShares() {
        Diagram diagram = newDiagram();
        newShare(diagram.getId());
        newShare(diagram.getId());
        entityManager.flush();

        diagramRepository.deleteByIdAndOwnerId(diagram.getId(), SEED_USER);
        entityManager.flush();
        entityManager.clear();

        assertThat(shareRepository.findByDiagramId(diagram.getId())).isEmpty();
    }

    @Test
    void titleSearchMatchesCaseInsensitiveVietnameseShortAndSpecialCharsAcrossBothPaths() {
        Diagram shopErd = newDiagram("Shop ERD", DiagramType.ERD, false);
        Diagram vietnamese = newDiagram("Sơ đồ Đồ Án", DiagramType.UML, false);
        Diagram percent = newDiagram("Alpha 100% Plan", DiagramType.UML, false);
        Diagram percentMiss = newDiagram("Alpha 100x Plan", DiagramType.UML, false);
        Diagram underscore = newDiagram("Alpha field_name Spec", DiagramType.ERD, false);
        Diagram underscoreMiss = newDiagram("Alpha fieldXname Spec", DiagramType.ERD, false);
        Diagram backslash = newDiagram("Path docs\\v1 Guide", DiagramType.UML, false);
        Diagram backslashMiss = newDiagram("Path docsv1 Guide", DiagramType.UML, false);
        entityManager.flush();
        entityManager.clear();

        assertTitleSearchMatches(null, "shop", List.of(shopErd.getId()));
        assertTitleSearchMatches(null, "đồ án", List.of(vietnamese.getId()));
        assertTitleSearchMatches(null, "er", List.of(shopErd.getId()));
        assertTitleSearchMatches(null, "100%", List.of(percent.getId()));
        assertTitleSearchMatches(null, "field_name", List.of(underscore.getId()));
        assertTitleSearchMatches(null, "docs\\v1", List.of(backslash.getId()));
        assertTitleSearchMatches(null, "khong-ton-tai", List.of());
        assertTitleSearchMatches(DiagramType.UML, "alpha", List.of(percent.getId(), percentMiss.getId()));

        List<UUID> allIds = List.of(shopErd.getId(), vietnamese.getId(), percent.getId(), percentMiss.getId(),
                underscore.getId(), underscoreMiss.getId(), backslash.getId(), backslashMiss.getId());
        assertTitleSearchMatches(null, "", allIds);
        assertTitleSearchMatches(null, "   ", allIds);
    }

    private void assertTitleSearchMatches(DiagramType type, String titleQuery, List<UUID> expectedIds) {
        DiagramSummaryPage summaryPage = diagramRepository.findSummaryPageByOwnerId(SEED_USER, type, titleQuery, 0, 20);
        assertThat(summaryPage.totalElements()).isEqualTo(expectedIds.size());
        assertThat(summaryPage.items()).extracting(DiagramSummary::id)
                .containsExactlyInAnyOrderElementsOf(expectedIds);

        List<Diagram> legacyItems = diagramRepository.findByOwnerId(SEED_USER, type, titleQuery, 0, 20);
        assertThat(legacyItems).extracting(Diagram::getId)
                .containsExactlyInAnyOrderElementsOf(expectedIds);
    }

    private DiagramShare newShare(UUID diagramId) {
        return shareRepository.save(new DiagramShare(UUID.randomUUID(), diagramId, "token-" + UUID.randomUUID(),
                ShareRole.VIEW, Instant.now().truncatedTo(ChronoUnit.MICROS)));
    }

    private Diagram newDiagram() {
        return newDiagram("Shop ERD", DiagramType.ERD, false);
    }

    private Diagram newDiagram(String title, DiagramType type, boolean isPublic) {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        Diagram diagram = new Diagram(null, title, type, DATA, 1, isPublic, SEED_USER, SEED_USER, now, now);
        return diagramRepository.save(diagram);
    }

    private void setUpdatedAt(UUID diagramId, Instant updatedAt) {
        jdbcTemplate.update("UPDATE diagrams SET updated_at = ? WHERE id = ?",
                Timestamp.from(updatedAt), diagramId);
    }

    private List<UUID> idsDescending(Diagram... diagrams) {
        return java.util.Arrays.stream(diagrams)
                .map(Diagram::getId)
                .sorted(Comparator.comparing(UUID::toString).reversed())
                .toList();
    }

    private DiagramVersion snapshot(UUID diagramId, int number) {
        return new DiagramVersion(UUID.randomUUID(), diagramId, number, DATA, "note " + number, SEED_USER,
                Instant.now().truncatedTo(ChronoUnit.MICROS));
    }
}
