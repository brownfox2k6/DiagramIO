package com.diagramio.infrastructure.cache;

import com.diagramio.domain.cache.DiagramCache;
import com.diagramio.domain.diagram.Diagram;
import com.diagramio.domain.diagram.DiagramData;
import com.diagramio.domain.diagram.DiagramType;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.redis.core.StringRedisTemplate;

/** Adapter Redis cho DiagramCache; tự động fallback về miss và ghi nhận error khi Redis sự cố. */
public class RedisDiagramCache implements DiagramCache {

    private static final String CACHE_NAME = "diagram";
    private static final String KEY_PREFIX = "diagramio:diagram:";

    private final RedisJsonCacheSupport support;

    public RedisDiagramCache(StringRedisTemplate redisTemplate, ObjectMapper objectMapper, CacheMetrics metrics) {
        this.support = new RedisJsonCacheSupport(CACHE_NAME, KEY_PREFIX, redisTemplate, objectMapper, metrics);
    }

    @Override
    public Optional<Diagram> get(UUID diagramId) {
        if (diagramId == null) {
            return Optional.empty();
        }
        return support.get(diagramId.toString(), CachedDiagram.class, cached -> new Diagram(
                cached.id(),
                cached.title(),
                DiagramType.valueOf(cached.diagramType()),
                DiagramData.fromStorage(cached.data()),
                cached.version(),
                cached.isPublic(),
                cached.ownerId(),
                cached.updatedBy(),
                cached.createdAt(),
                cached.updatedAt()));
    }

    @Override
    public void put(Diagram diagram, Duration ttl) {
        if (diagram == null || diagram.getId() == null) {
            return;
        }
        String dataJson = diagram.getData() == null ? DiagramData.EMPTY.json() : diagram.getData().json();
        CachedDiagram payload = new CachedDiagram(
                diagram.getId(),
                diagram.getTitle(),
                diagram.getDiagramType().name(),
                dataJson,
                diagram.getVersion(),
                diagram.isPublic(),
                diagram.getOwnerId(),
                diagram.getUpdatedBy(),
                diagram.getCreatedAt(),
                diagram.getUpdatedAt());
        support.put(diagram.getId().toString(), payload, ttl);
    }

    @Override
    public void evict(UUID diagramId) {
        if (diagramId == null) {
            return;
        }
        support.evict(diagramId.toString());
    }

    private record CachedDiagram(
            UUID id,
            String title,
            String diagramType,
            String data,
            Integer version,
            boolean isPublic,
            UUID ownerId,
            UUID updatedBy,
            Instant createdAt,
            Instant updatedAt) {
    }
}
