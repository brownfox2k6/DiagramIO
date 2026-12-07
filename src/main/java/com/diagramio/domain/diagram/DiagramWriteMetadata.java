package com.diagramio.domain.diagram;

import java.time.Instant;
import java.util.UUID;

/** Lightweight metadata needed to authorize and execute diagram writes without loading JSONB data. */
public record DiagramWriteMetadata(UUID id, UUID ownerId, boolean isPublic, Integer version, Instant createdAt) {

    public static DiagramWriteMetadata from(Diagram diagram) {
        return new DiagramWriteMetadata(
                diagram.getId(), diagram.getOwnerId(), diagram.isPublic(), diagram.getVersion(), diagram.getCreatedAt());
    }

    public DiagramMetadata toMetadata() {
        return new DiagramMetadata(id, ownerId, isPublic);
    }
}
