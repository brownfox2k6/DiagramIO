package com.diagramio.infrastructure.diagram;

import com.diagramio.domain.diagram.Diagram;
import com.diagramio.domain.diagram.DiagramMetadata;
import com.diagramio.domain.diagram.DiagramRepository;
import com.diagramio.domain.diagram.DiagramSummary;
import com.diagramio.domain.diagram.DiagramSummaryPage;
import com.diagramio.domain.diagram.DiagramType;
import com.diagramio.domain.exception.OptimisticLockConflictException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Repository;

@Repository
public class DiagramRepositoryAdapter implements DiagramRepository {

    private final DiagramJpaRepository repository;
    private final DiagramMapper mapper;

    public DiagramRepositoryAdapter(DiagramJpaRepository repository, DiagramMapper mapper) {
        this.repository = repository;
        this.mapper = mapper;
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
    public List<Diagram> findByOwnerId(UUID ownerId, DiagramType diagramType, String title, int page, int size) {
        return findPage(ownerId, diagramType, title, PageRequest.of(page, size))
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
        String type = diagramType == null ? null : diagramType.name();
        String titleFilter = escapeLikeWildcards(title);
        List<DiagramSummary> items = repository.findSummaryPageByOwnerId(
                        ownerId, type, titleFilter, PageRequest.of(page, size))
                .stream()
                .map(this::toSummary)
                .toList();
        long totalElements = repository.countSummariesByOwnerId(ownerId, type, titleFilter);
        return new DiagramSummaryPage(items, totalElements);
    }

    @Override
    public List<Diagram> findPublicDiagrams(int page, int size) {
        return repository.findByIsPublicTrue(PageRequest.of(page, size))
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
        boolean hasTitle = title != null && !title.isBlank();

        if (hasDiagramType && hasTitle) {
            return repository.findByOwnerIdAndDiagramTypeAndTitleContainingIgnoreCase(
                    ownerId, diagramType.name(), title, pageRequest);
        }
        if (hasDiagramType) {
            return repository.findByOwnerIdAndDiagramType(ownerId, diagramType.name(), pageRequest);
        }
        if (hasTitle) {
            return repository.findByOwnerIdAndTitleContainingIgnoreCase(ownerId, title, pageRequest);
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
        return title.trim().replace("!", "!!").replace("%", "!%").replace("_", "!_");
    }
}
