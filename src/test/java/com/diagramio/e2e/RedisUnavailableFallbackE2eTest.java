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
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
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

    @Autowired
    private MeterRegistry meterRegistry;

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

    @Test
    void getAndPutDiagramFallBackGracefullyToPostgresWhenRedisIsUnreachable() {
        double errorsBefore = diagramErrorCount();
        Actor owner = registerAndLogin();
        String id = createDiagramId(owner);
        String token = shareToken(owner, id, "view");

        Res firstGet = get(API + "/diagrams/" + id).as(owner).send();
        assertStatus(firstGet, 200);
        assertThat(firstGet.json().path("version").asInt()).isEqualTo(1);

        JsonNode updatedPayload = dataWith("fallback-data");
        Res putRes = updateDiagram(owner, id, "Fallback Title", "UML", 1, updatedPayload, false);
        assertStatus(putRes, 200);
        assertThat(putRes.json().path("version").asInt()).isEqualTo(2);

        Res secondGet = get(API + "/diagrams/" + id).as(owner).send();
        assertStatus(secondGet, 200);
        assertThat(secondGet.json().path("data")).isEqualTo(updatedPayload);

        Res shareGet = get(API + "/shares/" + token).send();
        assertStatus(shareGet, 200);
        assertThat(shareGet.json().path("data")).isEqualTo(updatedPayload);

        String snapId = createVersion(owner, id, "fallback-snap").path("id").asText();
        Res restoreRes = post(API + "/diagrams/" + id + "/versions/" + snapId + "/restore").as(owner).send();
        assertStatus(restoreRes, 200);
        assertStatus(delete(API + "/diagrams/" + id).as(owner).send(), 204);

        assertThat(diagramErrorCount() - errorsBefore).isGreaterThanOrEqualTo(3.0);
    }

    @Test
    void shareTokenHeaderAuthFallsBackGracefullyToPostgresWhenRedisIsUnreachable() {
        double errorsBefore = shareTokenErrorCount();
        Actor owner = registerAndLogin();
        String id = createDiagramId(owner);
        JsonNode share = createShare(owner, id, "edit");
        String shareId = share.path("id").asText();
        String token = share.path("shareToken").asText();

        assertStatus(get(API + "/diagrams/" + id).share(token).send(), 200);
        assertStatus(updateDiagram(Actor.shareOnly(token), id, "Fallback Share Edit", "UML",
                1, dataWith("via-share"), null), 200);

        Res patchRes = patch(API + "/diagrams/" + id + "/shares/" + shareId)
                .as(owner).json(obj("role", "view")).send();
        assertStatus(patchRes, 200);
        assertError(updateDiagram(Actor.shareOnly(token), id, "Should Be Forbidden", "UML",
                2, dataWith("denied"), null), 403);

        assertStatus(delete(API + "/diagrams/" + id + "/shares/" + shareId).as(owner).send(), 204);
        assertError(get(API + "/shares/" + token).send(), 404);

        assertThat(shareTokenErrorCount() - errorsBefore).isGreaterThanOrEqualTo(2.0);
    }

    private double diagramErrorCount() {
        return errorCount("diagram");
    }

    private double shareTokenErrorCount() {
        return errorCount("share_token");
    }

    private double errorCount(String cacheName) {
        Counter counter = meterRegistry.find("diagramio.cache.requests")
                .tags("cache", cacheName, "result", "error")
                .counter();
        return counter != null ? counter.count() : 0.0;
    }
}
