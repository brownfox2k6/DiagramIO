package com.diagramio.config;

import com.diagramio.domain.cache.DiagramCache;
import com.diagramio.domain.cache.ShareTokenCache;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Cấu hình TTL cho các lớp cache Redis của DiagramIO. */
@ConfigurationProperties(prefix = "diagramio.cache")
public record CacheProperties(long diagramTtlSeconds, long shareTokenTtlSeconds) {

    public Duration diagramTtl() {
        return diagramTtlSeconds > 0 ? Duration.ofSeconds(diagramTtlSeconds) : DiagramCache.DEFAULT_TTL;
    }

    public Duration shareTokenTtl() {
        return shareTokenTtlSeconds > 0 ? Duration.ofSeconds(shareTokenTtlSeconds) : ShareTokenCache.DEFAULT_TTL;
    }
}
