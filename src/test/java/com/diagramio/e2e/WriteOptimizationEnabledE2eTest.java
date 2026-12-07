package com.diagramio.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import com.diagramio.domain.FeatureFlags;
import com.diagramio.e2e.SqlStatementRecorder.CapturedCall;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "diagramio.features.write-optimization=true")
@Import(SqlStatementRecorder.Config.class)
class WriteOptimizationEnabledE2eTest extends E2eTestBase {

    private static final Pattern DIAGRAM_SELECT = Pattern.compile(
            "(?is)^\\s*select\\s+(.+?)\\s+from\\s+diagrams\\b");
    private static final Pattern VERSION_SELECT = Pattern.compile(
            "(?is)^\\s*select\\s+(.+?)\\s+from\\s+diagram_versions\\b");

    @Autowired
    private FeatureFlags featureFlags;

    @Autowired
    private SqlStatementRecorder sqlRecorder;

    @Test
    void putDiagramUsesTwoSqlZeroDataReadsAndPreservesConflictsAndVisibilityRules() throws Exception {
        assertThat(featureFlags.writeOptimization()).isTrue();
        Actor owner = registerAndLogin();
        JsonNode created = createDiagram(owner, "UML", "Initial UML");
        String diagramId = created.path("id").asText();
        JsonNode seed = setData(owner, diagramId, dataWith("SEED"));
        String editToken = shareToken(owner, diagramId, "edit");
        int baseVersion = seed.path("version").asInt();

        // 1. Owner PUT: metadata SELECT (5 columns, no data) + conditional UPDATE
        JsonNode ownerPayload = dataWith("OWNER-UPDATE");
        CapturedCall<Res> ownerPut = sqlRecorder.capture(() ->
                updateDiagram(owner, diagramId, "Owner Updated", "ERD", baseVersion, ownerPayload, true));

        assertStatus(ownerPut.result(), 200);
        assertThat(ownerPut.totalStatements()).isEqualTo(2);
        assertThat(ownerPut.dataReadCount()).isZero();
        assertThat(ownerPut.dataWriteCount()).isEqualTo(1);
        assertDiagramWriteMetadataSelect(ownerPut);
        assertThat(ownerPut.statements()).anyMatch(sql ->
                sql.toLowerCase().contains("update diagrams")
                        && sql.toLowerCase().contains("where id = ? and version = ?"));

        JsonNode ownerBody = ownerPut.result().json();
        assertThat(ownerBody.path("title").asText()).isEqualTo("Owner Updated");
        assertThat(ownerBody.path("diagramType").asText()).isEqualTo("ERD");
        assertThat(ownerBody.path("version").asInt()).isEqualTo(baseVersion + 1);
        assertThat(ownerBody.path("isPublic").asBoolean()).isTrue();
        assertThat(ownerBody.path("updatedBy").asText()).isEqualTo(owner.userId());
        assertThat(ownerBody.path("data")).isEqualTo(ownerPayload);

        // 2. Edit share token PUT (nullable updatedBy): cannot change isPublic
        JsonNode linkPayload = dataWith("LINK-UPDATE");
        CapturedCall<Res> linkPut = sqlRecorder.capture(() ->
                updateDiagram(Actor.shareOnly(editToken), diagramId, "Link Updated", "UML",
                        baseVersion + 1, linkPayload, false));

        assertStatus(linkPut.result(), 200);
        // 1 share-token lookup in security filter + 1 metadata SELECT + 1 conditional UPDATE
        assertThat(linkPut.totalStatements()).isEqualTo(3);
        assertThat(linkPut.dataReadCount()).isZero();
        assertThat(linkPut.dataWriteCount()).isEqualTo(1);
        JsonNode linkBody = linkPut.result().json();
        assertThat(linkBody.path("version").asInt()).isEqualTo(baseVersion + 2);
        assertThat(linkBody.path("isPublic").asBoolean()).isTrue();
        assertThat(linkBody.path("updatedBy").isNull() || linkBody.path("updatedBy").isMissingNode()).isTrue();

        // 3. Stale version PUT -> 409 Conflict, stored data/version unchanged, 0 writes
        CapturedCall<Res> stalePut = sqlRecorder.capture(() ->
                updateDiagram(owner, diagramId, "Stale", "UML", baseVersion, dataWith("STALE"), false));
        assertError(stalePut.result(), 409);
        assertThat(stalePut.totalStatements()).isEqualTo(1);
        assertThat(stalePut.dataReadCount()).isZero();
        assertThat(stalePut.dataWriteCount()).isZero();

        JsonNode current = getDiagram(owner, diagramId);
        assertThat(current.path("version").asInt()).isEqualTo(baseVersion + 2);
        assertThat(current.path("data")).isEqualTo(linkPayload);

        // 4. Concurrent PUT race on same version -> 1 wins (200), 1 conflicts (409)
        int raceVersion = current.path("version").asInt();
        List<Res> raceResults = runPairConcurrently(
                () -> updateDiagram(owner, diagramId, "Race A", "UML", raceVersion, dataWith("RACE-A"), true),
                () -> updateDiagram(owner, diagramId, "Race B", "UML", raceVersion, dataWith("RACE-B"), true));
        assertThat(raceResults).extracting(Res::status).containsExactlyInAnyOrder(200, 409);

        System.out.printf("writeOptimization=true PUT: SQL=%d, dataReads=%d, dataWrites=%d%n",
                ownerPut.totalStatements(), ownerPut.dataReadCount(), ownerPut.dataWriteCount());
    }

    @Test
    void createAndRestoreVersionsCopyDataInsidePostgresWithZeroDataReads() {
        assertThat(featureFlags.writeOptimization()).isTrue();
        Actor owner = registerAndLogin();
        String diagramId = createDiagramId(owner);
        JsonNode v1Payload = dataWith("SNAPSHOT-V1");
        JsonNode d1 = setData(owner, diagramId, v1Payload);
        String editToken = shareToken(owner, diagramId, "edit");
        String versionsUrl = API + "/diagrams/" + diagramId + "/versions";

        // 1. POST /versions: lock -> metadata -> maxVersionNumber -> INSERT ... SELECT ... FROM diagrams
        CapturedCall<Res> createV1 = sqlRecorder.capture(() ->
                post(versionsUrl).as(owner)
                        .json(obj("note", "v1 note", "version", d1.path("version").asInt()))
                        .send());

        assertStatus(createV1.result(), 201);
        assertThat(createV1.dataReadCount()).isZero();
        assertThat(createV1.dataWriteCount()).isEqualTo(1);
        assertThat(createV1.statements()).anyMatch(sql -> {
            String lower = sql.toLowerCase();
            return lower.contains("insert into diagram_versions")
                    && lower.contains("select")
                    && lower.contains("from diagrams");
        });

        JsonNode v1Body = createV1.result().json();
        assertThat(v1Body.path("versionNumber").asInt()).isEqualTo(1);
        assertThat(v1Body.path("data")).isEqualTo(v1Payload);
        assertThat(v1Body.path("note").asText()).isEqualTo("v1 note");
        assertThat(v1Body.path("createdBy").asText()).isEqualTo(owner.userId());

        // Edit share token + null note works cleanly
        CapturedCall<Res> createV2ByLink = sqlRecorder.capture(() ->
                post(versionsUrl).share(editToken).json(obj()).send());
        assertStatus(createV2ByLink.result(), 201);
        assertThat(createV2ByLink.dataReadCount()).isZero();
        assertThat(createV2ByLink.result().json().path("note").isNull()).isTrue();
        assertThat(createV2ByLink.result().json().path("createdBy").isNull()).isTrue();

        // Stale expectedVersion -> 409 without copying data
        CapturedCall<Res> staleSnapshot = sqlRecorder.capture(() ->
                post(versionsUrl).as(owner).json(obj("note", "stale", "version", 1)).send());
        assertError(staleSnapshot.result(), 409);
        assertThat(staleSnapshot.dataReadCount()).isZero();
        assertThat(staleSnapshot.dataWriteCount()).isZero();

        // Advance diagram to CURRENT state before restoring v1
        JsonNode currentPayload = dataWith("CURRENT-STATE");
        JsonNode current = setData(owner, diagramId, currentPayload);
        String v1Id = v1Body.path("id").asText();

        // 2. POST /versions/{id}/restore: lock -> metadata -> version summary -> INSERT backup -> UPDATE ... FROM
        CapturedCall<Res> restoreCall = sqlRecorder.capture(() ->
                post(versionsUrl + "/" + v1Id + "/restore").as(owner).send());

        assertStatus(restoreCall.result(), 200);
        assertThat(restoreCall.dataReadCount()).isZero();
        assertThat(restoreCall.dataWriteCount()).isEqualTo(2);
        assertThat(restoreCall.statements().stream()
                .map(VERSION_SELECT::matcher)
                .filter(m -> m.find())
                .map(m -> m.group(1))
                .toList())
                .noneMatch(cols -> cols.contains(".data"));
        assertThat(restoreCall.statements()).anyMatch(sql -> {
            String lower = sql.toLowerCase();
            return lower.contains("insert into diagram_versions")
                    && lower.contains("select")
                    && lower.contains("from diagrams");
        });
        assertThat(restoreCall.statements()).anyMatch(sql -> {
            String lower = sql.toLowerCase();
            return lower.contains("update diagrams")
                    && lower.contains("from diagram_versions");
        });

        JsonNode restoreBody = restoreCall.result().json();
        assertThat(restoreBody.path("diagramId").asText()).isEqualTo(diagramId);
        assertThat(restoreBody.path("data")).isEqualTo(v1Payload);
        assertThat(restoreBody.path("version").asInt()).isEqualTo(current.path("version").asInt() + 1);
        assertThat(restoreBody.path("backupVersion").path("versionNumber").asInt()).isEqualTo(3);
        assertThat(restoreBody.path("backupVersion").path("note").asText())
                .isEqualTo("Auto backup before restoring version 1");

        String backupId = restoreBody.path("backupVersion").path("id").asText();
        Res backupDetail = get(versionsUrl + "/" + backupId).as(owner).send();
        assertStatus(backupDetail, 200);
        assertThat(backupDetail.json().path("data")).isEqualTo(currentPayload);

        // Edit share token can also restore (nullable updatedBy + createdBy)
        Res linkRestore = post(versionsUrl + "/" + backupId + "/restore").share(editToken).send();
        assertStatus(linkRestore, 200);
        assertThat(linkRestore.json().path("data")).isEqualTo(currentPayload);

        // Missing version returns 404 with 0 writes
        CapturedCall<Res> missingRestore = sqlRecorder.capture(() ->
                post(versionsUrl + "/" + UUID.randomUUID() + "/restore").as(owner).send());
        assertError(missingRestore.result(), 404);
        assertThat(missingRestore.dataReadCount()).isZero();
        assertThat(missingRestore.dataWriteCount()).isZero();

        System.out.printf("writeOptimization=true POST /versions: SQL=%d, dataReads=%d, dataWrites=%d%n",
                createV1.totalStatements(), createV1.dataReadCount(), createV1.dataWriteCount());
        System.out.printf("writeOptimization=true POST /restore: SQL=%d, dataReads=%d, dataWrites=%d%n",
                restoreCall.totalStatements(), restoreCall.dataReadCount(), restoreCall.dataWriteCount());
    }

    private static void assertDiagramWriteMetadataSelect(CapturedCall<Res> call) {
        assertThat(call.statements().stream()
                .map(DIAGRAM_SELECT::matcher)
                .filter(matcher -> matcher.find())
                .map(matcher -> matcher.group(1))
                .toList())
                .singleElement()
                .satisfies(columns -> assertThat(Arrays.stream(columns.split(","))
                        .map(column -> column.substring(column.lastIndexOf('.') + 1).trim())
                        .toList())
                        .containsExactlyInAnyOrder("id", "owner_id", "is_public", "version", "created_at"));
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
