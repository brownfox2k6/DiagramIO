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

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "diagramio.features.read-cache=true",
                "diagramio.features.share-token-cache=true",
                "spring.data.redis.host=127.0.0.1",
                "spring.data.redis.port=1",
                "spring.data.redis.timeout=150ms"
        })
class RedisUnavailableFallbackE2eTest extends E2eTestBase {

    @Autowired
    private DiagramCache diagramCache;

    @Autowired
    private ShareTokenCache shareTokenCache;

    @Test
    void readinessIsDownWhileLivenessStaysUpWhenRedisIsUnreachable() {
        Res readiness = get("/actuator/health/readiness").send();
        assertStatus(readiness, 503);
        JsonNode readinessJson = readiness.json();
        assertThat(readinessJson.path("status").asText()).isEqualTo("DOWN");
        assertThat(readinessJson.has("components")).isFalse();
        assertThat(readinessJson.has("details")).isFalse();

        Res liveness = get("/actuator/health/liveness").send();
        assertStatus(liveness, 200);
        assertThat(liveness.json().path("status").asText()).isEqualTo("UP");
    }

    @Test
    void cacheOperationsFailFastAndRecordErrorMetricWhenRedisIsUnreachable() {
        UUID diagramId = UUID.randomUUID();
        Diagram sample = new Diagram(diagramId, "Unreachable", DiagramType.UML, DiagramData.EMPTY,
                1, false, UUID.randomUUID(), null, Instant.now(), Instant.now());

        assertThat(diagramCache.get(diagramId)).isEmpty();
        diagramCache.put(sample, Duration.ofSeconds(10));
        diagramCache.evict(diagramId);

        DiagramShare share = new DiagramShare(UUID.randomUUID(), diagramId, "tok-down", ShareRole.VIEW, Instant.now());
        assertThat(shareTokenCache.get("tok-down")).isEmpty();
        shareTokenCache.put(share, Duration.ofSeconds(10));
        shareTokenCache.evict("tok-down");

        Res metricsRes = get("/actuator/prometheus")
                .header("Accept", "text/plain; version=0.0.4; charset=utf-8")
                .send();
        assertStatus(metricsRes, 200);
        assertThat(metricsRes.body())
                .contains("diagramio_cache_requests_total")
                .contains("cache=\"diagram\"")
                .contains("cache=\"share_token\"")
                .contains("result=\"error\"");
    }
}
