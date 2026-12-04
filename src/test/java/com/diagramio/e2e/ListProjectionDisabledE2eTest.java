package com.diagramio.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import com.diagramio.domain.FeatureFlags;
import com.diagramio.e2e.SqlStatementRecorder.CapturedCall;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "diagramio.features.list-projection=false")
@Import(SqlStatementRecorder.Config.class)
class ListProjectionDisabledE2eTest extends E2eTestBase {

    @Autowired
    private FeatureFlags featureFlags;

    @Autowired
    private SqlStatementRecorder sqlRecorder;

    @Test
    void historyWithProjectionDisabledStillSelectsSnapshotDataOnTheLegacyPath() {
        assertThat(featureFlags.listProjection()).isFalse();
        Actor owner = registerAndLogin();
        String id = createDiagramId(owner);
        createVersion(owner, id, "legacy snapshot");

        CapturedCall<Res> history = sqlRecorder.capture(
                () -> get(API + "/diagrams/" + id + "/versions").as(owner).send());

        assertStatus(history.result(), 200);
        assertThat(history.result().json().get(0).path("note").asText()).isEqualTo("legacy snapshot");
        assertThat(history.result().json().get(0).has("data")).isFalse();
        assertThat(history.statements()).anyMatch(sql -> sql.contains("from diagram_versions")
                && SqlStatementRecorder.selectsDataColumn(sql));
        assertThat(history.statements()).anyMatch(sql -> sql.contains("from diagrams ")
                && SqlStatementRecorder.selectsDataColumn(sql));
    }

    @Test
    void disabledFlagKeepsPhaseOneListBehaviorOnBothEndpoints() {
        assertThat(featureFlags.listProjection()).isFalse();

        long publicElementsBefore = get(API + "/diagrams/public?page=0&size=1").send()
                .json().path("totalElements").asLong();
        Actor owner = registerAndLogin();
        String first = createDiagramId(owner);
        String second = createDiagramId(owner);
        setPublic(owner, first, true);
        setPublic(owner, second, true);

        CapturedCall<Res> ownerList = sqlRecorder.capture(
                () -> get(API + "/diagrams?page=0&size=20").bearer(owner.accessToken()).send());
        assertThat(ownerList.result().status()).isEqualTo(200);
        assertThat(ownerList.result().json().path("totalElements").asLong()).isEqualTo(2);
        assertThat(ownerList.totalStatements()).isEqualTo(3);
        assertThat(ownerList.dataReadCount()).isEqualTo(2);

        CapturedCall<Res> publicList = sqlRecorder.capture(
                () -> get(API + "/diagrams/public?page=0&size=20").send());
        assertThat(publicList.result().status()).isEqualTo(200);
        assertThat(publicList.result().json().path("totalElements").asLong())
                .isEqualTo(publicElementsBefore + 2);
        assertThat(publicList.totalStatements()).isBetween(3, 4);
        assertThat(publicList.dataReadCount()).isEqualTo(2);

        System.out.printf("listProjection=false: GET /diagrams SQL=%d dataReads=%d; "
                        + "GET /diagrams/public SQL=%d dataReads=%d%n",
                ownerList.totalStatements(), ownerList.dataReadCount(),
                publicList.totalStatements(), publicList.dataReadCount());
        ownerList.statements().forEach(sql -> System.out.println("  owner SQL: " + sql));
        publicList.statements().forEach(sql -> System.out.println("  public SQL: " + sql));
    }

    @Test
    void phaseOneTitleFilterTreatsLikeWildcardsAsLiteralCharacters() {
        Actor owner = registerAndLogin();
        String literalPercent = createDiagram(owner, "UML", "Baseline 100% Literal").path("id").asText();
        createDiagram(owner, "UML", "Baseline 100x Literal");
        String literalUnderscore = createDiagram(owner, "ERD", "Baseline field_name Literal")
                .path("id").asText();
        createDiagram(owner, "ERD", "Baseline fieldXname Literal");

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
}
