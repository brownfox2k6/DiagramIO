package com.diagramio.e2e;

import static com.diagramio.e2e.GzipDiagramFixture.largeDiagramData;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.web.ServerProperties;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "diagramio.features.gzip=true",
        "diagramio.cors.allowed-origins=https://app.example.com",
        "diagramio.security.max-request-body-bytes=262144"
})
class RequestBodyLimitCrossCuttingE2eTest extends E2eTestBase {

    private static final int HTTP_LIMIT_BYTES = 262_144;
    private static final int DOMAIN_LIMIT_BYTES = 2_097_152;
    private static final String ALLOWED_ORIGIN = "https://app.example.com";
    private static final String UPDATED_TITLE = "Diagram after PUT";
    private static final HttpClient CHUNKED_HTTP = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    @Autowired
    private ServerProperties serverProperties;

    @Test
    void allowsCorsPreflightForProtectedPutWithoutJwt() {
        Actor owner = registerAndLogin();
        String path = API + "/diagrams/" + createDiagramId(owner);

        HttpResponse<byte[]> response = method("OPTIONS", path)
                .header(HttpHeaders.ORIGIN, ALLOWED_ORIGIN)
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "PUT")
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "Authorization, Content-Type")
                .sendBytes();

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN)).hasValue(ALLOWED_ORIGIN);
        assertThat(headerTokens(response, HttpHeaders.ACCESS_CONTROL_ALLOW_METHODS)).contains("put");
        assertThat(headerTokens(response, HttpHeaders.ACCESS_CONTROL_ALLOW_HEADERS))
                .containsExactlyInAnyOrder("authorization", "content-type");
        assertThat(response.headers().firstValue(HttpHeaders.ACCESS_CONTROL_MAX_AGE)).hasValue("3600");
        assertCorsVary(response);
    }

    @Test
    void acceptsFixedLengthBodyAtConfiguredLimitAndReturnsGzipWithCors() throws IOException {
        Actor owner = registerAndLogin();
        JsonNode before = createDiagram(owner, "UML");
        JsonNode data = largeDiagramData();
        String body = bodyOfSize(before, data, HTTP_LIMIT_BYTES);

        HttpResponse<byte[]> response = corsGzipPut(diagramPath(before), body).as(owner).sendBytes();

        assertFixedLength(response, HTTP_LIMIT_BYTES);
        assertThat(response.statusCode()).isEqualTo(200);
        assertActualCors(response);
        assertThat(response.headers().firstValue(HttpHeaders.CONTENT_ENCODING)).hasValue("gzip");
        JsonNode updated = readNegotiatedJson(response);
        assertThat(updated.path("id")).isEqualTo(before.path("id"));
        assertThat(updated.path("title").asText()).isEqualTo(UPDATED_TITLE);
        assertThat(updated.path("data")).isEqualTo(data);
        assertThat(updated.path("version").asInt()).isEqualTo(before.path("version").asInt() + 1);
        JsonNode stored = getDiagram(owner, before.path("id").asText());
        assertThat(stored.path("data")).isEqualTo(updated.path("data"));
        assertThat(stored.path("version")).isEqualTo(updated.path("version"));
    }

    @Test
    void checksAuthenticationBeforeRejectingOversizedPutAndPreservesCorsOn413() throws IOException {
        Actor owner = registerAndLogin();
        JsonNode before = createDiagram(owner, "UML");
        String path = diagramPath(before);
        String body = bodyOfSize(before, dataWith("fixed-length-limit-marker"), HTTP_LIMIT_BYTES + 1);

        HttpResponse<byte[]> anonymous = corsGzipPut(path, body).sendBytes();

        assertFixedLength(anonymous, HTTP_LIMIT_BYTES + 1);
        JsonNode error = assertJsonError(anonymous, 401, "Unauthorized", path);
        assertThat(error.path("message").asText()).isEqualTo("Authentication required");
        assertDiagramUnchanged(owner, before);

        HttpResponse<byte[]> authenticated = corsGzipPut(path, body).as(owner).sendBytes();

        assertFixedLength(authenticated, HTTP_LIMIT_BYTES + 1);
        assertConfiguredLimitError(authenticated, path);
        assertActualCors(authenticated);
        assertDiagramUnchanged(owner, before);
    }

    @Test
    void rejectsChunkedBodyOneByteAboveConfiguredLimit() throws IOException, InterruptedException {
        Actor owner = registerAndLogin();
        JsonNode before = createDiagram(owner, "UML");
        String path = diagramPath(before);
        String body = bodyOfSize(before, dataWith("chunked-limit-marker"), HTTP_LIMIT_BYTES + 1);

        HttpResponse<byte[]> response = putChunked(owner, path, body);

        assertConfiguredLimitError(response, path);
        assertDiagramUnchanged(owner, before);
    }

    private Req corsGzipPut(String path, String body) {
        return put(path)
                .header(HttpHeaders.ORIGIN, ALLOWED_ORIGIN)
                .header(HttpHeaders.ACCEPT_ENCODING, "gzip")
                .rawJson(body);
    }

    private HttpResponse<byte[]> putChunked(Actor owner, String path, String body)
            throws IOException, InterruptedException {
        byte[] content = body.getBytes(StandardCharsets.UTF_8);
        HttpRequest.BodyPublisher publisher = HttpRequest.BodyPublishers.ofInputStream(
                () -> new ByteArrayInputStream(content));
        assertThat(publisher.contentLength()).isEqualTo(-1L);
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .timeout(Duration.ofSeconds(60))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + owner.accessToken())
                .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .header(HttpHeaders.ACCEPT_ENCODING, "gzip")
                .PUT(publisher)
                .build();
        HttpResponse<byte[]> response = CHUNKED_HTTP.send(request, HttpResponse.BodyHandlers.ofByteArray());
        assertThat(response.version()).isEqualTo(HttpClient.Version.HTTP_1_1);
        return response;
    }

    private static void assertFixedLength(HttpResponse<?> response, int bodyBytes) {
        assertThat(response.version()).isEqualTo(HttpClient.Version.HTTP_1_1);
        assertThat(response.request().bodyPublisher().orElseThrow().contentLength()).isEqualTo((long) bodyBytes);
    }

    private static void assertActualCors(HttpResponse<?> response) {
        assertThat(response.headers().firstValue(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN)).hasValue(ALLOWED_ORIGIN);
        assertThat(headerTokens(response, HttpHeaders.ACCESS_CONTROL_EXPOSE_HEADERS))
                .containsExactlyInAnyOrder("location", "etag", "retry-after", "x-total-count");
        assertCorsVary(response);
    }

    private static void assertCorsVary(HttpResponse<?> response) {
        assertThat(headerTokens(response, HttpHeaders.VARY))
                .contains("origin", "access-control-request-method", "access-control-request-headers");
    }

    private void assertConfiguredLimitError(HttpResponse<byte[]> response, String path) throws IOException {
        JsonNode error = assertJsonError(response, 413, "Payload Too Large", path);
        assertThat(error.path("message").asText()).contains(HTTP_LIMIT_BYTES + " bytes").doesNotContain("3145728");
    }

    private JsonNode assertJsonError(HttpResponse<byte[]> response, int status, String reason, String path)
            throws IOException {
        assertThat(response.statusCode()).isEqualTo(status);
        JsonNode error = readNegotiatedJson(response);
        assertThat(error.isObject()).isTrue();
        assertThat(error.size()).isEqualTo(5);
        assertThatCode(() -> Instant.parse(error.path("timestamp").asText())).doesNotThrowAnyException();
        assertThat(error.path("status").isInt()).isTrue();
        assertThat(error.path("status").asInt()).isEqualTo(status);
        assertThat(error.path("error").asText()).isEqualTo(reason);
        assertThat(error.path("path").asText()).isEqualTo(path);
        return error;
    }

    private JsonNode readNegotiatedJson(HttpResponse<byte[]> response) throws IOException {
        MediaType type = MediaType.parseMediaType(response.headers().firstValue(HttpHeaders.CONTENT_TYPE).orElseThrow());
        assertThat(type.equalsTypeAndSubtype(MediaType.APPLICATION_JSON)).isTrue();
        var encoding = response.headers().firstValue(HttpHeaders.CONTENT_ENCODING);
        var contentLength = response.headers().firstValueAsLong(HttpHeaders.CONTENT_LENGTH);
        List<String> vary = headerTokens(response, HttpHeaders.VARY);
        byte[] json = response.body();
        if (encoding.isPresent()) {
            assertThat(encoding).hasValue("gzip");
            assertThat(contentLength).isEmpty();
            assertThat(vary).contains("accept-encoding");
            try (GZIPInputStream gzip = new GZIPInputStream(new ByteArrayInputStream(json))) {
                json = gzip.readAllBytes();
            }
        } else {
            assertThat(contentLength).hasValue(json.length);
            assertThat(vary).doesNotContain("accept-encoding");
        }
        assertThat(encoding.isPresent())
                .as("Gzip decision for %d JSON bytes", json.length)
                .isEqualTo(json.length >= serverProperties.getCompression().getMinResponseSize().toBytes());
        return JSON.readTree(json);
    }

    private void assertDiagramUnchanged(Actor owner, JsonNode before) {
        JsonNode stored = getDiagram(owner, before.path("id").asText());
        assertThat(stored.path("data")).isEqualTo(before.path("data"));
        assertThat(stored.path("title")).isEqualTo(before.path("title"));
        assertThat(stored.path("version")).isEqualTo(before.path("version"));
    }

    private static String bodyOfSize(JsonNode before, JsonNode data, int bodyBytes) {
        assertThat(utf8Size(data.toString())).isLessThan(DOMAIN_LIMIT_BYTES);
        ObjectNode update = obj("title", UPDATED_TITLE, "diagramType", "UML",
                "version", before.path("version").asInt(), "isPublic", false);
        update.set("data", data);
        String json = update.toString();
        String body = " ".repeat(bodyBytes - utf8Size(json)) + json;
        assertThat(utf8Size(body)).isEqualTo(bodyBytes);
        return body;
    }

    private static int utf8Size(String value) {
        return value.getBytes(StandardCharsets.UTF_8).length;
    }

    private static List<String> headerTokens(HttpResponse<?> response, String name) {
        return response.headers().allValues(name).stream()
                .flatMap(value -> Arrays.stream(value.split(",")))
                .map(value -> value.trim().toLowerCase(Locale.ROOT))
                .toList();
    }

    private static String diagramPath(JsonNode diagram) {
        return API + "/diagrams/" + diagram.path("id").asText();
    }
}
