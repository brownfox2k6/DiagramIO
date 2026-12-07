package com.diagramio.config;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import com.diagramio.e2e.E2eTestBase;
import com.fasterxml.jackson.databind.DeserializationFeature;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.http.HttpServletResponse;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.http.HttpResponse;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "diagramio.features.gzip=true", "GZIP_MIN_RESPONSE_SIZE=4096B",
        // Give Boot's error redispatch the same public matcher as the test routes.
        "server.error.path=/api/v1/shares/gzip-lifecycle/error"
})
@Import(GzipResponseLifecycleE2eTest.LifecycleController.class)
class GzipResponseLifecycleE2eTest extends E2eTestBase {

    private static final int THRESHOLD = 4096;
    private static final String PATH = API + "/shares/gzip-lifecycle";
    private static final String STAGED_HEADER = "X-Staged-Response";
    private static final String STAGED_BODY = "{\"discarded\":true}";
    private static final byte[] FINAL_BODY = "{\"đã lưu\":\"Việt 😀\"}".getBytes(UTF_8);

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void resetDiscardsStagedBytesAndResetsOnlyTheRequestedMetadata(boolean fullReset) {
        HttpResponse<byte[]> response = gzipGet(PATH + "/reset?full=" + fullReset);

        assertThat(response.statusCode()).isEqualTo(fullReset ? 200 : 202);
        assertThat(response.headers().firstValue("Content-Type")).contains(MediaType.APPLICATION_JSON_VALUE);
        if (fullReset) {
            assertThat(response.headers().firstValue(STAGED_HEADER)).isEmpty();
        } else {
            assertThat(response.headers().firstValue(STAGED_HEADER)).contains("present");
        }
        assertThat(response.headers().firstValue("Content-Encoding")).isEmpty();
        assertThat(response.headers().firstValueAsLong("Content-Length")).hasValue(FINAL_BODY.length);
        assertThat(response.body()).isEqualTo(FINAL_BODY);
    }

    @Test
    void sendErrorAfterStagedWriteDiscardsTheTemporaryBody() throws IOException {
        String path = PATH + "/send-error";
        HttpResponse<byte[]> response = gzipGet(path);

        assertThat(response.statusCode()).isEqualTo(410);
        assertThat(response.headers().firstValue("Content-Type")).contains(MediaType.APPLICATION_JSON_VALUE);
        response.headers().firstValueAsLong("Content-Length")
                .ifPresent(length -> assertThat(length).isEqualTo(response.body().length));
        var error = JSON.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .readTree(decodedBody(response));
        assertThat(error.path("status").asInt()).isEqualTo(410);
        assertThat(error.path("path").asText()).isEqualTo(path);
        assertThat(error.has("discarded")).isFalse();
    }

    @Test
    void redirectAfterStagedWriteReturnsTheOriginalRedirectWithoutTheTemporaryBody() {
        HttpResponse<byte[]> response = gzipGet(PATH + "/redirect");

        // E2eTestBase uses Java HttpClient's default NEVER redirect policy.
        assertThat(response.statusCode()).isEqualTo(302);
        String location = response.headers().firstValue("Location").orElseThrow();
        assertThat(response.uri().resolve(location).getPath()).isEqualTo(API + "/health");
        assertThat(response.headers().firstValue("Content-Encoding")).isEmpty();
        assertThat(response.body()).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({"4095, false, false", "4096, false, true", "4097, false, true", "4095, true, false"})
    void chunkedUtf8WritesHonorTheByteThresholdAndKnownLength(int size, boolean knownLength, boolean gzip)
            throws IOException {
        HttpResponse<byte[]> response = gzipGet(PATH + "/chunks?size=" + size + "&knownLength=" + knownLength);

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("Content-Type")).contains(MediaType.APPLICATION_JSON_VALUE);
        if (gzip) {
            assertThat(response.headers().firstValue("Content-Encoding")).contains("gzip");
            assertThat(response.headers().firstValueAsLong("Content-Length")).isEmpty();
        } else {
            assertThat(response.headers().firstValue("Content-Encoding")).isEmpty();
            assertThat(response.headers().firstValueAsLong("Content-Length")).hasValue(size);
        }
        byte[] body = decodedBody(response);
        assertThat(body).hasSize(size).isEqualTo(utf8Body(size));
        assertThat(JSON.readTree(body).path("label").asText()).startsWith("Việt 😀");
    }

    private HttpResponse<byte[]> gzipGet(String path) {
        return get(path).header("Accept-Encoding", "gzip").sendBytes();
    }

    private static byte[] decodedBody(HttpResponse<byte[]> response) throws IOException {
        if (response.headers().firstValue("Content-Encoding").isEmpty()) {
            return response.body();
        }
        assertThat(response.headers().firstValue("Content-Encoding")).contains("gzip");
        try (GZIPInputStream input = new GZIPInputStream(new ByteArrayInputStream(response.body()))) {
            return input.readAllBytes();
        }
    }

    private static byte[] utf8Body(int size) {
        String prefix = "{\"label\":\"Việt 😀 ";
        String suffix = "\"}";
        int padding = size - prefix.getBytes(UTF_8).length - suffix.length();
        return (prefix + "x".repeat(padding) + suffix).getBytes(UTF_8);
    }

    @TestComponent
    @RestController
    static class LifecycleController {

        @GetMapping(PATH + "/reset")
        void reset(HttpServletResponse response, @RequestParam("full") boolean fullReset) throws IOException {
            ServletOutputStream output = stage(response);
            if (fullReset) {
                response.reset();
                output = jsonOutput(response);
            } else {
                response.resetBuffer();
            }
            output.write(FINAL_BODY);
            output.flush();
        }

        @GetMapping(PATH + "/send-error")
        void sendError(HttpServletResponse response) throws IOException {
            stage(response);
            response.sendError(410);
        }

        @GetMapping(PATH + "/redirect")
        void redirect(HttpServletResponse response) throws IOException {
            stage(response);
            response.sendRedirect(API + "/health");
        }

        @GetMapping(PATH + "/chunks")
        void chunks(HttpServletResponse response, @RequestParam("size") int size,
                    @RequestParam("knownLength") boolean knownLength) throws IOException {
            byte[] body = utf8Body(size);
            if (knownLength) {
                response.setContentLength(body.length);
            }
            try (ServletOutputStream output = jsonOutput(response)) {
                // Split the first multibyte character between writes and cross the threshold only cumulatively.
                int first = "{\"label\":\"Vi".getBytes(UTF_8).length + 1;
                int middle = body.length / 2;
                output.write(body, 0, first);
                output.write(body, first, middle - first);
                output.write(body, middle, body.length - middle);
                output.flush();
                assertThat(response.isCommitted()).as("commit after flush for %,d bytes", size)
                        .isEqualTo(knownLength || size >= THRESHOLD);
            }
        }

        private static ServletOutputStream stage(HttpServletResponse response) throws IOException {
            response.setStatus(202);
            response.setHeader(STAGED_HEADER, "present");
            ServletOutputStream output = jsonOutput(response);
            output.write(STAGED_BODY.getBytes(UTF_8));
            output.flush();
            assertThat(response.isCommitted()).as("temporary JSON is still staged in the servlet buffer").isFalse();
            return output;
        }

        private static ServletOutputStream jsonOutput(HttpServletResponse response) throws IOException {
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            GzipResponseLengthFilter.prepareJsonWrite(response);
            return response.getOutputStream();
        }
    }
}
