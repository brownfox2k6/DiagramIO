package com.diagramio.domain.export;

import com.diagramio.domain.diagram.DiagramData;
import java.util.Optional;
import java.util.UUID;

public interface ExportQueuePort {
    record Claim(UUID id, ExportFormat format, DiagramData snapshot, int attempt) {}

    void enqueue(UUID diagramId, ExportJob job, int expectedVersion);

    Optional<Claim> claim();

    void complete(Claim claim, byte[] result);

    void retryOrFail(Claim claim);

    void removeExpired();
}
