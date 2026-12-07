package com.diagramio.e2e;

import static com.diagramio.e2e.GzipDiagramFixture.largeDiagramData;
import static org.assertj.core.api.Assertions.assertThat;

import com.diagramio.domain.FeatureFlags;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "diagramio.features.gzip=false")
class GzipDisabledE2eTest extends E2eTestBase {

    @Autowired
    private FeatureFlags featureFlags;

    @Test
    void disabledGzipKeepsPhaseOneResponseEvenWhenClientAcceptsGzip() throws IOException {
        assertThat(featureFlags.gzip()).isFalse();
        Actor owner = registerAndLogin();
        String id = createDiagramId(owner);
        JsonNode data = largeDiagramData();
        setData(owner, id, data);
        String path = API + "/diagrams/" + id;

        HttpResponse<byte[]> plain = get(path).as(owner).sendBytes();
        HttpResponse<byte[]> negotiated = get(path).as(owner).header("Accept-Encoding", "gzip").sendBytes();

        assertThat(plain.statusCode()).isEqualTo(200);
        assertThat(negotiated.statusCode()).isEqualTo(200);
        assertThat(negotiated.headers().firstValue("Content-Encoding")).isEmpty();
        assertThat(negotiated.body()).isEqualTo(plain.body());
        JsonNode diagram = JSON.readTree(negotiated.body());
        assertThat(diagram.path("id").asText()).isEqualTo(id);
        assertThat(diagram.path("isPublic").asBoolean()).isFalse();
        assertThat(diagram.path("data")).isEqualTo(data);
    }
}
