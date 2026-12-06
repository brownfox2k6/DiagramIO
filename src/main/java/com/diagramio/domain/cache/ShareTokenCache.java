package com.diagramio.domain.cache;

import com.diagramio.domain.share.DiagramShare;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

/** Cổng cache thuần Java cho tra cứu token chia sẻ, tách biệt hoàn toàn khỏi hạ tầng Redis. */
public interface ShareTokenCache {

    Duration DEFAULT_TTL = Duration.ofMinutes(5);

    ShareTokenCache NO_OP = new ShareTokenCache() {
        @Override
        public Optional<DiagramShare> get(String shareToken) {
            return Optional.empty();
        }

        @Override
        public void put(DiagramShare share, Duration ttl) {
        }

        @Override
        public void evict(String shareToken) {
        }

        @Override
        public void evictByDiagramId(UUID diagramId) {
        }
    };

    Optional<DiagramShare> get(String shareToken);

    void put(DiagramShare share, Duration ttl);

    void evict(String shareToken);

    void evictByDiagramId(UUID diagramId);
}
