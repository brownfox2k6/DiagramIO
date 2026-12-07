package com.diagramio.infrastructure.version;

import com.diagramio.domain.diagram.Diagram;
import com.diagramio.domain.diagram.DiagramData;
import com.diagramio.domain.diagram.DiagramType;
import com.diagramio.domain.exception.ConflictException;
import com.diagramio.domain.exception.DiagramNotFoundException;
import com.diagramio.domain.exception.NotFoundException;
import com.diagramio.domain.version.DiagramVersion;
import com.diagramio.domain.version.DiagramVersionRepository;
import com.diagramio.domain.version.DiagramVersionSummary;
import com.diagramio.domain.version.DiagramVersionSummaryPage;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.hibernate.exception.ConstraintViolationException;
import org.hibernate.query.NativeQuery;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Repository;

@Repository
public class DiagramVersionRepositoryAdapter implements DiagramVersionRepository {

    private final DiagramVersionJpaRepository jpaRepository;
    private final EntityManager entityManager;

    public DiagramVersionRepositoryAdapter(DiagramVersionJpaRepository jpaRepository, EntityManager entityManager) {
        this.jpaRepository = jpaRepository;
        this.entityManager = entityManager;
    }

    @Override
    public void lockDiagram(UUID diagramId) {
        jpaRepository.lockDiagramRow(diagramId);
    }

    @Override
    public DiagramVersion save(DiagramVersion version) {
        // persist (không phải merge): snapshot chỉ được thêm mới, không bao giờ ghi đè
        DiagramVersionEntity entity = DiagramVersionEntity.fromDomain(version);
        try {
            entityManager.persist(entity);
            entityManager.flush();
        } catch (PersistenceException ex) {
            throw translateConstraintViolation(ex);
        }
        return entity.toDomain();
    }

    @Override
    public List<DiagramVersion> findByDiagramId(UUID diagramId) {
        return jpaRepository.findByDiagramIdOrderByVersionNumberDesc(diagramId).stream()
                .map(DiagramVersionEntity::toDomain)
                .toList();
    }

    @Override
    public List<DiagramVersionSummary> findSummariesByDiagramId(UUID diagramId) {
        return jpaRepository.findSummaryPage(diagramId, Pageable.unpaged()).getContent();
    }

    @Override
    public DiagramVersionSummaryPage findLegacyPageByDiagramId(UUID diagramId, int page, int size) {
        Page<DiagramVersionEntity> result = jpaRepository.findByDiagramIdOrderByVersionNumberDesc(
                diagramId, PageRequest.of(page, size));
        List<DiagramVersionSummary> summaries = result.getContent().stream()
                .map(DiagramVersionEntity::toDomain)
                .map(DiagramVersionSummary::from)
                .toList();
        return new DiagramVersionSummaryPage(summaries, result.getTotalElements());
    }

    @Override
    public DiagramVersionSummaryPage findSummaryPageByDiagramId(UUID diagramId, int page, int size) {
        Page<DiagramVersionSummary> result = jpaRepository.findSummaryPage(diagramId, PageRequest.of(page, size));
        return new DiagramVersionSummaryPage(result.getContent(), result.getTotalElements());
    }

    @Override
    public long countByDiagramId(UUID diagramId) {
        return jpaRepository.countByDiagramId(diagramId);
    }

    @Override
    public Optional<DiagramVersion> findByIdAndDiagramId(UUID id, UUID diagramId) {
        return jpaRepository.findByIdAndDiagramId(id, diagramId).map(DiagramVersionEntity::toDomain);
    }

    @Override
    public Optional<DiagramVersionSummary> findSummaryByIdAndDiagramId(UUID id, UUID diagramId) {
        return jpaRepository.findSummaryByIdAndDiagramId(id, diagramId);
    }

    @Override
    public DiagramVersion copySnapshotFromDiagram(
            UUID versionId, UUID diagramId, int versionNumber, String note, UUID createdBy, Instant createdAt) {
        try {
            List<?> rows = prepareCopyInsert("""
                    insert into diagram_versions (id, diagram_id, version_number, data, note, created_by, created_at)
                    select :id, d.id, :versionNumber, d.data, :note, :createdBy, :createdAt
                    from diagrams d
                    where d.id = :diagramId
                    returning cast(data as text)
                    """, versionId, diagramId, versionNumber, note, createdBy, createdAt)
                    .getResultList();
            if (rows.isEmpty()) {
                throw new DiagramNotFoundException("Diagram not found: " + diagramId);
            }
            return new DiagramVersion(
                    versionId, diagramId, versionNumber,
                    DiagramData.fromStorage((String) rows.getFirst()), note, createdBy, createdAt);
        } catch (PersistenceException ex) {
            throw translateConstraintViolation(ex);
        }
    }

    @Override
    public DiagramVersionSummary copyBackupFromDiagram(
            UUID versionId, UUID diagramId, int versionNumber, String note, UUID createdBy, Instant createdAt) {
        try {
            int inserted = prepareCopyInsert("""
                    insert into diagram_versions (id, diagram_id, version_number, data, note, created_by, created_at)
                    select :id, d.id, :versionNumber, d.data, :note, :createdBy, :createdAt
                    from diagrams d
                    where d.id = :diagramId
                    """, versionId, diagramId, versionNumber, note, createdBy, createdAt)
                    .executeUpdate();
            if (inserted == 0) {
                throw new DiagramNotFoundException("Diagram not found: " + diagramId);
            }
            return new DiagramVersionSummary(versionId, diagramId, versionNumber, note, createdBy, createdAt);
        } catch (PersistenceException ex) {
            throw translateConstraintViolation(ex);
        }
    }

    @Override
    public Diagram restoreDiagramFromVersion(UUID diagramId, UUID versionId, UUID updatedBy, Instant updatedAt) {
        NativeQuery<?> query = entityManager.createNativeQuery("""
                update diagrams d
                set data = v.data,
                    version = d.version + 1,
                    updated_by = :updatedBy,
                    updated_at = :updatedAt
                from diagram_versions v
                where d.id = :diagramId
                  and v.id = :versionId
                  and v.diagram_id = :diagramId
                returning d.id, d.title, d.diagram_type, cast(d.data as text), d.version,
                          d.is_public, d.owner_id, d.updated_by, d.created_at, d.updated_at
                """)
                .unwrap(NativeQuery.class);
        query.setParameter("updatedBy", updatedBy, UUID.class);
        query.setParameter("updatedAt", updatedAt, Instant.class);
        query.setParameter("diagramId", diagramId, UUID.class);
        query.setParameter("versionId", versionId, UUID.class);
        List<?> rows = query.getResultList();
        entityManager.clear();
        if (rows.isEmpty()) {
            throw new NotFoundException("Version not found: " + versionId);
        }
        Object[] row = (Object[]) rows.getFirst();
        return new Diagram(
                toUuid(row[0]),
                (String) row[1],
                DiagramType.valueOf((String) row[2]),
                DiagramData.fromStorage((String) row[3]),
                ((Number) row[4]).intValue(),
                Boolean.TRUE.equals(row[5]),
                toUuid(row[6]),
                toUuid(row[7]),
                toInstant(row[8]),
                toInstant(row[9]));
    }

    private NativeQuery<?> prepareCopyInsert(
            String sql,
            UUID versionId,
            UUID diagramId,
            int versionNumber,
            String note,
            UUID createdBy,
            Instant createdAt) {
        NativeQuery<?> query = entityManager.createNativeQuery(sql).unwrap(NativeQuery.class);
        query.setParameter("id", versionId, UUID.class);
        query.setParameter("diagramId", diagramId, UUID.class);
        query.setParameter("versionNumber", versionNumber, Integer.class);
        query.setParameter("note", note, String.class);
        query.setParameter("createdBy", createdBy, UUID.class);
        query.setParameter("createdAt", createdAt, Instant.class);
        return query;
    }

    private RuntimeException translateConstraintViolation(PersistenceException ex) {
        // Lưới an toàn: bình thường lockDiagram đã xếp hàng các yêu cầu nên không trùng số thứ tự
        if (ex instanceof ConstraintViolationException || ex.getCause() instanceof ConstraintViolationException) {
            return new ConflictException("Another version was saved at the same time, please retry");
        }
        return ex;
    }

    private static UUID toUuid(Object value) {
        if (value == null) {
            return null;
        }
        return value instanceof UUID uuid ? uuid : UUID.fromString(value.toString());
    }

    private static Instant toInstant(Object value) {
        return switch (value) {
            case null -> null;
            case Instant instant -> instant;
            case Timestamp timestamp -> timestamp.toInstant();
            case OffsetDateTime offsetDateTime -> offsetDateTime.toInstant();
            default -> Instant.parse(value.toString());
        };
    }

    @Override
    public int maxVersionNumber(UUID diagramId) {
        return jpaRepository.maxVersionNumber(diagramId);
    }
}
