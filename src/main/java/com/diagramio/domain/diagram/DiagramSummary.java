package com.diagramio.domain.diagram;

import java.time.Instant;
import java.util.UUID;

public record DiagramSummary(
        UUID id,
        String title,
        DiagramType diagramType,
        Integer version,
        boolean isPublic,
        UUID ownerId,
        UUID updatedBy,
        Instant createdAt,
        Instant updatedAt) {

    public static DiagramSummary from(Diagram diagram) {
        return new DiagramSummary(diagram.getId(), diagram.getTitle(), diagram.getDiagramType(),
                diagram.getVersion(), diagram.isPublic(), diagram.getOwnerId(), diagram.getUpdatedBy(),
                diagram.getCreatedAt(), diagram.getUpdatedAt());
    }
}
