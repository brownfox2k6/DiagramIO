package com.diagramio.domain.export;

import java.util.Optional;
import java.util.UUID;

public interface ExportJobRepository {
    Optional<ExportJob> find(UUID diagramId, UUID jobId);

    Optional<byte[]> findCompletedResult(UUID diagramId, UUID jobId);
}
