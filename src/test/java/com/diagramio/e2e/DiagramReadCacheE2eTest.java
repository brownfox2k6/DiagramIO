package com.diagramio.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import com.diagramio.domain.cache.DiagramCache;
import com.diagramio.e2e.SqlStatementRecorder.CapturedCall;
import com.fasterxml.jackson.databind.JsonNode;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.Arrays;
import java.util.Locale;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "diagramio.features.read-cache=true",
                "spring.data.redis.timeout=150ms",
                "diagramio.cache.diagram-ttl-seconds=300"
        })
@Import(SqlStatementRecorder.Config.class)
class DiagramReadCacheE2eTest extends E2eTestBase {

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
    private SqlStatementRecorder sqlRecorder;

    @Autowired
    private DiagramCache diagramCache;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @Autowired
    private MeterRegistry meterRegistry;

    @Test
    void repeatedReadsServeFromRedisWithZeroDiagramSelectsForDiagramAndShareEndpoints() {
        Actor owner = registerAndLogin();
        String id = createDiagramId(owner);
        JsonNode hotPayload = dataWith("hot-node");
        setData(owner, id, hotPayload);
        String token = shareToken(owner, id, "view");
        diagramCache.evict(UUID.fromString(id));

        double hitsBefore = diagramCacheCount("hit");
        double missesBefore = diagramCacheCount("miss");

        CapturedCall<Res> firstRead = sqlRecorder.capture(
                () -> get(API + "/diagrams/" + id).as(owner).send());
        assertStatus(firstRead.result(), 200);
        assertThat(firstRead.result().json().path("data")).isEqualTo(hotPayload);
        assertThat(diagramSelectCount(firstRead)).isGreaterThanOrEqualTo(1);

        CapturedCall<Res> secondRead = sqlRecorder.capture(
                () -> get(API + "/diagrams/" + id).as(owner).send());
        assertStatus(secondRead.result(), 200);
        assertThat(secondRead.result().json().path("data")).isEqualTo(hotPayload);
        assertThat(diagramSelectCount(secondRead)).isZero();

        diagramCache.evict(UUID.fromString(id));

        CapturedCall<Res> firstShareRead = sqlRecorder.capture(
                () -> get(API + "/shares/" + token).send());
        assertStatus(firstShareRead.result(), 200);
        assertThat(firstShareRead.result().json().path("data")).isEqualTo(hotPayload);
        assertThat(diagramSelectCount(firstShareRead)).isGreaterThanOrEqualTo(1);

        CapturedCall<Res> secondShareRead = sqlRecorder.capture(
                () -> get(API + "/shares/" + token).send());
        assertStatus(secondShareRead.result(), 200);
        assertThat(secondShareRead.result().json().path("data")).isEqualTo(hotPayload);
        assertThat(diagramSelectCount(secondShareRead)).isZero();

        assertThat(diagramCacheCount("miss") - missesBefore).isGreaterThanOrEqualTo(2.0);
        assertThat(diagramCacheCount("hit") - hitsBefore).isGreaterThanOrEqualTo(2.0);

        Res metricsRes = get("/actuator/prometheus")
                .header("Accept", "text/plain; version=0.0.4; charset=utf-8")
                .send();
        assertStatus(metricsRes, 200);
        assertThat(Arrays.asList(metricsRes.body().split("\n")))
                .anyMatch(line -> line.startsWith("diagramio_cache_requests_total{")
                        && line.contains("cache=\"diagram\"")
                        && line.contains("result=\"hit\""));
    }

    @Test
    void cachedPublicAndSharedDiagramsServeAuthorizedCallersWithZeroDiagramSelects() {
        Actor owner = registerAndLogin();
        String sharedId = createDiagramId(owner);
        JsonNode sharedPayload = dataWith("shared-cached");
        setData(owner, sharedId, sharedPayload);
        String viewToken = shareToken(owner, sharedId, "view");

        assertStatus(get(API + "/diagrams/" + sharedId).as(owner).send(), 200);
        CapturedCall<Res> shareHeaderHit = sqlRecorder.capture(
                () -> get(API + "/diagrams/" + sharedId).share(viewToken).send());
        assertStatus(shareHeaderHit.result(), 200);
        assertThat(shareHeaderHit.result().json().path("data")).isEqualTo(sharedPayload);
        assertThat(diagramSelectCount(shareHeaderHit)).isZero();

        String publicId = createDiagramId(owner);
        JsonNode publicPayload = dataWith("public-cached");
        setData(owner, publicId, publicPayload);
        setPublic(owner, publicId, true);

        assertStatus(get(API + "/diagrams/" + publicId).as(owner).send(), 200);
        CapturedCall<Res> anonymousPublicHit = sqlRecorder.capture(
                () -> get(API + "/diagrams/" + publicId).send());
        assertStatus(anonymousPublicHit.result(), 200);
        assertThat(anonymousPublicHit.result().json().path("data")).isEqualTo(publicPayload);
        assertThat(diagramSelectCount(anonymousPublicHit)).isZero();
    }

    @Test
    void cachedPrivateDiagramStillEnforces401And403() {
        Actor owner = registerAndLogin();
        Actor stranger = registerAndLogin();
        String id = createDiagramId(owner);
        setData(owner, id, dataWith("secret-node"));
        String otherDiagramId = createDiagramId(owner);
        String otherShareToken = shareToken(owner, otherDiagramId, "edit");

        assertStatus(get(API + "/diagrams/" + id).as(owner).send(), 200);

        Res anonymous = get(API + "/diagrams/" + id).send();
        assertError(anonymous, 401);
        assertThat(anonymous.body()).doesNotContain("\"nodes\"");

        Res otherUser = get(API + "/diagrams/" + id).as(stranger).send();
        assertError(otherUser, 403);
        assertThat(otherUser.body()).doesNotContain("\"nodes\"");

        Res wrongShare = get(API + "/diagrams/" + id).share(otherShareToken).send();
        assertStatusIn(wrongShare, 401, 403);
        assertErrorBody(wrongShare);
        assertThat(wrongShare.body()).doesNotContain("\"nodes\"");
    }

    @Test
    void readAfterWriteAndRollbackSafetyAcrossPutRestoreAndDelete() {
        Actor owner = registerAndLogin();
        JsonNode created = createDiagram(owner, "UML", "Cache Consistency");
        String id = created.path("id").asText();
        UUID diagramUuid = UUID.fromString(id);

        // Warm cache at version 1
        assertStatus(get(API + "/diagrams/" + id).as(owner).send(), 200);

        // PUT v1 -> v2 evicts cache -> GET reads version 2 & repopulates cache
        JsonNode v2Payload = dataWith("v2-data");
        Res putV2 = updateDiagram(owner, id, "Cache Consistency", "UML", 1, v2Payload, false);
        assertStatus(putV2, 200);
        assertThat(putV2.json().path("version").asInt()).isEqualTo(2);

        Res getAfterPut = get(API + "/diagrams/" + id).as(owner).send();
        assertStatus(getAfterPut, 200);
        assertThat(getAfterPut.json().path("version").asInt()).isEqualTo(2);
        assertThat(getAfterPut.json().path("data")).isEqualTo(v2Payload);

        // Stale PUT (409) does NOT evict cache -> next GET stays a cache hit with v2
        assertError(updateDiagram(owner, id, "Stale", "UML", 1, dataWith("stale"), false), 409);
        CapturedCall<Res> hitAfter409 = sqlRecorder.capture(
                () -> get(API + "/diagrams/" + id).as(owner).send());
        assertStatus(hitAfter409.result(), 200);
        assertThat(hitAfter409.result().json().path("version").asInt()).isEqualTo(2);
        assertThat(hitAfter409.result().json().path("data")).isEqualTo(v2Payload);
        assertThat(diagramSelectCount(hitAfter409)).isZero();

        // Snapshot v2, PUT v2 -> v3, warm cache, then restore -> GET must see v2 data at version 4
        String snapV2Id = createVersion(owner, id, "snap-v2").path("id").asText();
        assertStatus(updateDiagram(owner, id, "Cache Consistency", "UML", 2, dataWith("v3-data"), false), 200);
        assertStatus(get(API + "/diagrams/" + id).as(owner).send(), 200);

        Res restoreRes = post(API + "/diagrams/" + id + "/versions/" + snapV2Id + "/restore").as(owner).send();
        assertStatus(restoreRes, 200);
        Res getAfterRestore = get(API + "/diagrams/" + id).as(owner).send();
        assertStatus(getAfterRestore, 200);
        assertThat(getAfterRestore.json().path("version").asInt()).isEqualTo(4);
        assertThat(getAfterRestore.json().path("data")).isEqualTo(v2Payload);

        // Failed restore (404 rollback) must NOT evict the cached diagram
        Res failedRestore = post(API + "/diagrams/" + id + "/versions/" + UUID.randomUUID() + "/restore")
                .as(owner).send();
        assertError(failedRestore, 404);
        CapturedCall<Res> hitAfterFailedRestore = sqlRecorder.capture(
                () -> get(API + "/diagrams/" + id).as(owner).send());
        assertStatus(hitAfterFailedRestore.result(), 200);
        assertThat(hitAfterFailedRestore.result().json().path("version").asInt()).isEqualTo(4);
        assertThat(hitAfterFailedRestore.result().json().path("data")).isEqualTo(v2Payload);
        assertThat(diagramSelectCount(hitAfterFailedRestore)).isZero();

        // Rolled-back transaction must NOT evict the cached diagram
        transactionTemplate.executeWithoutResult(status -> {
            status.setRollbackOnly();
            diagramCache.evict(diagramUuid);
        });
        assertThat(diagramCache.get(diagramUuid)).isPresent();

        // DELETE evicts cache and subsequent GET returns 404
        assertStatus(delete(API + "/diagrams/" + id).as(owner).send(), 204);
        assertThat(diagramCache.get(diagramUuid)).isEmpty();
        assertError(get(API + "/diagrams/" + id).as(owner).send(), 404);
    }

    private double diagramCacheCount(String result) {
        Counter counter = meterRegistry.find("diagramio.cache.requests")
                .tags("cache", "diagram", "result", result)
                .counter();
        return counter != null ? counter.count() : 0.0;
    }

    private static long diagramSelectCount(CapturedCall<Res> call) {
        return call.statements().stream()
                .map(sql -> sql.toLowerCase(Locale.ROOT))
                .filter(sql -> sql.contains("select ") && sql.contains(" from diagrams"))
                .count();
    }
}
