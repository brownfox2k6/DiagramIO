package com.diagramio.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.diagramio.api.diagram.dto.UpdateDiagramRequest;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.mock.web.DelegatingServletInputStream;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class RequestSizeLimitFilterTest {

    private static final int LIMIT = 64;
    private static final String DIAGRAM_PATH = "/api/v1/diagrams/diagram-id";

    private final ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    private final RequestSizeLimitFilter filter = new RequestSizeLimitFilter(new RequestBodyLimitProperties(LIMIT), mapper);
    private final MockHttpServletResponse response = new MockHttpServletResponse();
    private final FilterChain chain = mock(FilterChain.class);

    @ParameterizedTest
    @ValueSource(longs = {LIMIT + 1L, (long) Integer.MAX_VALUE + 1})
    void rejectsOversizedContentLengthWithoutOpeningBody(long declaredLength) throws Exception {
        MockHttpServletRequest request = diagramRequest(declaredLength);

        filter.doFilter(request, response, chain);

        assertThat(response.getStatus()).isEqualTo(413);
        verify(request, never()).getInputStream();
        verifyNoInteractions(chain);
    }

    @ParameterizedTest
    @ValueSource(ints = {LIMIT - 1, LIMIT})
    void forwardsValidBodyWithContentLengthAtOrBelowLimit(int length) throws Exception {
        byte[] body = jsonOfSize(length);
        MockHttpServletRequest request = diagramRequest(length);
        attachBody(request, body);

        filter.doFilter(request, response, chain);

        assertForwardedBody(body);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, LIMIT - 1, LIMIT})
    void forwardsBodyAtOrBelowLimitWithUnknownContentLength(int size) throws Exception {
        byte[] body = size == 0 ? new byte[0] : jsonOfSize(size);
        MockHttpServletRequest request = diagramRequest(-1);
        attachBody(request, body);

        filter.doFilter(request, response, chain);

        assertThat(assertForwardedBody(body).getContentLengthLong()).isEqualTo(-1L);
    }

    @ParameterizedTest
    @ValueSource(ints = {LIMIT + 1, LIMIT * 8})
    void stopsAtFirstExcessByteWithUnknownContentLength(int size) throws Exception {
        assertRejectedDuringRead(diagramRequest(-1), jsonOfSize(size));
    }

    @Test
    void checksActualBodyEvenWhenDeclaredLengthIsBelowLimit() throws Exception {
        assertRejectedDuringRead(diagramRequest(LIMIT - 1), jsonOfSize(LIMIT * 2));
    }

    @Test
    void oversizedBodyWithInvalidJsonPrefixReturnsJson413AndPreservesHeaders() throws Exception {
        String contextPath = "/diagramio";
        MockHttpServletRequest request = request("PUT", contextPath + DIAGRAM_PATH,
                MediaType.APPLICATION_JSON_VALUE, -1);
        request.setContextPath(contextPath);
        response.setHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, "https://frontend.example");
        response.setHeader(HttpHeaders.VARY, "Origin");
        response.setHeader("X-Content-Type-Options", "nosniff");
        byte[] body = ("invalid-json mock-private-body " + "x".repeat(LIMIT)).getBytes(StandardCharsets.UTF_8);

        assertRejectedDuringRead(request, body);

        assertThat(MediaType.parseMediaType(response.getContentType()).equalsTypeAndSubtype(MediaType.APPLICATION_JSON))
                .isTrue();
        assertThat(response.getCharacterEncoding()).isEqualTo(StandardCharsets.UTF_8.name());
        String responseBody = response.getContentAsString();
        JsonNode error = mapper.readTree(responseBody);
        assertThat(error.isObject()).isTrue();
        assertThat(error.size()).isEqualTo(5);
        assertThatCode(() -> Instant.parse(error.path("timestamp").asText())).doesNotThrowAnyException();
        assertThat(error.path("status").isInt()).isTrue();
        assertThat(error.path("status").intValue()).isEqualTo(413);
        assertThat(error.path("error").asText()).isEqualTo("Payload Too Large");
        assertThat(error.path("message").asText()).contains(LIMIT + " bytes");
        assertThat(error.path("path").asText()).isEqualTo(contextPath + DIAGRAM_PATH);
        assertThat(responseBody).doesNotContain("mock-private-body", "stackTrace", "BodyTooLargeException");
        assertThat(response.getHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN)).isEqualTo("https://frontend.example");
        assertThat(response.getHeader(HttpHeaders.VARY)).isEqualTo("Origin");
        assertThat(response.getHeader("X-Content-Type-Options")).isEqualTo("nosniff");
    }

    @Test
    void forwardsOriginalUtf8BytesAndMetadataWithoutClosingSource() throws Exception {
        byte[] body = "{\"label\":\"Tiếng Việt 🙂\"}".getBytes(StandardCharsets.UTF_8);
        MockHttpServletRequest request = diagramRequest(body.length);
        TrackingInputStream source = attachBody(request, body);
        request.setCharacterEncoding(StandardCharsets.UTF_8.name());
        request.addHeader("X-Trace-Id", "trace-id");
        Object marker = new Object();
        request.setAttribute("marker", marker);

        filter.doFilter(request, response, chain);

        HttpServletRequest forwarded = assertForwardedBody(body);
        assertThat(forwarded.getHeader("X-Trace-Id")).isEqualTo("trace-id");
        assertThat(forwarded.getAttribute("marker")).isSameAs(marker);
        assertThat(forwarded.getCharacterEncoding()).isEqualTo(StandardCharsets.UTF_8.name());
        assertThat(source.closed).isFalse();
        verify(request).getInputStream();
    }

    @Test
    void forwardsMalformedJsonWithinLimitForMvcToHandle() throws Exception {
        byte[] body = "{malformed".getBytes(StandardCharsets.UTF_8);
        MockHttpServletRequest request = diagramRequest(body.length);
        attachBody(request, body);

        filter.doFilter(request, response, chain);

        assertForwardedBody(body);
    }

    @ParameterizedTest
    @CsvSource({
            "PUT, /api/v1/diagrams/diagram-id, application/json",
            "PUT, /api/v1/diagrams/diagram-id, application/json;charset=UTF-8",
            "PUT, /api/v1/diagrams/diagram-id, application/vnd.example+json",
            "POST, /api/v1/auth/login, application/json"
    })
    void appliesLimitToApiJsonMediaTypesAndAuth(String method, String path, String contentType) throws Exception {
        MockHttpServletRequest request = request(method, path, contentType, LIMIT + 1L);

        filter.doFilter(request, response, chain);

        assertThat(response.getStatus()).isEqualTo(413);
        verify(request, never()).getInputStream();
        verifyNoInteractions(chain);
    }

    @ParameterizedTest
    @CsvSource({
            "application/json, true",
            "application/json;charset=UTF-8, true",
            "application/vnd.example+json, true",
            "application/*+json, true",
            "application/*, false",
            "*/*, false",
            "application/octet-stream, false",
            "text/plain, false"
    })
    void protectsTheMediaTypesJacksonMvcCanRead(String contentType, boolean jsonReadable) {
        MappingJackson2HttpMessageConverter converter = new MappingJackson2HttpMessageConverter(mapper);
        MediaType mediaType = MediaType.parseMediaType(contentType);
        MockHttpServletRequest request = request("PUT", DIAGRAM_PATH, contentType, -1);

        assertThat(converter.canRead(UpdateDiagramRequest.class, null, mediaType)).isEqualTo(jsonReadable);
        assertThat(filter.shouldNotFilter(request)).isEqualTo(!jsonReadable);
    }

    @ParameterizedTest
    @CsvSource(value = {
            "OPTIONS, /api/v1/diagrams/diagram-id, application/json",
            "PUT, /api/v10/diagrams/diagram-id, application/json",
            "PUT, /api/v1-other/diagrams/diagram-id, application/json",
            "GET, /actuator/health, application/json",
            "PUT, /api/v1/diagrams/diagram-id, MISSING",
            "PUT, /api/v1/diagrams/diagram-id, application/",
            "PUT, /api/v1/diagrams/diagram-id, text/plain",
            "POST, /api/v1/diagrams, multipart/form-data;boundary=example",
            "POST, /api/v1/auth/login, application/x-www-form-urlencoded"
    }, nullValues = "MISSING")
    void bypassesRequestsOutsideScopeWithoutReadingOrWrapping(String method, String path, String contentType)
            throws Exception {
        MockHttpServletRequest request = request(method, path, contentType, LIMIT + 1L);
        if ("OPTIONS".equals(method)) {
            request.addHeader(HttpHeaders.ORIGIN, "https://frontend.example");
            request.addHeader(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "PUT");
        }

        filter.doFilter(request, response, chain);

        verify(chain).doFilter(same(request), same(response));
        verifyNoMoreInteractions(chain);
        verify(request, never()).getInputStream();
        assertNoErrorResponse();
    }

    @Test
    void propagatesSourceIOExceptionWithoutWriting413() throws Exception {
        MockHttpServletRequest request = diagramRequest(-1);
        ServletInputStream source = mock(ServletInputStream.class);
        IOException failure = new IOException("source read failed");
        when(source.read()).thenThrow(failure);
        doReturn(source).when(request).getInputStream();

        assertThatThrownBy(() -> filter.doFilter(request, response, chain)).isSameAs(failure);

        verifyNoInteractions(chain);
        assertNoErrorResponse();
    }

    @ParameterizedTest
    @MethodSource("chainFailures")
    void propagatesChainFailureWithoutWriting413(Exception failure) throws Exception {
        MockHttpServletRequest request = diagramRequest(0);
        attachBody(request, new byte[0]);
        doThrow(failure).when(chain).doFilter(any(), same(response));

        assertThatThrownBy(() -> filter.doFilter(request, response, chain)).isSameAs(failure);

        verify(chain).doFilter(any(ReplayableRequestBodyWrapper.class), same(response));
        assertNoErrorResponse();
    }

    private static Stream<Exception> chainFailures() {
        return Stream.of(new IOException("chain I/O failed"), new ServletException("chain failed"));
    }

    private HttpServletRequest assertForwardedBody(byte[] expected) throws Exception {
        ArgumentCaptor<HttpServletRequest> captor = ArgumentCaptor.forClass(HttpServletRequest.class);
        verify(chain).doFilter(captor.capture(), same(response));
        verifyNoMoreInteractions(chain);
        HttpServletRequest forwarded = captor.getValue();
        assertThat(forwarded).isInstanceOf(ReplayableRequestBodyWrapper.class);
        try (ServletInputStream replay = forwarded.getInputStream()) {
            assertThat(replay.readNBytes(expected.length + 1)).isEqualTo(expected);
        }
        assertNoErrorResponse();
        return forwarded;
    }

    private void assertRejectedDuringRead(MockHttpServletRequest request, byte[] body) throws Exception {
        TrackingInputStream source = attachBody(request, body);

        filter.doFilter(request, response, chain);

        assertThat(response.getStatus()).isEqualTo(413);
        assertThat(source.bytesRead).isEqualTo(LIMIT + 1);
        assertThat(source.eofReads).isZero();
        assertThat(source.closed).isFalse();
        verify(request).getInputStream();
        verifyNoInteractions(chain);
    }

    private void assertNoErrorResponse() {
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getContentAsByteArray()).isEmpty();
    }

    private static MockHttpServletRequest diagramRequest(long declaredLength) {
        return request("PUT", DIAGRAM_PATH, MediaType.APPLICATION_JSON_VALUE, declaredLength);
    }

    private static MockHttpServletRequest request(String method, String path, String contentType, long declaredLength) {
        MockHttpServletRequest request = spy(new MockHttpServletRequest(method, path));
        doReturn(contentType).when(request).getContentType();
        doReturn(declaredLength).when(request).getContentLengthLong();
        return request;
    }

    private static TrackingInputStream attachBody(MockHttpServletRequest request, byte[] body) throws IOException {
        TrackingInputStream source = new TrackingInputStream(body);
        doReturn(source).when(request).getInputStream();
        return source;
    }

    private static byte[] jsonOfSize(int size) {
        String template = "{\"label\":\"%s\"}";
        return template.formatted("x".repeat(size - template.formatted("").length())).getBytes(StandardCharsets.UTF_8);
    }

    private static final class TrackingInputStream extends DelegatingServletInputStream {
        private int bytesRead;
        private int eofReads;
        private boolean closed;

        private TrackingInputStream(byte[] body) {
            super(new ByteArrayInputStream(body));
        }

        @Override
        public int read() throws IOException {
            int value = super.read();
            if (value == -1) {
                eofReads++;
            } else {
                bytesRead++;
            }
            return value;
        }

        @Override
        public void close() throws IOException {
            closed = true;
            super.close();
        }
    }
}
