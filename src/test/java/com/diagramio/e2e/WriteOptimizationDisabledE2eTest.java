package com.diagramio.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import com.diagramio.domain.FeatureFlags;
import com.diagramio.e2e.SqlStatementRecorder.CapturedCall;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "diagramio.features.write-optimization=false")
@Import(SqlStatementRecorder.Config.class)
class WriteOptimizationDisabledE2eTest extends E2eTestBase {

    @Autowired
    private FeatureFlags featureFlags;

    @Autowired
    private SqlStatementRecorder sqlRecorder;

    @Test
    void disabledFlagPreservesPhaseOneSqlCountsDataReadsAndConcurrencySemantics() throws Exception {
        assertThat(featureFlags.writeOptimization()).isFalse();
        Actor owner = registerAndLogin();
        String diagramId = createDiagramId(owner);
        JsonNode seed = setData(owner, diagramId, dataWith("C0-SEED"));

        // 1. PUT keeps baseline C0 behavior: 3 SQL (SELECT + merge SELECT + UPDATE), 2 data reads, 1 data write
        CapturedCall<Res> putCall = sqlRecorder.capture(() ->
                updateDiagram(owner, diagramId, "C0 Updated", "UML",
                        seed.path("version").asInt(), dataWith("C0-PUT"), false));
        assertStatus(putCall.result(), 200);
        assertThat(putCall.totalStatements()).isEqualTo(3);
        assertThat(putCall.dataReadCount()).isEqualTo(2);
        assertThat(putCall.dataWriteCount()).isEqualTo(1);

        // Concurrent PUT race returns 200 + 409
        int raceVersion = putCall.result().json().path("version").asInt();
        List<Res> raceResults = runPairConcurrently(
                () -> updateDiagram(owner, diagramId, "Race A", "UML", raceVersion, dataWith("R-A"), false),
                () -> updateDiagram(owner, diagramId, "Race B", "UML", raceVersion, dataWith("R-B"), false));
        assertThat(raceResults).extracting(Res::status).containsExactlyInAnyOrder(200, 409);

        // 2. POST /versions keeps baseline C0 behavior: 4 SQL, 1 data read, 1 data write
        CapturedCall<Res> versionCall = sqlRecorder.capture(() ->
                post(API + "/diagrams/" + diagramId + "/versions")
                        .as(owner)
                        .json(obj("note", "c0-snap"))
                        .send());
        assertStatus(versionCall.result(), 201);
        assertThat(versionCall.totalStatements()).isEqualTo(4);
        assertThat(versionCall.dataReadCount()).isEqualTo(1);
        assertThat(versionCall.dataWriteCount()).isEqualTo(1);

        JsonNode updated = setData(owner, diagramId, dataWith("C0-NEW"));
        String v1Id = versionCall.result().json().path("id").asText();

        // 3. POST /restore keeps baseline C0 behavior: 6 SQL, 2 data reads, 2 data writes
        CapturedCall<Res> restoreCall = sqlRecorder.capture(() ->
                post(API + "/diagrams/" + diagramId + "/versions/" + v1Id + "/restore")
                        .as(owner)
                        .send());
        assertStatus(restoreCall.result(), 200);
        assertThat(restoreCall.totalStatements()).isEqualTo(6);
        assertThat(restoreCall.dataReadCount()).isEqualTo(2);
        assertThat(restoreCall.dataWriteCount()).isEqualTo(2);
        assertThat(restoreCall.result().json().path("version").asInt())
                .isEqualTo(updated.path("version").asInt() + 1);
    }

    private static List<Res> runPairConcurrently(Callable<Res> first, Callable<Res> second) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        try {
            Future<Res> f1 = pool.submit(() -> {
                ready.countDown();
                go.await();
                return first.call();
            });
            Future<Res> f2 = pool.submit(() -> {
                ready.countDown();
                go.await();
                return second.call();
            });
            ready.await(10, TimeUnit.SECONDS);
            go.countDown();
            return List.of(f1.get(30, TimeUnit.SECONDS), f2.get(30, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }
    }
}
