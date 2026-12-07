package com.diagramio.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import com.diagramio.domain.FeatureFlags;
import com.diagramio.e2e.SqlStatementRecorder.CapturedCall;
import com.fasterxml.jackson.databind.JsonNode;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "diagramio.features.list-projection=true")
@Import(SqlStatementRecorder.Config.class)
class ListProjectionEnabledE2eTest extends E2eTestBase {

    private static final Pattern SELECT_ALL_DIAGRAMS = Pattern.compile(
            "(?is)^\\s*select\\s+(?:[a-z0-9_]+\\.)?\\*\\s+from\\s+diagrams\\b");
    private static final Pattern VERSION_SELECT = Pattern.compile(
            "(?is)^\\s*select\\s+(.+?)\\s+from\\s+diagram_versions\\b");
    private static final Pattern DIAGRAM_SELECT = Pattern.compile(
            "(?is)^\\s*select\\s+(.+?)\\s+from\\s+diagrams\\b");
    private static final Set<String> PAGE_FIELDS =
            Set.of("content", "page", "size", "totalElements", "totalPages");
    private static final Set<String> SUMMARY_FIELDS =
            Set.of("id", "title", "diagramType", "version", "isPublic", "ownerId",
                    "updatedBy", "createdAt", "updatedAt");

    @Autowired
    private FeatureFlags featureFlags;

    @Autowired
    private SqlStatementRecorder sqlRecorder;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void deleteDiagramDoesNotLoadDiagramData() {
        Actor owner = registerAndLogin();
        String id = createDiagramId(owner);
        setData(owner, id, dataWith("delete-metadata"));
        createVersion(owner, id, "snapshot");
        String token = shareToken(owner, id, "view");
        String diagramUrl = API + "/diagrams/" + id;

        CapturedCall<Res> deletion = sqlRecorder.capture(() -> delete(diagramUrl).as(owner).send());

        assertAccessMetadata(deletion, 204);
        assertThat(deletion.dataReadCount()).isZero();
        assertError(get(diagramUrl).as(owner).send(), 404);
        assertError(get(API + "/shares/" + token).send(), 404);
        UUID diagramId = UUID.fromString(id);
        assertThat(jdbcTemplate.queryForObject(
                "select count(*) from diagram_versions where diagram_id = ?", Long.class, diagramId)).isZero();
        assertThat(jdbcTemplate.queryForObject(
                "select count(*) from diagram_shares where diagram_id = ?", Long.class, diagramId)).isZero();
    }

    @Test
    void shareManagementAuthorizesWithDiagramMetadata() {
        Actor owner = registerAndLogin();
        String diagramId = createDiagramId(owner);
        String sharesUrl = API + "/diagrams/" + diagramId + "/shares";

        CapturedCall<Res> creation = sqlRecorder.capture(
                () -> post(sharesUrl).as(owner).json(obj("role", "view")).send());
        assertAccessMetadata(creation, 201);
        String shareUrl = sharesUrl + "/" + creation.result().json().path("id").asText();
        String shareToken = creation.result().json().path("shareToken").asText();

        CapturedCall<Res> list = sqlRecorder.capture(() -> get(sharesUrl).as(owner).send());
        assertAccessMetadata(list, 200);
        assertThat(list.result().json().findValuesAsText("shareToken")).containsExactly(shareToken);

        CapturedCall<Res> update = sqlRecorder.capture(
                () -> patch(shareUrl).as(owner).json(obj("role", "edit")).send());
        assertAccessMetadata(update, 200);
        assertThat(update.result().json().path("role").asText()).isEqualTo("edit");

        assertAccessMetadata(sqlRecorder.capture(() -> delete(shareUrl).as(owner).send()), 204);
        assertError(get(API + "/shares/" + shareToken).send(), 404);
    }

    @Test
    void historyAuthorizesWithDiagramMetadataAndOnlyDetailReadsSnapshotData() {
        Actor owner = registerAndLogin();
        String diagramId = createDiagramId(owner);
        JsonNode payload = dataWith("history-metadata");
        setData(owner, diagramId, payload);
        JsonNode snapshot = createVersion(owner, diagramId, "snapshot");
        String versionId = snapshot.path("id").asText();
        String versionsUrl = API + "/diagrams/" + diagramId + "/versions";
        String token = shareToken(owner, diagramId, "view");

        for (String query : List.of("", "?page=0&size=1")) {
            CapturedCall<Res> list = sqlRecorder.capture(() -> get(versionsUrl + query).share(token).send());
            assertAccessMetadata(list, 200);
            assertThat(list.dataReadCount()).isZero();
            assertThat(list.result().json().findValuesAsText("id")).containsExactly(versionId);
        }

        CapturedCall<Res> detail = sqlRecorder.capture(() -> get(versionsUrl + "/" + versionId).share(token).send());
        assertAccessMetadata(detail, 200);
        assertThat(detail.dataReadCount()).isEqualTo(1);
        assertThat(detail.result().json().path("data")).isEqualTo(payload);

        CapturedCall<Res> diagram = sqlRecorder.capture(
                () -> get(API + "/diagrams/" + diagramId).as(owner).send());
        assertStatus(diagram.result(), 200);
        assertThat(diagram.dataReadCount()).isEqualTo(1);
        assertThat(diagram.result().json().path("data")).isEqualTo(payload);
    }

    private static void assertAccessMetadata(CapturedCall<Res> call, int expectedStatus) {
        assertStatus(call.result(), expectedStatus);
        assertThat(call.statements().stream()
                .map(DIAGRAM_SELECT::matcher)
                .filter(matcher -> matcher.find())
                .map(matcher -> matcher.group(1))
                .toList()).singleElement()
                .satisfies(columns -> assertThat(Arrays.stream(columns.split(","))
                        .map(column -> column.substring(column.lastIndexOf('.') + 1).trim()).toList())
                        .containsExactlyInAnyOrder("id", "owner_id", "is_public"));
    }

    @Test
    void historyProjectionSelectsOnlySixMetadataColumnsWithAndWithoutPaging() {
        assertThat(featureFlags.listProjection()).isTrue();
        Actor owner = registerAndLogin();
        String id = createDiagramId(owner);
        setData(owner, id, dataWith("snapshot-jsonb"));
        JsonNode first = createVersion(owner, id, "first");
        JsonNode second = createVersion(owner, id, "second");
        JsonNode third = createVersion(owner, id, "third");
        String url = API + "/diagrams/" + id + "/versions";

        CapturedCall<Res> unpaged = sqlRecorder.capture(() -> get(url).as(owner).send());
        assertVersionHistoryProjection(unpaged);
        assertThat(unpaged.result().header("X-Total-Count")).isNull();
        assertThat(unpaged.result().json().findValuesAsText("id"))
                .containsExactly(third.path("id").asText(), second.path("id").asText(), first.path("id").asText());
        assertThat(unpaged.result().json().get(0).has("diagramId")).isFalse();
        assertThat(unpaged.result().json().get(0).has("data")).isFalse();

        CapturedCall<Res> paged = sqlRecorder.capture(() -> get(url + "?page=0&size=2").as(owner).send());
        assertVersionHistoryProjection(paged);
        assertThat(paged.result().header("X-Total-Count")).isEqualTo("3");
        assertThat(paged.result().json().findValuesAsText("id"))
                .containsExactly(third.path("id").asText(), second.path("id").asText());

        CapturedCall<Res> next = sqlRecorder.capture(() -> get(url + "?page=1&size=2").as(owner).send());
        assertVersionHistoryProjection(next);
        assertThat(next.result().header("X-Total-Count")).isEqualTo("3");
        assertThat(next.result().json().findValuesAsText("id")).containsExactly(first.path("id").asText());
        assertThat(next.statements()).anyMatch(sql -> sql.contains("from diagram_versions")
                && sql.contains(" offset ") && (sql.contains(" fetch first ") || sql.contains(" limit ")));
    }

    private static void assertVersionHistoryProjection(CapturedCall<Res> call) {
        assertStatus(call.result(), 200);
        var selects = call.statements().stream()
                .map(VERSION_SELECT::matcher)
                .filter(matcher -> matcher.find())
                .map(matcher -> matcher.group(1))
                .toList();
        assertThat(selects).noneMatch(columns -> columns.contains(".data"));
        assertThat(selects).filteredOn(columns -> !columns.startsWith("count(")).singleElement()
                .satisfies(columns -> assertThat(Arrays.stream(columns.split(","))
                        .map(column -> column.substring(column.lastIndexOf('.') + 1).trim()).toList())
                        .containsExactly("id", "diagram_id", "version_number", "note", "created_by", "created_at"));
    }

    @Test
    void projectedListEndpointsUseAtMostTwoMetadataQueriesAndPreservePagingContract() {
        assertThat(featureFlags.listProjection()).isTrue();

        long publicElementsBefore = get(API + "/diagrams/public?page=0&size=1").send()
                .json().path("totalElements").asLong();
        Actor owner = registerAndLogin();
        Actor otherOwner = registerAndLogin();
        JsonNode uml = createDiagram(owner, "UML", "Projection Match UML");
        JsonNode erd = createDiagram(owner, "ERD", "Projection Match ERD");
        JsonNode privateDiagram = createDiagram(owner, "UML", "Projection Private");
        JsonNode publicForOtherOwner = createDiagram(otherOwner, "ERD", "Projection Other Owner");
        setPublic(owner, uml.path("id").asText(), true);
        setPublic(owner, erd.path("id").asText(), true);
        setPublic(otherOwner, publicForOtherOwner.path("id").asText(), true);

        Instant sharedUpdatedAt = Instant.parse("2099-01-02T03:04:05Z");
        setUpdatedAt(uml, sharedUpdatedAt);
        setUpdatedAt(erd, sharedUpdatedAt);
        setUpdatedAt(privateDiagram, sharedUpdatedAt);
        setUpdatedAt(publicForOtherOwner, sharedUpdatedAt);

        CapturedCall<Res> firstMyPage = captureMyList(owner, 0, 2);
        assertMeasuredProjection(firstMyPage);
        assertPageShape(firstMyPage.result().json());
        assertThat(firstMyPage.result().json().path("totalElements").asLong()).isEqualTo(3);
        assertThat(firstMyPage.result().json().path("content").size()).isEqualTo(2);
        assertThat(firstMyPage.result().json().path("content").get(0).path("id").asText())
                .isGreaterThan(firstMyPage.result().json().path("content").get(1).path("id").asText());
        assertThat(firstMyPage.result().json().findValuesAsText("id"))
                .doesNotContain(publicForOtherOwner.path("id").asText());
        assertSummaryHasNoData(firstMyPage.result().json());
        reportSql("GET /api/v1/diagrams first page", firstMyPage);

        CapturedCall<Res> lastMyPage = captureMyList(owner, 1, 2);
        assertMeasuredProjection(lastMyPage);
        assertThat(lastMyPage.result().json().path("content").size()).isEqualTo(1);
        assertThat(lastMyPage.result().json().path("totalElements").asLong()).isEqualTo(3);

        CapturedCall<Res> beyondMyPage = captureMyList(owner, 20, 2);
        assertMeasuredProjection(beyondMyPage);
        assertThat(beyondMyPage.result().json().path("content")).isEmpty();
        assertThat(beyondMyPage.result().json().path("totalElements").asLong()).isEqualTo(3);

        CapturedCall<Res> filteredMyPage = sqlRecorder.capture(
                () -> get(API + "/diagrams?title=Projection%20Match&diagramType=UML&page=0&size=10")
                        .bearer(owner.accessToken()).send());
        assertMeasuredProjection(filteredMyPage);
        assertThat(filteredMyPage.result().json().path("totalElements").asLong()).isEqualTo(1);
        assertThat(filteredMyPage.result().json().path("content").get(0).path("id").asText())
                .isEqualTo(uml.path("id").asText());
        assertSummaryHasNoData(filteredMyPage.result().json());

        CapturedCall<Res> emptyMyPage = sqlRecorder.capture(
                () -> get(API + "/diagrams?title=No%20matching%20diagram").bearer(owner.accessToken()).send());
        assertMeasuredProjection(emptyMyPage);
        assertThat(emptyMyPage.result().json().path("content").size()).isZero();
        assertThat(emptyMyPage.result().json().path("totalElements").asLong()).isZero();

        CapturedCall<Res> publicPage = sqlRecorder.capture(
                () -> get(API + "/diagrams/public?page=0&size=2").send());
        assertMeasuredProjection(publicPage);
        assertPageShape(publicPage.result().json());
        assertThat(publicPage.result().json().path("totalElements").asLong())
                .isEqualTo(publicElementsBefore + 3);
        assertThat(publicPage.result().json().path("content"))
                .allMatch(item -> item.path("isPublic").asBoolean());
        assertThat(publicPage.result().json().path("content").get(0).path("id").asText())
                .isGreaterThan(publicPage.result().json().path("content").get(1).path("id").asText());
        assertThat(publicPage.result().json().findValuesAsText("id"))
                .doesNotContain(privateDiagram.path("id").asText());
        assertSummaryHasNoData(publicPage.result().json());
        reportSql("GET /api/v1/diagrams/public first page", publicPage);

        CapturedCall<Res> beyondPublicPage = sqlRecorder.capture(
                () -> get(API + "/diagrams/public?page=20&size=2").send());
        assertMeasuredProjection(beyondPublicPage);
        assertThat(beyondPublicPage.result().json().path("content")).isEmpty();
        assertThat(beyondPublicPage.result().json().path("totalElements").asLong())
                .isEqualTo(publicElementsBefore + 3);

        Res updatedList = updateDiagram(owner, uml.path("id").asText(), "Projection Match UML Updated",
                "UML", uml.path("version").asInt() + 1, emptyData(), true);
        assertThat(updatedList.status()).isEqualTo(200);
        Res reread = get(API + "/diagrams?title=Updated").bearer(owner.accessToken()).send();
        assertThat(reread.status()).isEqualTo(200);
        assertThat(reread.json().path("totalElements").asLong()).isEqualTo(1);
        assertThat(reread.json().path("content").get(0).path("title").asText())
                .isEqualTo("Projection Match UML Updated");

        assertThat(get(API + "/diagrams?page=-1").bearer(owner.accessToken()).send().status()).isEqualTo(400);
        assertThat(get(API + "/diagrams?size=0").bearer(owner.accessToken()).send().status()).isEqualTo(400);
        assertThat(get(API + "/diagrams/public?size=101").send().status()).isEqualTo(400);
    }

    @Test
    void titleFilterTreatsLikeWildcardsAsLiteralCharacters() {
        Actor owner = registerAndLogin();
        String literalPercent = createDiagram(owner, "UML", "Projection 100% Literal").path("id").asText();
        createDiagram(owner, "UML", "Projection 100x Literal");
        String literalUnderscore = createDiagram(owner, "ERD", "Projection field_name Literal")
                .path("id").asText();
        createDiagram(owner, "ERD", "Projection fieldXname Literal");

        Res percentResult = get(API + "/diagrams?title=100%25").bearer(owner.accessToken()).send();
        assertThat(percentResult.status()).isEqualTo(200);
        assertThat(percentResult.json().path("totalElements").asLong()).isEqualTo(1);
        assertThat(percentResult.json().path("content").get(0).path("id").asText()).isEqualTo(literalPercent);

        Res underscoreResult = get(API + "/diagrams?title=field_name").bearer(owner.accessToken()).send();
        assertThat(underscoreResult.status()).isEqualTo(200);
        assertThat(underscoreResult.json().path("totalElements").asLong()).isEqualTo(1);
        assertThat(underscoreResult.json().path("content").get(0).path("id").asText())
                .isEqualTo(literalUnderscore);
    }

    private CapturedCall<Res> captureMyList(Actor owner, int page, int size) {
        return sqlRecorder.capture(
                () -> get(API + "/diagrams?page=" + page + "&size=" + size)
                        .bearer(owner.accessToken()).send());
    }

    private void assertMeasuredProjection(CapturedCall<Res> call) {
        assertThat(call.result().status()).isEqualTo(200);
        assertThat(call.totalStatements()).isLessThanOrEqualTo(2);
        assertThat(call.dataReadCount()).isZero();
        assertThat(call.statements()).noneMatch(SELECT_ALL_DIAGRAMS.asMatchPredicate());
        assertThat(call.statements())
                .noneMatch(sql -> sql.toLowerCase(Locale.ROOT).contains("data"));
    }

    private void assertPageShape(JsonNode page) {
        assertThat(fields(page)).isEqualTo(PAGE_FIELDS);
    }

    private void assertSummaryHasNoData(JsonNode page) {
        for (JsonNode item : page.path("content")) {
            assertThat(fields(item)).isEqualTo(SUMMARY_FIELDS);
            assertThat(item.has("data")).isFalse();
        }
    }

    private Set<String> fields(JsonNode node) {
        return node.properties().stream()
                .map(java.util.Map.Entry::getKey)
                .collect(Collectors.toSet());
    }

    private void setUpdatedAt(JsonNode diagram, Instant updatedAt) {
        jdbcTemplate.update("UPDATE diagrams SET updated_at = ? WHERE id = ?",
                Timestamp.from(updatedAt), UUID.fromString(diagram.path("id").asText()));
    }

    private void reportSql(String endpoint, CapturedCall<Res> call) {
        System.out.printf("%s: SQL=%d, JSONB data reads=%d%n", endpoint,
                call.totalStatements(), call.dataReadCount());
        call.statements().forEach(sql -> System.out.println("  SQL: " + sql));
    }
}
