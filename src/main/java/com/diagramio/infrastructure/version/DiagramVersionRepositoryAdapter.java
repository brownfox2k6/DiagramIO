package com.diagramio.infrastructure.version;

import com.diagramio.domain.exception.ConflictException;
import com.diagramio.domain.version.DiagramVersion;
import com.diagramio.domain.version.DiagramVersionRepository;
import com.diagramio.domain.version.DiagramVersionSummary;
import com.diagramio.domain.version.DiagramVersionSummaryPage;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.hibernate.exception.ConstraintViolationException;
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
            // Lưới an toàn: bình thường lockDiagram đã xếp hàng các yêu cầu nên không trùng số thứ tự
            if (ex instanceof ConstraintViolationException || ex.getCause() instanceof ConstraintViolationException) {
                throw new ConflictException("Another version was saved at the same time, please retry");
            }
            throw ex;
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
    public int maxVersionNumber(UUID diagramId) {
        return jpaRepository.maxVersionNumber(diagramId);
    }
}
