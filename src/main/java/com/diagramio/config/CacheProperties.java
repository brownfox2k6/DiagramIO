package com.diagramio.config;

import com.diagramio.domain.cache.DiagramCache;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Cấu hình TTL cho các lớp cache Redis của DiagramIO. */
@ConfigurationProperties(prefix = "diagramio.cache")
public record CacheProperties(long diagramTtlSeconds) {

    public Duration diagramTtl() {
        return diagramTtlSeconds > 0 ? Duration.ofSeconds(diagramTtlSeconds) : DiagramCache.DEFAULT_TTL;
    }
}
