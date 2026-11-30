package com.diagramio.infrastructure.diagram;

import java.time.Instant;
import java.util.UUID;

/** Interface projection for the diagram list's nine metadata columns. */
public interface DiagramSummaryProjection {
    UUID getId();

    String getTitle();

    String getDiagramType();

    Integer getVersion();

    boolean getIsPublic();

    UUID getOwnerId();

    UUID getUpdatedBy();

    Instant getCreatedAt();

    Instant getUpdatedAt();
}
