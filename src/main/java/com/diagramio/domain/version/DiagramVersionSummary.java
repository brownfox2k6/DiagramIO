package com.diagramio.domain.version;

import java.time.Instant;
import java.util.UUID;

public record DiagramVersionSummary(UUID id, UUID diagramId, int versionNumber, String note, UUID createdBy,
                                    Instant createdAt) {

    public static DiagramVersionSummary from(DiagramVersion version) {
        return new DiagramVersionSummary(version.id(), version.diagramId(), version.versionNumber(),
                version.note(), version.createdBy(), version.createdAt());
    }
}
