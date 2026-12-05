package com.diagramio.infrastructure.cache;

import com.diagramio.domain.access.ShareRole;
import com.diagramio.domain.cache.ShareTokenCache;
import com.diagramio.domain.share.DiagramShare;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.redis.core.StringRedisTemplate;

/** Adapter Redis cho ShareTokenCache; fallback an toàn về DB khi Redis không khả dụng. */
public class RedisShareTokenCache implements ShareTokenCache {

    private static final String CACHE_NAME = "share_token";
    private static final String KEY_PREFIX = "diagramio:share-token:";

    private final RedisJsonCacheSupport support;

    public RedisShareTokenCache(StringRedisTemplate redisTemplate, ObjectMapper objectMapper, CacheMetrics metrics) {
        this.support = new RedisJsonCacheSupport(CACHE_NAME, KEY_PREFIX, redisTemplate, objectMapper, metrics);
    }

    @Override
    public Optional<DiagramShare> get(String shareToken) {
        if (shareToken == null || shareToken.isBlank()) {
            return Optional.empty();
        }
        return support.get(shareToken, CachedShare.class, cached -> new DiagramShare(
                cached.id(),
                cached.diagramId(),
                cached.shareToken(),
                ShareRole.from(cached.role()),
                cached.createdAt()));
    }

    @Override
    public void put(DiagramShare share, Duration ttl) {
        if (share == null || share.getShareToken() == null || share.getShareToken().isBlank()) {
            return;
        }
        CachedShare payload = new CachedShare(
                share.getId(),
                share.getDiagramId(),
                share.getShareToken(),
                share.getRole().value(),
                share.getCreatedAt());
        support.put(share.getShareToken(), payload, ttl);
    }

    @Override
    public void evict(String shareToken) {
        if (shareToken == null || shareToken.isBlank()) {
            return;
        }
        support.evict(shareToken);
    }

    private record CachedShare(
            UUID id,
            UUID diagramId,
            String shareToken,
            String role,
            Instant createdAt) {
    }
}
