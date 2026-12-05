package com.diagramio.domain.cache;

import com.diagramio.domain.share.DiagramShare;
import java.time.Duration;
import java.util.Optional;

/** Cổng cache thuần Java cho tra cứu token chia sẻ, tách biệt hoàn toàn khỏi hạ tầng Redis. */
public interface ShareTokenCache {

    Optional<DiagramShare> get(String shareToken);

    void put(DiagramShare share, Duration ttl);

    void evict(String shareToken);
}
