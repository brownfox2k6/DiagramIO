package com.diagramio.e2e;

import static com.diagramio.e2e.GzipDiagramFixture.diagramData;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import com.diagramio.domain.FeatureFlags;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.OutputStream;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"diagramio.features.gzip=true", "GZIP_MIN_RESPONSE_SIZE=4096B"})
@Import(GzipCustomThresholdE2eTest.KnownLengthJsonController.class)
class GzipCustomThresholdE2eTest extends E2eTestBase {

    private static final int THRESHOLD = 4096;
    private static final String BOUNDARY_PATH = API + "/gzip-test/known-length";
    private static final String PROBLEM_PATH = API + "/gzip-test/problem";
    private static final String EMPTY_PATH = API + "/gzip-test/empty";
    // Use the existing public matcher on both the initial request and the async redispatch.
    private static final String STREAM_PATH = API + "/shares/gzip-test/stream";

    @Autowired
    private FeatureFlags featureFlags;

    @BeforeEach
    void gzipFlagIsEnabled() {
        assertThat(featureFlags.gzip()).isTrue();
    }

    @Test
    void diagramBetweenDefaultAndCustomThresholdIsNotCompressed() {
        Actor owner = registerAndLogin();
        String id = createDiagramId(owner);
        setData(owner, id, diagramData(6));
        String path = API + "/diagrams/" + id;

        HttpResponse<byte[]> plain = get(path).as(owner).sendBytes();
        assertThat(plain.statusCode()).isEqualTo(200);
        assertThat(plain.body().length).isBetween(2048, THRESHOLD - 1);

        HttpResponse<byte[]> negotiated = get(path).as(owner).header("Accept-Encoding", "gzip").sendBytes();
        assertThat(negotiated.statusCode()).isEqualTo(200);
        assertThat(negotiated.headers().firstValue("Content-Encoding"))
                .as("Content-Encoding for a %d-byte diagram (Content-Length %s, threshold %d)", plain.body().length,
                        plain.headers().firstValue("Content-Length"), THRESHOLD).isEmpty();
        assertThat(negotiated.body()).isEqualTo(plain.body());
    }

    @ParameterizedTest(name = "one byte below threshold={0}, expected gzip={1}")
    @CsvSource({"true, false", "false, true"})
    void customThresholdAppliesAtBoundaryWhenContentLengthIsKnown(boolean below, boolean expectedGzip) {
        Actor owner = registerAndLogin();
        String path = BOUNDARY_PATH + "?below=" + below;
        int expectedSize = below ? THRESHOLD - 1 : THRESHOLD;

        HttpResponse<byte[]> plain = get(path).as(owner).sendBytes();
        assertThat(plain.statusCode()).isEqualTo(200);
        assertThat(plain.body()).hasSize(expectedSize);
        assertThat(plain.headers().firstValueAsLong("Content-Length")).hasValue(expectedSize);

        HttpResponse<byte[]> negotiated = get(path).as(owner).header("Accept-Encoding", "gzip").sendBytes();
        assertThat(negotiated.statusCode()).isEqualTo(200);
        if (expectedGzip) {
            assertThat(negotiated.headers().firstValue("Content-Encoding")).contains("gzip");
        } else {
            assertThat(negotiated.headers().firstValue("Content-Encoding")).isEmpty();
        }
    }

    @ParameterizedTest
    @CsvSource({"4095, false", "4096, true"})
    void jacksonProblemJsonUsesTheByteThreshold(int size, boolean expectedGzip) {
        Actor owner = registerAndLogin();
        String path = PROBLEM_PATH + "?size=" + size;
        HttpResponse<byte[]> plain = get(path).as(owner).header("Accept", MediaType.APPLICATION_PROBLEM_JSON_VALUE)
                .sendBytes();
        assertThat(plain.statusCode()).isEqualTo(400);
        assertThat(plain.body()).hasSize(size);

        HttpResponse<byte[]> negotiated = get(path).as(owner).header("Accept", MediaType.APPLICATION_PROBLEM_JSON_VALUE)
                .header("Accept-Encoding", "gzip").sendBytes();
        assertThat(negotiated.statusCode()).isEqualTo(400);
        assertThat(negotiated.headers().firstValue("Content-Type")).contains(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        if (expectedGzip) {
            assertThat(negotiated.headers().firstValue("Content-Encoding")).contains("gzip");
        } else {
            assertThat(negotiated.headers().firstValue("Content-Encoding")).isEmpty();
            assertThat(negotiated.headers().firstValueAsLong("Content-Length")).hasValue(size);
            assertThat(negotiated.body()).isEqualTo(plain.body());
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {200, 204, 304})
    void emptyResponsesKeepTheirStatusAndHaveNoEncoding(int status) {
        Actor owner = registerAndLogin();
        HttpResponse<byte[]> response = get(EMPTY_PATH + "?status=" + status).as(owner)
                .header("Accept-Encoding", "gzip").sendBytes();

        assertThat(response.statusCode()).isEqualTo(status);
        assertThat(response.headers().firstValue("Content-Encoding")).isEmpty();
        assertThat(response.body()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"sync", "async"})
    void jsonStreamingCanFlushBeforeTheBodyCompletes(String mode) throws IOException {
        HttpResponse<byte[]> response = get(STREAM_PATH + "/" + mode).sendBytes();

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("Content-Type")).contains(MediaType.APPLICATION_JSON_VALUE);
        assertThat(response.headers().firstValue("Content-Length")).isEmpty();
        assertThat(JSON.readTree(response.body())).isEqualTo(obj("flushed", true));
    }

    @TestComponent
    @RestController
    static class KnownLengthJsonController {

        @GetMapping(BOUNDARY_PATH)
        ResponseEntity<byte[]> knownLengthJson(@RequestParam("below") boolean below) {
            String prefix = "{\"label\":\"";
            String suffix = "\"}";
            int size = below ? THRESHOLD - 1 : THRESHOLD;
            byte[] body = (prefix + "a".repeat(size - prefix.length() - suffix.length()) + suffix).getBytes(UTF_8);
            return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).contentLength(body.length).body(body);
        }

        @GetMapping(PROBLEM_PATH)
        ResponseEntity<JsonNode> problemJson(@RequestParam("size") int size) throws IOException {
            JsonNode emptyProblem = obj("title", "Không hợp lệ", "detail", "");
            int fixedBytes = JSON.writeValueAsBytes(emptyProblem).length;
            JsonNode problem = obj("title", "Không hợp lệ", "detail", "a".repeat(size - fixedBytes));
            return ResponseEntity.badRequest().contentType(MediaType.APPLICATION_PROBLEM_JSON).body(problem);
        }

        @GetMapping(EMPTY_PATH)
        ResponseEntity<Void> emptyJson(@RequestParam("status") int status) {
            return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON).build();
        }

        @GetMapping(STREAM_PATH + "/sync")
        void syncJsonStream(HttpServletResponse response) throws IOException {
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            writeStream(response.getOutputStream(), response);
        }

        @GetMapping(STREAM_PATH + "/async")
        StreamingResponseBody asyncJsonStream(HttpServletResponse response) {
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            return output -> writeStream(output, response);
        }

        private void writeStream(OutputStream output, HttpServletResponse response) throws IOException {
            output.write("{\"flushed\":".getBytes(UTF_8));
            output.flush();
            output.write((response.isCommitted() + "}").getBytes(UTF_8));
        }
    }
}
