package com.diagramio.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import com.diagramio.e2e.SqlStatementRecorder.CapturedCall;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;

/**
 * Hardware-independent CI specification test measuring SQL statement counts and JSONB
 * {@code data} column reads/writes across the primary DiagramIO endpoints on real
 * PostgreSQL Testcontainers (Issue #5).
 */
@Import(SqlStatementRecorder.Config.class)
class SqlCountBaselineTest extends E2eTestBase {

    @Autowired
    private SqlStatementRecorder sqlRecorder;

    @Test
    void recordsSqlCountAndDataColumnAccessAcrossCoreEndpoints() {
        Actor owner = registerAndLogin();

        // Seed 3 diagrams (2 private, 1 public) with realistic marker data and 2 versions
        JsonNode d1 = createDiagram(owner, "UML", "Kiến trúc thanh toán SQL Baseline");
        String d1Id = d1.path("id").asText();
        JsonNode d1Updated = setData(owner, d1Id, dataWith("sql-baseline-d1"));
        JsonNode v1 = createVersion(owner, d1Id, "snapshot-1");
        createVersion(owner, d1Id, "snapshot-2");

        JsonNode d2 = createDiagram(owner, "ERD", "Order Public Schema SQL Baseline");
        String d2Id = d2.path("id").asText();
        setPublic(owner, d2Id, true);

        JsonNode d3 = createDiagram(owner, "UML", "To Be Deleted SQL Baseline");
        String d3Id = d3.path("id").asText();

        List<BaselineRow> report = new ArrayList<>();

        // 1. GET /api/v1/diagrams (list + search)
        CapturedCall<Res> listMy = sqlRecorder.capture(
                () -> get(API + "/diagrams?page=0&size=20").as(owner).send());
        assertStatus(listMy.result(), 200);
        assertThat(listMy.totalStatements()).isGreaterThanOrEqualTo(1);
        report.add(BaselineRow.of("GET /api/v1/diagrams", listMy));

        CapturedCall<Res> searchMy = sqlRecorder.capture(
                () -> get(API + "/diagrams?title=Baseline&diagramType=UML&page=0&size=20").as(owner).send());
        assertStatus(searchMy.result(), 200);
        assertThat(searchMy.totalStatements()).isGreaterThanOrEqualTo(1);
        report.add(BaselineRow.of("GET /api/v1/diagrams?title&type", searchMy));

        // 2. GET /api/v1/diagrams/public
        CapturedCall<Res> listPublic = sqlRecorder.capture(
                () -> get(API + "/diagrams/public?page=0&size=20").send());
        assertStatus(listPublic.result(), 200);
        assertThat(listPublic.totalStatements()).isGreaterThanOrEqualTo(1);
        report.add(BaselineRow.of("GET /api/v1/diagrams/public", listPublic));

        // 3. GET /api/v1/diagrams/{id}/versions
        CapturedCall<Res> listVersions = sqlRecorder.capture(
                () -> get(API + "/diagrams/" + d1Id + "/versions").as(owner).send());
        assertStatus(listVersions.result(), 200);
        assertThat(listVersions.totalStatements()).isGreaterThanOrEqualTo(1);
        report.add(BaselineRow.of("GET /api/v1/diagrams/{id}/versions", listVersions));

        // 4. POST /api/v1/diagrams/{id}/shares & GET /api/v1/diagrams/{id}/shares
        CapturedCall<Res> createShareCall = sqlRecorder.capture(
                () -> post(API + "/diagrams/" + d1Id + "/shares")
                        .bearer(owner.accessToken())
                        .json(obj("role", "view"))
                        .send());
        assertStatus(createShareCall.result(), 201);
        assertThat(createShareCall.totalStatements()).isGreaterThanOrEqualTo(1);
        report.add(BaselineRow.of("POST /api/v1/diagrams/{id}/shares", createShareCall));

        CapturedCall<Res> listSharesCall = sqlRecorder.capture(
                () -> get(API + "/diagrams/" + d1Id + "/shares")
                        .bearer(owner.accessToken())
                        .send());
        assertStatus(listSharesCall.result(), 200);
        assertThat(listSharesCall.totalStatements()).isGreaterThanOrEqualTo(1);
        report.add(BaselineRow.of("GET /api/v1/diagrams/{id}/shares", listSharesCall));

        // 5. PUT /api/v1/diagrams/{id}
        CapturedCall<Res> putDiagram = sqlRecorder.capture(
                () -> updateDiagram(owner, d1Id, d1Updated.path("title").asText(), "UML",
                        d1Updated.path("version").asInt(), dataWith("sql-baseline-d1-put"), false));
        assertStatus(putDiagram.result(), 200);
        assertThat(putDiagram.totalStatements()).isGreaterThanOrEqualTo(1);
        assertThat(putDiagram.dataWriteCount()).isGreaterThanOrEqualTo(1);
        report.add(BaselineRow.of("PUT /api/v1/diagrams/{id}", putDiagram));

        // 6. POST /api/v1/diagrams/{id}/versions
        CapturedCall<Res> postVersion = sqlRecorder.capture(
                () -> post(API + "/diagrams/" + d1Id + "/versions")
                        .as(owner)
                        .json(obj("note", "sql-baseline-snapshot"))
                        .send());
        assertStatus(postVersion.result(), 201);
        assertThat(postVersion.totalStatements()).isGreaterThanOrEqualTo(1);
        assertThat(postVersion.dataWriteCount()).isGreaterThanOrEqualTo(1);
        report.add(BaselineRow.of("POST /api/v1/diagrams/{id}/versions", postVersion));

        // 7. POST /api/v1/diagrams/{id}/versions/{version_id}/restore
        String targetVersionId = v1.path("id").asText();
        CapturedCall<Res> restoreVersion = sqlRecorder.capture(
                () -> post(API + "/diagrams/" + d1Id + "/versions/" + targetVersionId + "/restore")
                        .as(owner)
                        .send());
        assertStatus(restoreVersion.result(), 200);
        assertThat(restoreVersion.totalStatements()).isGreaterThanOrEqualTo(1);
        assertThat(restoreVersion.dataWriteCount()).isGreaterThanOrEqualTo(2);
        report.add(BaselineRow.of("POST /api/v1/diagrams/{id}/versions/{vid}/restore", restoreVersion));

        // 8. DELETE /api/v1/diagrams/{id}
        CapturedCall<Res> deleteDiagram = sqlRecorder.capture(
                () -> delete(API + "/diagrams/" + d3Id).as(owner).send());
        assertStatus(deleteDiagram.result(), 204);
        assertThat(deleteDiagram.totalStatements()).isGreaterThanOrEqualTo(1);
        report.add(BaselineRow.of("DELETE /api/v1/diagrams/{id}", deleteDiagram));

        // Emit formatted baseline table in CI logs for Before/After comparison
        System.out.println("\n=== SQL Count & JSONB `data` Column Baseline (Issue #5) ===");
        System.out.println("| Endpoint | Total SQL | Reads `data` | Writes `data` |");
        System.out.println("|---|---:|---:|---:|");
        for (BaselineRow row : report) {
            System.out.printf("| %s | %d | %d | %d |%n",
                    row.endpoint(), row.totalSql(), row.dataReads(), row.dataWrites());
        }
        System.out.println();
    }

    private record BaselineRow(String endpoint, int totalSql, long dataReads, long dataWrites) {
        static BaselineRow of(String endpoint, CapturedCall<?> call) {
            return new BaselineRow(endpoint, call.totalStatements(), call.dataReadCount(), call.dataWriteCount());
        }
    }
}
