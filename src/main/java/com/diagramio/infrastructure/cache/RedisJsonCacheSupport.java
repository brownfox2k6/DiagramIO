package com.diagramio.infrastructure.cache;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.Optional;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Hỗ trợ đọc/ghi/xóa JSON trên Redis kèm ghi nhận metrics và fallback nhanh khi sự cố. */
final class RedisJsonCacheSupport {

    private static final Logger log = LoggerFactory.getLogger(RedisJsonCacheSupport.class);

    private final String cacheName;
    private final String keyPrefix;
    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;
    private final CacheMetrics metrics;

    RedisJsonCacheSupport(
            String cacheName,
            String keyPrefix,
            StringRedisTemplate redisTemplate,
            ObjectMapper objectMapper,
            CacheMetrics metrics) {
        this.cacheName = cacheName;
        this.keyPrefix = keyPrefix;
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
        this.metrics = metrics;
    }

    <P, D> Optional<D> get(String rawKey, Class<P> payloadType, Function<P, D> toDomain) {
        try {
            String raw = redisTemplate.opsForValue().get(keyPrefix + rawKey);
            if (raw == null) {
                metrics.recordMiss(cacheName);
                return Optional.empty();
            }
            P payload = objectMapper.readValue(raw, payloadType);
            D domain = toDomain.apply(payload);
            metrics.recordHit(cacheName);
            return Optional.of(domain);
        } catch (Exception ex) {
            log.warn("Redis cache [{}] get failed: {}", cacheName, ex.getMessage());
            metrics.recordError(cacheName);
            return Optional.empty();
        }
    }

    <P> void put(String rawKey, P payload, Duration ttl) {
        if (ttl == null || ttl.isZero() || ttl.isNegative()) {
            return;
        }
        try {
            redisTemplate.opsForValue().set(keyPrefix + rawKey, objectMapper.writeValueAsString(payload), ttl);
        } catch (Exception ex) {
            log.warn("Redis cache [{}] put failed: {}", cacheName, ex.getMessage());
            metrics.recordError(cacheName);
        }
    }

    void evict(String rawKey) {
        runAfterCommitOrNow(() -> doEvict(rawKey));
    }

    void runAfterCommitOrNow(Runnable action) {
        if (TransactionSynchronizationManager.isActualTransactionActive()
                && TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    action.run();
                }
            });
            return;
        }
        action.run();
    }

    private void doEvict(String rawKey) {
        try {
            if (Boolean.TRUE.equals(redisTemplate.delete(keyPrefix + rawKey))) {
                metrics.recordEviction(cacheName);
            }
        } catch (Exception ex) {
            log.error("Redis cache [{}] evict failed (entry may remain cached until TTL): {}",
                    cacheName, ex.getMessage());
            metrics.recordError(cacheName);
        }
    }
}
