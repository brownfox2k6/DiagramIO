package com.diagramio.infrastructure.cache;

import com.diagramio.domain.cache.DiagramCache;
import com.diagramio.domain.diagram.Diagram;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

/** Cài đặt dự phòng (No-op) cho DiagramCache khi cờ readCache tắt (baseline C0). */
public class NoOpDiagramCache implements DiagramCache {

    @Override
    public Optional<Diagram> get(UUID diagramId) {
        return Optional.empty();
    }

    @Override
    public void put(Diagram diagram, Duration ttl) {
        // Không ghi cache khi feature flag tắt
    }

    @Override
    public void evict(UUID diagramId) {
        // Không xóa cache khi feature flag tắt
    }
}
