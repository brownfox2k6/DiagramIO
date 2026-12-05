package com.diagramio.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import com.diagramio.domain.access.ShareRole;
import com.diagramio.domain.cache.DiagramCache;
import com.diagramio.domain.cache.ShareTokenCache;
import com.diagramio.domain.diagram.Diagram;
import com.diagramio.domain.diagram.DiagramData;
import com.diagramio.domain.diagram.DiagramType;
import com.diagramio.domain.share.DiagramShare;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "diagramio.features.read-cache=true",
                "diagramio.features.share-token-cache=true",
                "spring.data.redis.timeout=150ms"
        })
class RedisCacheIntegrationTest extends E2eTestBase {

    static final GenericContainer<?> redis = new GenericContainer<>("redis:7-alpine")
            .withExposedPorts(6379);

    static {
        redis.start();
    }

    @DynamicPropertySource
    static void redisProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.data.redis.host", redis::getHost);
        registry.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
    }

    @Autowired
    private DiagramCache diagramCache;

    @Autowired
    private ShareTokenCache shareTokenCache;

    @Test
    void diagramAndShareTokenCachesSupportPutGetMissEvictTtlAndPrometheusMetrics() throws InterruptedException {
        UUID missingId = UUID.randomUUID();
        assertThat(diagramCache.get(missingId)).isEmpty();

        UUID diagramId = UUID.randomUUID();
        UUID ownerId = UUID.randomUUID();
        UUID updatedBy = UUID.randomUUID();
        Instant createdAt = Instant.parse("2026-12-06T01:00:00.123456Z");
        Instant updatedAt = Instant.parse("2026-12-06T02:00:00.654321Z");
        Diagram diagram = new Diagram(
                diagramId,
                "Redis Cached ERD",
                DiagramType.ERD,
                DiagramData.of("{\"nodes\":[{\"id\":\"n1\"}],\"edges\":[]}"),
                3,
                true,
                ownerId,
                updatedBy,
                createdAt,
                updatedAt);

        diagramCache.put(diagram, Duration.ofSeconds(30));
        assertThat(diagramCache.get(diagramId)).hasValueSatisfying(cached -> {
            assertThat(cached.getId()).isEqualTo(diagramId);
            assertThat(cached.getTitle()).isEqualTo("Redis Cached ERD");
            assertThat(cached.getDiagramType()).isEqualTo(DiagramType.ERD);
            assertThat(cached.getData()).isEqualTo(diagram.getData());
            assertThat(cached.getVersion()).isEqualTo(3);
            assertThat(cached.isPublic()).isTrue();
            assertThat(cached.getOwnerId()).isEqualTo(ownerId);
            assertThat(cached.getUpdatedBy()).isEqualTo(updatedBy);
            assertThat(cached.getCreatedAt()).isEqualTo(createdAt);
            assertThat(cached.getUpdatedAt()).isEqualTo(updatedAt);
        });

        diagramCache.evict(diagramId);
        assertThat(diagramCache.get(diagramId)).isEmpty();

        UUID ttlDiagramId = UUID.randomUUID();
        diagramCache.put(
                new Diagram(ttlDiagramId, "Short TTL", DiagramType.UML, DiagramData.EMPTY,
                        1, false, ownerId, null, createdAt, updatedAt),
                Duration.ofMillis(120));
        long deadline = System.nanoTime() + Duration.ofSeconds(3).toNanos();
        while (diagramCache.get(ttlDiagramId).isPresent() && System.nanoTime() < deadline) {
            Thread.sleep(40);
        }
        assertThat(diagramCache.get(ttlDiagramId)).isEmpty();

        String missingToken = "missing-" + UUID.randomUUID();
        assertThat(shareTokenCache.get(missingToken)).isEmpty();

        String token = "tok-" + UUID.randomUUID();
        DiagramShare share = new DiagramShare(UUID.randomUUID(), diagramId, token, ShareRole.EDIT, createdAt);
        shareTokenCache.put(share, Duration.ofSeconds(30));
        assertThat(shareTokenCache.get(token)).hasValueSatisfying(cached -> {
            assertThat(cached.getId()).isEqualTo(share.getId());
            assertThat(cached.getDiagramId()).isEqualTo(diagramId);
            assertThat(cached.getShareToken()).isEqualTo(token);
            assertThat(cached.getRole()).isEqualTo(ShareRole.EDIT);
            assertThat(cached.getCreatedAt()).isEqualTo(createdAt);
        });

        shareTokenCache.evict(token);
        assertThat(shareTokenCache.get(token)).isEmpty();

        Res metricsRes = get("/actuator/prometheus")
                .header("Accept", "text/plain; version=0.0.4; charset=utf-8")
                .send();
        assertStatus(metricsRes, 200);
        String body = metricsRes.body();
        assertThat(body).contains("diagramio_cache_requests_total");
        assertThat(body).contains("cache=\"diagram\"");
        assertThat(body).contains("cache=\"share_token\"");
        assertThat(body).contains("result=\"hit\"");
        assertThat(body).contains("result=\"miss\"");
        assertThat(body).contains("diagramio_cache_evictions_total");
    }

    @Test
    void readinessAndLivenessAreUpWhenRedisFlagsEnabledAndRedisIsReachable() {
        Res readiness = get("/actuator/health/readiness").send();
        assertStatus(readiness, 200);
        JsonNode readinessJson = readiness.json();
        assertThat(readinessJson.path("status").asText()).isEqualTo("UP");
        assertThat(readinessJson.has("components")).isFalse();
        assertThat(readinessJson.has("details")).isFalse();

        Res liveness = get("/actuator/health/liveness").send();
        assertStatus(liveness, 200);
        assertThat(liveness.json().path("status").asText()).isEqualTo("UP");
    }
}
