package com.diagramio.infrastructure.diagram;

import com.diagramio.domain.diagram.Diagram;
import com.diagramio.domain.diagram.DiagramData;
import com.diagramio.domain.diagram.DiagramMetadata;
import com.diagramio.domain.diagram.DiagramRepository;
import com.diagramio.domain.diagram.DiagramSummary;
import com.diagramio.domain.diagram.DiagramSummaryPage;
import com.diagramio.domain.diagram.DiagramType;
import com.diagramio.domain.diagram.DiagramWriteMetadata;
import com.diagramio.domain.exception.OptimisticLockConflictException;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.hibernate.query.NativeQuery;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class DiagramRepositoryAdapter implements DiagramRepository {

    private static final Sort DEFAULT_LIST_SORT = Sort.by(Sort.Order.desc("updatedAt"), Sort.Order.desc("id"));

    private final DiagramJpaRepository repository;
    private final DiagramMapper mapper;
    private final EntityManager entityManager;

    public DiagramRepositoryAdapter(
            DiagramJpaRepository repository, DiagramMapper mapper, EntityManager entityManager) {
        this.repository = repository;
        this.mapper = mapper;
        this.entityManager = entityManager;
    }

    /**
     * Ghi ngay (saveAndFlush) để @Version kiểm tra và tăng version trong cùng lời gọi:
     * nếu người khác vừa ghi trước thì trả về 409 thay vì lỗi lúc commit.
     */
    @Override
    public Diagram save(Diagram diagram) {
        try {
            return mapper.toDomain(repository.saveAndFlush(mapper.toEntity(diagram)));
        } catch (OptimisticLockingFailureException ex) {
            Integer currentVersion = repository.findById(diagram.getId()).map(DiagramEntity::getVersion).orElse(null);
            throw new OptimisticLockConflictException(diagram.getId(), diagram.getVersion(), currentVersion);
        }
    }

    @Override
    public Optional<Diagram> findById(UUID id) {
        return repository.findById(id).map(mapper::toDomain);
    }

    @Override
    public Optional<DiagramMetadata> findMetadataById(UUID id) {
        return repository.findMetadataById(id);
    }

    @Override
    public Optional<DiagramWriteMetadata> findWriteMetadataById(UUID id) {
        return repository.findWriteMetadataById(id);
    }

    @Override
    @Transactional
    public int updateIfVersionMatches(
            UUID id,
            String title,
            DiagramType diagramType,
            DiagramData data,
            boolean isPublic,
            UUID updatedBy,
            Instant updatedAt,
            int expectedVersion) {
        NativeQuery<?> query = entityManager.createNativeQuery("""
                update diagrams
                set title = :title,
                    diagram_type = :diagramType,
                    data = cast(:data as jsonb),
                    is_public = :isPublic,
                    updated_by = :updatedBy,
                    updated_at = :updatedAt,
                    version = version + 1
                where id = :id and version = :expectedVersion
                """)
                .unwrap(NativeQuery.class);
        query.setParameter("title", title, String.class);
        query.setParameter("diagramType", diagramType.name(), String.class);
        query.setParameter("data", data.json(), String.class);
        query.setParameter("isPublic", isPublic, Boolean.class);
        query.setParameter("updatedBy", updatedBy, UUID.class);
        query.setParameter("updatedAt", updatedAt, Instant.class);
        query.setParameter("id", id, UUID.class);
        query.setParameter("expectedVersion", expectedVersion, Integer.class);
        int updatedRows = query.executeUpdate();
        entityManager.clear();
        return updatedRows;
    }

    @Override
    public List<Diagram> findByOwnerId(UUID ownerId, DiagramType diagramType, String title, int page, int size) {
        return findPage(ownerId, diagramType, title, PageRequest.of(page, size, DEFAULT_LIST_SORT))
                .map(mapper::toDomain)
                .getContent();
    }

    @Override
    public long countByOwnerId(UUID ownerId, DiagramType diagramType, String title) {
        return findPage(ownerId, diagramType, title, PageRequest.of(0, 1)).getTotalElements();
    }

    @Override
    public DiagramSummaryPage findSummaryPageByOwnerId(
            UUID ownerId, DiagramType diagramType, String title, int page, int size) {
        PageRequest pageRequest = PageRequest.of(page, size);
        boolean hasDiagramType = diagramType != null;
        String titleFilter = escapeLikeWildcards(title);
        boolean hasTitle = !titleFilter.isEmpty();

        List<DiagramSummaryProjection> projections;
        long totalElements;
        if (hasDiagramType && hasTitle) {
            String type = diagramType.name();
            projections = repository.findSummaryPageByOwnerIdAndDiagramTypeAndTitle(
                    ownerId, type, titleFilter, pageRequest);
            totalElements = repository.countSummariesByOwnerIdAndDiagramTypeAndTitle(ownerId, type, titleFilter);
        } else if (hasDiagramType) {
            String type = diagramType.name();
            projections = repository.findSummaryPageByOwnerIdAndDiagramType(ownerId, type, pageRequest);
            totalElements = repository.countSummariesByOwnerIdAndDiagramType(ownerId, type);
        } else if (hasTitle) {
            projections = repository.findSummaryPageByOwnerIdAndTitle(ownerId, titleFilter, pageRequest);
            totalElements = repository.countSummariesByOwnerIdAndTitle(ownerId, titleFilter);
        } else {
            projections = repository.findSummaryPageByOwnerId(ownerId, pageRequest);
            totalElements = repository.countSummariesByOwnerId(ownerId);
        }

        List<DiagramSummary> items = projections.stream()
                .map(this::toSummary)
                .toList();
        return new DiagramSummaryPage(items, totalElements);
    }

    @Override
    public List<Diagram> findPublicDiagrams(int page, int size) {
        return repository.findByIsPublicTrue(PageRequest.of(page, size, DEFAULT_LIST_SORT))
                .map(mapper::toDomain)
                .getContent();
    }

    @Override
    public long countPublicDiagrams() {
        return repository.findByIsPublicTrue(PageRequest.of(0, 1)).getTotalElements();
    }

    @Override
    public DiagramSummaryPage findPublicSummaryPage(int page, int size) {
        List<DiagramSummary> items = repository.findPublicSummaryPage(PageRequest.of(page, size))
                .stream()
                .map(this::toSummary)
                .toList();
        return new DiagramSummaryPage(items, repository.countPublicSummaries());
    }

    @Override
    public void deleteById(UUID id) {
        repository.deleteById(id);
    }

    @Override
    public void deleteByIdAndOwnerId(UUID id, UUID ownerId) {
        repository.deleteByIdAndOwnerId(id, ownerId);
    }

    private Page<DiagramEntity> findPage(
            UUID ownerId, DiagramType diagramType, String title, PageRequest pageRequest) {
        boolean hasDiagramType = diagramType != null;
        String titleFilter = escapeLikeWildcards(title);
        boolean hasTitle = !titleFilter.isEmpty();

        if (hasDiagramType && hasTitle) {
            return repository.findByOwnerIdAndDiagramTypeAndTitleContainingIgnoreCase(
                    ownerId, diagramType.name(), titleFilter, pageRequest);
        }
        if (hasDiagramType) {
            return repository.findByOwnerIdAndDiagramType(ownerId, diagramType.name(), pageRequest);
        }
        if (hasTitle) {
            return repository.findByOwnerIdAndTitleContainingIgnoreCase(ownerId, titleFilter, pageRequest);
        }
        return repository.findByOwnerId(ownerId, pageRequest);
    }

    private DiagramSummary toSummary(DiagramSummaryProjection projection) {
        return new DiagramSummary(projection.getId(), projection.getTitle(),
                DiagramType.valueOf(projection.getDiagramType()), projection.getVersion(),
                projection.getIsPublic(), projection.getOwnerId(), projection.getUpdatedBy(),
                projection.getCreatedAt(), projection.getUpdatedAt());
    }

    private String escapeLikeWildcards(String title) {
        if (title == null || title.isBlank()) {
            return "";
        }
        return title.trim().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }
}
