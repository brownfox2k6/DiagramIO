package com.diagramio.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import com.diagramio.e2e.SqlStatementRecorder.CapturedCall;
import org.junit.jupiter.api.Test;

class SqlStatementRecorderTest {

    @Test
    void detectsSelectAndWriteOfDataColumnAccurately() {
        String selectWithData = "select d1_0.id,d1_0.data,d1_0.title from diagrams d1_0 where d1_0.owner_id=?";
        String selectProjectionOnly = "select d1_0.id,d1_0.title,d1_0.version from diagrams d1_0 where d1_0.owner_id=?";
        String selectVersionWithData = "select v1_0.id,v1_0.data,v1_0.version_number from diagram_versions v1_0 where v1_0.diagram_id=?";
        String selectShare = "select s1_0.id,s1_0.role,s1_0.share_token from diagram_shares s1_0 where s1_0.diagram_id=?";
        String insertDiagram = "insert into diagrams (created_at,data,diagram_type,is_public,owner_id,title,updated_at,updated_by,version,id) values (?,?,?,?,?,?,?,?,?,?)";
        String updateDiagram = "update diagrams set data=?,diagram_type=?,is_public=?,title=?,updated_at=?,updated_by=?,version=? where id=? and version=?";
        String updateMetadataOnly = "update diagrams set title=?,updated_at=?,version=? where id=? and version=?";

        assertThat(SqlStatementRecorder.selectsDataColumn(selectWithData)).isTrue();
        assertThat(SqlStatementRecorder.selectsDataColumn(selectVersionWithData)).isTrue();
        assertThat(SqlStatementRecorder.selectsDataColumn(selectProjectionOnly)).isFalse();
        assertThat(SqlStatementRecorder.selectsDataColumn(selectShare)).isFalse();

        assertThat(SqlStatementRecorder.writesDataColumn(insertDiagram)).isTrue();
        assertThat(SqlStatementRecorder.writesDataColumn(updateDiagram)).isTrue();
        assertThat(SqlStatementRecorder.writesDataColumn(updateMetadataOnly)).isFalse();
        assertThat(SqlStatementRecorder.writesDataColumn(selectWithData)).isFalse();
    }

    @Test
    void recordsStatementsOnlyWhileCaptureIsActive() {
        SqlStatementRecorder recorder = new SqlStatementRecorder();
        recorder.inspect("select 1 from diagrams");

        CapturedCall<String> captured = recorder.capture(() -> {
            recorder.inspect("select d1_0.id,d1_0.data from diagrams d1_0 where d1_0.id=?");
            recorder.inspect("update diagrams set data=? where id=?");
            return "ok";
        });

        recorder.inspect("select 2 from diagrams");

        assertThat(captured.result()).isEqualTo("ok");
        assertThat(captured.totalStatements()).isEqualTo(2);
        assertThat(captured.dataReadCount()).isEqualTo(1);
        assertThat(captured.dataWriteCount()).isEqualTo(1);
    }
}
