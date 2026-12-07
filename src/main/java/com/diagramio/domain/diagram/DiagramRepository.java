package com.diagramio.domain.diagram;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface DiagramRepository {
    Diagram save(Diagram diagram);

    Optional<Diagram> findById(UUID id);

    Optional<DiagramMetadata> findMetadataById(UUID id);

    Optional<DiagramWriteMetadata> findWriteMetadataById(UUID id);

    int updateIfVersionMatches(
            UUID id,
            String title,
            DiagramType diagramType,
            DiagramData data,
            boolean isPublic,
            UUID updatedBy,
            Instant updatedAt,
            int expectedVersion);

    /** diagramType null = không lọc theo loại; title rỗng = không tìm theo tên. */
    List<Diagram> findByOwnerId(UUID ownerId, DiagramType diagramType, String title, int page, int size);

    long countByOwnerId(UUID ownerId, DiagramType diagramType, String title);

    DiagramSummaryPage findSummaryPageByOwnerId(
            UUID ownerId, DiagramType diagramType, String title, int page, int size);

    List<Diagram> findPublicDiagrams(int page, int size);

    long countPublicDiagrams();

    DiagramSummaryPage findPublicSummaryPage(int page, int size);

    void deleteById(UUID id);

    void deleteByIdAndOwnerId(UUID id, UUID ownerId);
}
