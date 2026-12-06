package com.diagramio.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import com.diagramio.domain.cache.DiagramCache;
import com.diagramio.e2e.SqlStatementRecorder.CapturedCall;
import com.fasterxml.jackson.databind.JsonNode;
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

    @Test
    void repeatedReadsServeFromRedisWithZeroDiagramSelectsForDiagramAndShareEndpoints() {
        Actor owner = registerAndLogin();
        String id = createDiagramId(owner);
        JsonNode hotPayload = dataWith("hot-node");
        setData(owner, id, hotPayload);
        String token = shareToken(owner, id, "view");
        diagramCache.evict(UUID.fromString(id));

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

        CapturedCall<Res> publicShareRead = sqlRecorder.capture(
                () -> get(API + "/shares/" + token).send());
        assertStatus(publicShareRead.result(), 200);
        assertThat(publicShareRead.result().json().path("data")).isEqualTo(hotPayload);
        assertThat(diagramSelectCount(publicShareRead)).isZero();

        Res metricsRes = get("/actuator/prometheus")
                .header("Accept", "text/plain; version=0.0.4; charset=utf-8")
                .send();
        assertStatus(metricsRes, 200);
        assertThat(metricsRes.body())
                .contains("diagramio_cache_requests_total")
                .contains("cache=\"diagram\"")
                .contains("result=\"hit\"")
                .contains("result=\"miss\"");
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

    private static long diagramSelectCount(CapturedCall<Res> call) {
        return call.statements().stream()
                .map(sql -> sql.toLowerCase(Locale.ROOT))
                .filter(sql -> sql.contains("select ") && sql.contains(" from diagrams"))
                .count();
    }
}
