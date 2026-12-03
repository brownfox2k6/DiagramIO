package com.diagramio.e2e;

import static com.diagramio.e2e.GzipDiagramFixture.largeDiagramData;
import static org.assertj.core.api.Assertions.assertThat;

import com.diagramio.domain.FeatureFlags;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "diagramio.features.gzip=yes")
class GzipEnabledE2eTest extends E2eTestBase {

    @Autowired
    private FeatureFlags featureFlags;

    @BeforeEach
    void gzipFlagIsEnabled() {
        assertThat(featureFlags.gzip()).isTrue();
    }

    @Test
    void largeDiagramIsCompressedAndDecompressesToTheSameBytesAndUnicodeJson() throws IOException {
        Actor owner = registerAndLogin();
        String id = createDiagramId(owner);
        String path = API + "/diagrams/" + id;
        JsonNode data = largeDiagramData();
        setData(owner, id, data);

        HttpResponse<byte[]> plain = get(path).as(owner).sendBytes();
        assertThat(plain.statusCode()).isEqualTo(200);
        assertThat(plain.headers().firstValue("Content-Encoding")).isEmpty();
        assertThat(plain.body().length).isBetween(190_000, 235_000);

        HttpResponse<byte[]> compressed = get(path).as(owner).header("Accept-Encoding", "gzip").sendBytes();
        assertThat(compressed.statusCode()).isEqualTo(200);
        assertThat(compressed.headers().firstValue("Content-Encoding")).contains("gzip");
        assertThat(compressed.headers().allValues("Vary").stream()
                .flatMap(value -> Arrays.stream(value.split(",")))
                .map(String::trim).anyMatch("Accept-Encoding"::equalsIgnoreCase)).isTrue();

        double reduction = (1 - (double) compressed.body().length / plain.body().length) * 100;
        System.out.printf("Gzip diagram response: plain=%d bytes, compressed=%d bytes, reduction=%.2f%%%n",
                plain.body().length, compressed.body().length, reduction);
        assertThat(reduction).isGreaterThanOrEqualTo(65);

        try (GZIPInputStream gzip = new GZIPInputStream(new ByteArrayInputStream(compressed.body()))) {
            byte[] decompressed = gzip.readAllBytes();
            assertThat(decompressed).isEqualTo(plain.body());
            assertThat(JSON.readTree(decompressed).path("data")).isEqualTo(data);
        }
    }

    @Test
    void smallHealthResponseIsNotCompressed() {
        assertSmallResponseIsNotCompressed(get(API + "/health"));
    }

    @Test
    void smallDiagramResponseIsNotCompressed() {
        Actor owner = registerAndLogin();
        assertSmallResponseIsNotCompressed(get(API + "/diagrams/" + createDiagramId(owner)).as(owner));
    }

    @Test
    void concurrentSmallResponsesKeepTheirOwnByteLengths() throws Exception {
        Actor owner = registerAndLogin();
        String emptyDiagram = API + "/diagrams/" + createDiagramId(owner);
        String diagramId = createDiagramId(owner);
        setData(owner, diagramId, GzipDiagramFixture.diagramData(1));
        String unicodeDiagram = API + "/diagrams/" + diagramId;

        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<?>> responses = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                responses.add(executor.submit(() -> assertSmallResponseIsNotCompressed(get(emptyDiagram).as(owner))));
                responses.add(executor.submit(() -> assertSmallResponseIsNotCompressed(get(unicodeDiagram).as(owner))));
            }
            for (Future<?> response : responses) {
                response.get();
            }
        }
    }

    @Test
    void securityFilterKeepsTheSmallUnauthorizedResponseUncompressed() throws IOException {
        HttpResponse<byte[]> response = get(API + "/diagrams").header("Accept-Encoding", "gzip").sendBytes();

        assertThat(response.statusCode()).isEqualTo(401);
        assertThat(response.headers().firstValue("Content-Encoding")).isEmpty();
        assertThat(response.headers().firstValueAsLong("Content-Length")).hasValue(response.body().length);
        assertThat(JSON.readTree(response.body()).path("status").asInt()).isEqualTo(401);
    }

    @Test
    void headKeepsTheBodyEmptyWhenGzipIsAccepted() {
        HttpResponse<byte[]> response = method("HEAD", API + "/health")
                .header("Accept-Encoding", "gzip").sendBytes();

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).isEmpty();
    }

    @ParameterizedTest(name = "Accept-Encoding={0}")
    @NullSource
    @ValueSource(strings = {"identity", "gzip;q=0"})
    void largeDiagramIsNotCompressedWhenGzipIsNotAccepted(String encoding) throws IOException {
        Actor owner = registerAndLogin();
        String id = createDiagramId(owner);
        JsonNode data = largeDiagramData();
        setData(owner, id, data);

        Req request = get(API + "/diagrams/" + id).as(owner);
        if (encoding != null) {
            request.header("Accept-Encoding", encoding);
        }
        HttpResponse<byte[]> response = request.sendBytes();
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("Content-Encoding")).isEmpty();
        assertThat(JSON.readTree(response.body()).path("data")).isEqualTo(data);
    }

    @Test
    void gzipDoesNotGrantAccessToAnotherUsersPrivateDiagram() throws IOException {
        Actor owner = registerAndLogin();
        String id = createDiagramId(owner);
        setData(owner, id, largeDiagramData());
        Actor otherUser = registerAndLogin();
        String path = API + "/diagrams/" + id;

        HttpResponse<byte[]> response = get(path).as(otherUser).header("Accept-Encoding", "gzip").sendBytes();

        assertThat(response.statusCode()).isEqualTo(403);
        byte[] body = response.body();
        if (response.headers().firstValue("Content-Encoding").filter("gzip"::equalsIgnoreCase).isPresent()) {
            try (GZIPInputStream gzip = new GZIPInputStream(new ByteArrayInputStream(body))) {
                body = gzip.readAllBytes();
            }
        }
        JsonNode error = JSON.readTree(body);
        assertThat(error.path("status").asInt()).isEqualTo(403);
        assertThat(error.path("path").asText()).isEqualTo(path);
        assertThat(error.has("data")).isFalse();
    }

    private static void assertSmallResponseIsNotCompressed(Req request) {
        HttpResponse<byte[]> plain = request.sendBytes();
        assertThat(plain.statusCode()).isEqualTo(200);
        assertThat(plain.body().length).isBetween(1, 2047);

        HttpResponse<byte[]> negotiated = request.header("Accept-Encoding", "gzip").sendBytes();
        assertThat(negotiated.statusCode()).isEqualTo(200);
        assertThat(negotiated.headers().firstValue("Content-Encoding"))
                .as("Content-Encoding for %s (%d uncompressed bytes, Content-Length %s)", plain.uri(),
                        plain.body().length, plain.headers().firstValue("Content-Length")).isEmpty();
        assertThat(negotiated.headers().firstValueAsLong("Content-Length")).hasValue(negotiated.body().length);
        assertThat(negotiated.body()).isEqualTo(plain.body());
    }
}
