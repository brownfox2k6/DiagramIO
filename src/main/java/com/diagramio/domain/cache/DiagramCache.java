package com.diagramio.domain.cache;

import com.diagramio.domain.diagram.Diagram;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

/** Cổng cache thuần Java cho sơ đồ, tách biệt hoàn toàn khỏi hạ tầng Redis. */
public interface DiagramCache {

    Optional<Diagram> get(UUID diagramId);

    void put(Diagram diagram, Duration ttl);

    void evict(UUID diagramId);
}
