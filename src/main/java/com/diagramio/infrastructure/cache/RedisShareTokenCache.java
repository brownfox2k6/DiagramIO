package com.diagramio.infrastructure.cache;

import com.diagramio.domain.access.ShareRole;
import com.diagramio.domain.cache.ShareTokenCache;
import com.diagramio.domain.share.DiagramShare;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

/** Adapter Redis cho ShareTokenCache; băm SHA-256 khóa token và fallback an toàn về DB khi Redis sự cố. */
public class RedisShareTokenCache implements ShareTokenCache {

    private static final Logger log = LoggerFactory.getLogger(RedisShareTokenCache.class);
    private static final String CACHE_NAME = "share_token";
    private static final String KEY_PREFIX = "diagramio:share-token:";
    private static final String DIAGRAM_SHARES_PREFIX = "diagramio:diagram-shares:";

    private final StringRedisTemplate redisTemplate;
    private final CacheMetrics metrics;
    private final RedisJsonCacheSupport support;

    public RedisShareTokenCache(StringRedisTemplate redisTemplate, ObjectMapper objectMapper, CacheMetrics metrics) {
        this.redisTemplate = redisTemplate;
        this.metrics = metrics;
        this.support = new RedisJsonCacheSupport(CACHE_NAME, KEY_PREFIX, redisTemplate, objectMapper, metrics);
    }

    @Override
    public Optional<DiagramShare> get(String shareToken) {
        if (shareToken == null || shareToken.isBlank()) {
            return Optional.empty();
        }
        return support.get(tokenKey(shareToken), CachedShare.class, cached -> new DiagramShare(
                cached.id(),
                cached.diagramId(),
                cached.shareToken(),
                ShareRole.from(cached.role()),
                cached.createdAt()));
    }

    @Override
    public void put(DiagramShare share, Duration ttl) {
        if (share == null || share.getShareToken() == null || share.getShareToken().isBlank()
                || ttl == null || ttl.isZero() || ttl.isNegative()) {
            return;
        }
        String hashed = tokenKey(share.getShareToken());
        CachedShare payload = new CachedShare(
                share.getId(),
                share.getDiagramId(),
                share.getShareToken(),
                share.getRole().value(),
                share.getCreatedAt());
        support.put(hashed, payload, ttl);
        if (share.getDiagramId() != null) {
            try {
                String indexKey = DIAGRAM_SHARES_PREFIX + share.getDiagramId();
                redisTemplate.opsForSet().add(indexKey, hashed);
                redisTemplate.expire(indexKey, ttl.plusMinutes(1));
            } catch (Exception ex) {
                log.warn("Redis cache [{}] diagram index update failed: {}", CACHE_NAME, ex.getMessage());
                metrics.recordError(CACHE_NAME);
            }
        }
    }

    @Override
    public void evict(String shareToken) {
        if (shareToken == null || shareToken.isBlank()) {
            return;
        }
        support.evict(tokenKey(shareToken));
    }

    @Override
    public void evictByDiagramId(UUID diagramId) {
        if (diagramId == null) {
            return;
        }
        support.runAfterCommitOrNow(() -> doEvictByDiagramId(diagramId));
    }

    private void doEvictByDiagramId(UUID diagramId) {
        try {
            String indexKey = DIAGRAM_SHARES_PREFIX + diagramId;
            Set<String> hashes = redisTemplate.opsForSet().members(indexKey);
            List<String> keys = new ArrayList<>();
            keys.add(indexKey);
            if (hashes != null) {
                for (String hash : hashes) {
                    keys.add(KEY_PREFIX + hash);
                }
            }
            Long deleted = redisTemplate.delete(keys);
            if (deleted != null && deleted > 0) {
                metrics.recordEviction(CACHE_NAME);
            }
        } catch (Exception ex) {
            log.error("Redis cache [{}] diagram-level evict failed (entries may remain cached until TTL): {}",
                    CACHE_NAME, ex.getMessage());
            metrics.recordError(CACHE_NAME);
        }
    }

    private static String tokenKey(String shareToken) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(shareToken.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private record CachedShare(
            UUID id,
            UUID diagramId,
            String shareToken,
            String role,
            Instant createdAt) {
    }
}
