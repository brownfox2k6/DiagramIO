package com.diagramio.domain.cache;

import com.diagramio.domain.diagram.Diagram;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

/** Cổng cache thuần Java cho sơ đồ, tách biệt hoàn toàn khỏi hạ tầng Redis. */
public interface DiagramCache {

    Duration DEFAULT_TTL = Duration.ofMinutes(5);

    DiagramCache NO_OP = new DiagramCache() {
        @Override
        public Optional<Diagram> get(UUID diagramId) {
            return Optional.empty();
        }

        @Override
        public void put(Diagram diagram, Duration ttl) {
        }

        @Override
        public void evict(UUID diagramId) {
        }
    };

    Optional<Diagram> get(UUID diagramId);

    void put(Diagram diagram, Duration ttl);

    void evict(UUID diagramId);
}
