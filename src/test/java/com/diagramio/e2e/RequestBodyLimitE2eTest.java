package com.diagramio.e2e;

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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "diagramio.security.max-request-body-bytes=3145728")
class RequestBodyLimitE2eTest extends E2eTestBase {

    private static final int DOMAIN_LIMIT_BYTES = 2_097_152;
    private static final int HTTP_LIMIT_BYTES = 3_145_728;
    private static final String UPDATED_TITLE = "Updated diagram";
    private static final HttpClient CHUNKED_HTTP = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    @Test
    void updatesDiagramAndIncrementsVersionWithOrdinaryJson() {
        Actor owner = registerAndLogin();
        JsonNode before = createDiagram(owner, "UML");
        JsonNode data = dataWith("Nút sơ đồ 🙂");

        Res result = putFixedLength(owner, before, updateBody(before, data));

        assertSuccessfulUpdate(result, before, data);
        JsonNode stored = getDiagram(owner, before.path("id").asText());
        assertThat(stored.path("data")).isEqualTo(data);
        assertThat(stored.path("version").asInt()).isEqualTo(before.path("version").asInt() + 1);
    }

    @ParameterizedTest
    @ValueSource(ints = {DOMAIN_LIMIT_BYTES - 1, DOMAIN_LIMIT_BYTES})
    void acceptsDataAtOrJustBelowDomainLimit(int dataBytes) {
        Actor owner = registerAndLogin();
        JsonNode before = createDiagram(owner, "UML");
        JsonNode data = compactDataOfSize(dataBytes);
        String body = updateBody(before, data);
        assertThat(utf8Size(body)).isLessThan(HTTP_LIMIT_BYTES);

        Res result = putFixedLength(owner, before, body);

        assertSuccessfulUpdate(result, before, data);
    }

    @Test
    void rejectsDataOneByteAboveDomainLimitWithoutChangingDiagram() {
        Actor owner = registerAndLogin();
        JsonNode before = createDiagram(owner, "UML");
        JsonNode data = compactDataOfSize(DOMAIN_LIMIT_BYTES + 1);
        String body = updateBody(before, data);
        assertThat(utf8Size(body)).isLessThan(HTTP_LIMIT_BYTES);

        Res result = putFixedLength(owner, before, body);

        assertError(result, 400);
        assertThat(result.json().path("message").asText()).isEqualTo("data must not exceed 2 MB");
        assertThat(result.json().path("path").asText()).isEqualTo(diagramPath(before));
        assertDiagramUnchanged(owner, before);
    }

    @ParameterizedTest
    @ValueSource(ints = {HTTP_LIMIT_BYTES - 1, HTTP_LIMIT_BYTES})
    void acceptsHttpBodyAtOrJustBelowLimit(int bodyBytes) {
        Actor owner = registerAndLogin();
        JsonNode before = createDiagram(owner, "UML");
        JsonNode data = dataWith("Small diagram");
        String body = padWithLeadingWhitespace(updateBody(before, data), bodyBytes);

        Res result = putFixedLength(owner, before, body);

        assertSuccessfulUpdate(result, before, data);
    }

    @Test
    void rejectsHttpBodyOneByteAboveLimitWithoutChangingDiagram() {
        Actor owner = registerAndLogin();
        JsonNode before = createDiagram(owner, "UML");
        String marker = "oversized-body-marker";
        String body = padWithLeadingWhitespace(updateBody(before, dataWith(marker)), HTTP_LIMIT_BYTES + 1);

        Res result = putFixedLength(owner, before, body);

        assertPayloadTooLarge(result, before, marker);
        assertDiagramUnchanged(owner, before);
    }

    @Test
    void rejectsOversizedMalformedJsonBeforeParsing() {
        Actor owner = registerAndLogin();
        JsonNode before = createDiagram(owner, "UML");
        String marker = "malformed-body-marker";
        String invalidPrefix = "{!" + marker;
        String body = invalidPrefix + " ".repeat(HTTP_LIMIT_BYTES + 1 - utf8Size(invalidPrefix));
        assertThat(utf8Size(body)).isEqualTo(HTTP_LIMIT_BYTES + 1);

        Res result = putFixedLength(owner, before, body);

        assertPayloadTooLarge(result, before, marker);
        assertDiagramUnchanged(owner, before);
    }

    @Test
    void updatesDiagramWithOrdinaryChunkedJson() throws IOException, InterruptedException {
        Actor owner = registerAndLogin();
        JsonNode before = createDiagram(owner, "UML");
        JsonNode data = dataWith("Nút sơ đồ 🙂");
        String body = updateBody(before, data);
        assertThat(utf8Size(body)).isLessThan(HTTP_LIMIT_BYTES);

        Res result = putChunked(owner, before, body);

        assertSuccessfulUpdate(result, before, data);
        JsonNode stored = getDiagram(owner, before.path("id").asText());
        assertThat(stored.path("data")).isEqualTo(data);
        assertThat(stored.path("version").asInt()).isEqualTo(before.path("version").asInt() + 1);
    }

    @ParameterizedTest
    @ValueSource(ints = {HTTP_LIMIT_BYTES - 1, HTTP_LIMIT_BYTES})
    void acceptsChunkedBodyAtOrJustBelowLimit(int bodyBytes) throws IOException, InterruptedException {
        Actor owner = registerAndLogin();
        JsonNode before = createDiagram(owner, "UML");
        JsonNode data = dataWith("Small chunked diagram");
        String body = padWithLeadingWhitespace(updateBody(before, data), bodyBytes);

        Res result = putChunked(owner, before, body);

        assertSuccessfulUpdate(result, before, data);
    }

    @ParameterizedTest
    @ValueSource(ints = {HTTP_LIMIT_BYTES + 1, 4 * 1024 * 1024})
    void rejectsOversizedChunkedBodyWithoutChangingDiagram(int bodyBytes) throws IOException, InterruptedException {
        Actor owner = registerAndLogin();
        JsonNode before = createDiagram(owner, "UML");
        String marker = "oversized-chunked-body-marker";
        String body = padWithLeadingWhitespace(updateBody(before, dataWith(marker)), bodyBytes);

        Res result = putChunked(owner, before, body);

        assertPayloadTooLarge(result, before, marker);
        assertDiagramUnchanged(owner, before);
    }

    @Test
    void rejectsOversizedChunkedBodyBeforeParsingMalformedJson() throws IOException, InterruptedException {
        Actor owner = registerAndLogin();
        JsonNode before = createDiagram(owner, "UML");
        String marker = "malformed-chunked-body-marker";
        String invalidPrefix = "{!" + marker;
        String body = invalidPrefix + " ".repeat(HTTP_LIMIT_BYTES + 1 - utf8Size(invalidPrefix));
        assertThat(utf8Size(body)).isEqualTo(HTTP_LIMIT_BYTES + 1);

        Res result = putChunked(owner, before, body);

        assertPayloadTooLarge(result, before, marker);
        assertDiagramUnchanged(owner, before);
    }

    @Test
    void rejectsChunkedDataOneByteAboveDomainLimit() throws IOException, InterruptedException {
        Actor owner = registerAndLogin();
        JsonNode before = createDiagram(owner, "UML");
        JsonNode data = compactDataOfSize(DOMAIN_LIMIT_BYTES + 1);
        String body = updateBody(before, data);
        assertThat(utf8Size(body)).isLessThan(HTTP_LIMIT_BYTES);

        Res result = putChunked(owner, before, body);

        assertError(result, 400);
        assertThat(result.json().path("message").asText()).isEqualTo("data must not exceed 2 MB");
        assertThat(result.json().path("path").asText()).isEqualTo(diagramPath(before));
        assertDiagramUnchanged(owner, before);
    }

    @Test
    void acceptsJsonAtEnvelopeDepth200() {
        Actor owner = registerAndLogin();
        JsonNode before = createDiagram(owner, "UML");
        String body = nestedUpdateBody(before, 200, "nested-data-at-limit");

        Res result = putFixedLength(owner, before, body);

        JsonNode data = parse(body).path("data");
        assertSuccessfulUpdate(result, before, data);
        JsonNode stored = getDiagram(owner, before.path("id").asText());
        assertThat(stored.path("data")).isEqualTo(data);
        assertThat(stored.path("version").asInt()).isEqualTo(before.path("version").asInt() + 1);
    }

    @ParameterizedTest
    @ValueSource(ints = {201, 1000})
    void rejectsJsonAboveTheMvcEnvelopeDepthLimit(int envelopeDepth) {
        Actor owner = registerAndLogin();
        JsonNode before = createDiagram(owner, "UML");
        String marker = "deep-fixed-length-data-marker";
        String body = nestedUpdateBody(before, envelopeDepth, marker);

        Res result = putFixedLength(owner, before, body);

        assertUnreadableJson(result, before, marker);
        assertDiagramUnchanged(owner, before);
    }

    @Test
    void rejectsChunkedJsonAtEnvelopeDepth1000() throws IOException, InterruptedException {
        Actor owner = registerAndLogin();
        JsonNode before = createDiagram(owner, "UML");
        String marker = "deep-chunked-data-marker";
        String body = nestedUpdateBody(before, 1000, marker);

        Res result = putChunked(owner, before, body);

        assertUnreadableJson(result, before, marker);
        assertDiagramUnchanged(owner, before);
    }

    @ParameterizedTest(name = "chunked={0}")
    @ValueSource(booleans = {false, true})
    void rejectsMalformedJsonBelowHttpLimit(boolean chunked) throws IOException, InterruptedException {
        Actor owner = registerAndLogin();
        JsonNode before = createDiagram(owner, "UML");
        String marker = "malformed-json-below-limit-marker";
        String body = "{!" + marker;
        assertThat(utf8Size(body)).isLessThan(HTTP_LIMIT_BYTES);

        Res result = chunked ? putChunked(owner, before, body) : putFixedLength(owner, before, body);

        assertUnreadableJson(result, before, marker);
        assertDiagramUnchanged(owner, before);
    }

    private static String nestedUpdateBody(JsonNode before, int envelopeDepth, String marker) {
        // The root object and the data object each contribute one level.
        int arrayDepth = envelopeDepth - 2;
        String data = "{\"nodes\":[],\"edges\":[],\"meta\":"
                + "[".repeat(arrayDepth) + JSON.getNodeFactory().textNode(marker) + "]".repeat(arrayDepth) + "}";
        String body = ("{\"title\":\"%s\",\"diagramType\":\"UML\",\"version\":%d,\"isPublic\":false,\"data\":%s}")
                .formatted(UPDATED_TITLE, before.path("version").asInt(), data);
        assertThat(utf8Size(data)).isLessThan(DOMAIN_LIMIT_BYTES);
        assertThat(utf8Size(body)).isLessThan(HTTP_LIMIT_BYTES);
        return body;
    }

    private static void assertUnreadableJson(Res result, JsonNode before, String requestMarker) {
        assertError(result, 400);
        MediaType contentType = MediaType.parseMediaType(result.header(HttpHeaders.CONTENT_TYPE));
        assertThat(contentType.equalsTypeAndSubtype(MediaType.APPLICATION_JSON)).isTrue();
        JsonNode error = result.json();
        assertThat(error.size()).isEqualTo(5);
        assertThatCode(() -> Instant.parse(error.path("timestamp").asText())).doesNotThrowAnyException();
        assertThat(error.path("error").asText()).isEqualTo("Bad Request");
        assertThat(error.path("message").asText()).isEqualTo("Request body is missing or not valid JSON");
        assertThat(error.path("path").asText()).isEqualTo(diagramPath(before));
        assertThat(result.body()).doesNotContain(requestMarker, "\"nodes\"", "stackTrace", "StreamConstraintsException");
    }

    private Res putChunked(Actor owner, JsonNode before, String body) throws IOException, InterruptedException {
        byte[] content = body.getBytes(StandardCharsets.UTF_8);
        HttpRequest.BodyPublisher publisher = HttpRequest.BodyPublishers.ofInputStream(
                () -> new ByteArrayInputStream(content));
        assertThat(publisher.contentLength()).isEqualTo(-1L);

        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + diagramPath(before)))
                .timeout(Duration.ofSeconds(60))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + owner.accessToken())
                .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .header(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE)
                .PUT(publisher)
                .build();
        HttpResponse<String> result = CHUNKED_HTTP.send(request, HttpResponse.BodyHandlers.ofString());

        assertThat(result.version()).isEqualTo(HttpClient.Version.HTTP_1_1);
        return new Res(result.statusCode(), result);
    }

    private Res putFixedLength(Actor owner, JsonNode before, String body) {
        int bodyBytes = utf8Size(body);
        Res result = put(diagramPath(before)).bearer(owner.accessToken()).rawJson(body).send();

        assertThat(result.raw().version()).isEqualTo(HttpClient.Version.HTTP_1_1);
        HttpRequest.BodyPublisher publisher = result.raw().request().bodyPublisher().orElseThrow();
        assertThat(publisher.contentLength()).isPositive().isEqualTo((long) bodyBytes);
        return result;
    }

    private static void assertSuccessfulUpdate(Res result, JsonNode before, JsonNode expectedData) {
        assertStatus(result, 200);
        JsonNode updated = result.json();
        assertThat(updated.path("title").asText()).isEqualTo(UPDATED_TITLE);
        assertThat(updated.path("data")).isEqualTo(expectedData);
        assertThat(updated.path("version").asInt()).isEqualTo(before.path("version").asInt() + 1);
    }

    private static void assertPayloadTooLarge(Res result, JsonNode before, String requestMarker) {
        assertError(result, 413);
        MediaType contentType = MediaType.parseMediaType(result.header(HttpHeaders.CONTENT_TYPE));
        assertThat(contentType.equalsTypeAndSubtype(MediaType.APPLICATION_JSON)).isTrue();
        JsonNode error = result.json();
        assertThat(error.size()).isEqualTo(5);
        assertThatCode(() -> Instant.parse(error.path("timestamp").asText())).doesNotThrowAnyException();
        assertThat(error.path("error").asText()).isEqualTo("Payload Too Large");
        assertThat(error.path("message").asText()).contains(HTTP_LIMIT_BYTES + " bytes");
        assertThat(error.path("path").asText()).isEqualTo(diagramPath(before));
        assertThat(result.body()).doesNotContain(requestMarker, "\"nodes\"", "stackTrace", "at com.diagramio.");
    }

    private void assertDiagramUnchanged(Actor owner, JsonNode before) {
        JsonNode stored = getDiagram(owner, before.path("id").asText());
        assertThat(stored.path("data")).isEqualTo(before.path("data"));
        assertThat(stored.path("version")).isEqualTo(before.path("version"));
        assertThat(stored.path("title")).isEqualTo(before.path("title"));
    }

    private static JsonNode compactDataOfSize(int dataBytes) {
        String template = "{\"nodes\":[{\"id\":\"n1\",\"label\":\"%s\"}],\"edges\":[]}";
        int paddingBytes = dataBytes - utf8Size(template.formatted(""));
        JsonNode data = parse(template.formatted("x".repeat(paddingBytes)));
        assertThat(utf8Size(data.toString())).isEqualTo(dataBytes);
        return data;
    }

    private static String updateBody(JsonNode before, JsonNode data) {
        ObjectNode body = obj("title", UPDATED_TITLE, "diagramType", before.path("diagramType").asText(),
                "version", before.path("version").asInt(), "isPublic", before.path("isPublic").asBoolean());
        body.set("data", data);
        return body.toString();
    }

    private static String padWithLeadingWhitespace(String json, int bodyBytes) {
        String body = " ".repeat(bodyBytes - utf8Size(json)) + json;
        assertThat(utf8Size(body)).isEqualTo(bodyBytes);
        return body;
    }

    private static int utf8Size(String value) {
        return value.getBytes(StandardCharsets.UTF_8).length;
    }

    private static String diagramPath(JsonNode diagram) {
        return API + "/diagrams/" + diagram.path("id").asText();
    }
}
