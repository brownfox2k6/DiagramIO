package com.diagramio.domain.diagram;

import java.util.UUID;

/** The diagram fields used to evaluate permissions. */
public record DiagramMetadata(UUID id, UUID ownerId, boolean isPublic) {

    public static DiagramMetadata from(Diagram diagram) {
        return new DiagramMetadata(diagram.getId(), diagram.getOwnerId(), diagram.isPublic());
    }
}
