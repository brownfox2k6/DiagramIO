package com.diagramio.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.DelegatingServletInputStream;
import org.springframework.mock.web.MockHttpServletRequest;

class ReplayableRequestBodyWrapperTest {

    @Test
    void replaysOriginalJsonBytes() throws IOException {
        byte[] content = "{\n  \"label\": \"Tiếng Việt 🙂\"\n}".getBytes(StandardCharsets.UTF_8);
        ServletInputStream input = wrap(new MockHttpServletRequest(), content).getInputStream();

        assertThat(input.readNBytes(content.length)).isEqualTo(content);
        assertThat(input.isFinished()).isTrue();
        assertThat(input.read()).isEqualTo(-1);
    }

    @Test
    void emptyBodyIsFinishedBeforeReading() throws IOException {
        ServletInputStream input = wrap(new MockHttpServletRequest(), new byte[0]).getInputStream();

        assertThat(input.isFinished()).isTrue();
        assertThat(input.isReady()).isFalse();
        assertThat(input.read()).isEqualTo(-1);
        assertThat(input.read(new byte[1], 0, 1)).isEqualTo(-1);
        assertThat(input.read(new byte[0], 0, 0)).isZero();
    }

    @Test
    void tracksFinishedStateImmediatelyAfterReadingTheLastByte() throws IOException {
        ServletInputStream input = wrap(new MockHttpServletRequest(), new byte[] {1, -1}).getInputStream();

        assertThat(input.isFinished()).isFalse();
        assertThat(input.isReady()).isTrue();
        assertThat(input.read()).isEqualTo(1);
        assertThat(input.isFinished()).isFalse();
        assertThat(input.read()).isEqualTo(255);
        assertThat(input.isFinished()).isTrue();
        assertThat(input.read()).isEqualTo(-1);
    }

    @Test
    void bulkReadRespectsOffsetAndLength() throws IOException {
        ServletInputStream input = wrap(new MockHttpServletRequest(), new byte[] {1, 2, 3}).getInputStream();
        byte[] destination = {9, 9, 9, 9};

        assertThat(input.read(destination, 1, 2)).isEqualTo(2);
        assertThat(destination).isEqualTo(new byte[] {9, 1, 2, 9});
        assertThat(input.isFinished()).isFalse();
        assertThat(input.read(destination, 0, 1)).isEqualTo(1);
        assertThat(destination).isEqualTo(new byte[] {3, 1, 2, 9});
        assertThat(input.isFinished()).isTrue();
        assertThat(input.read(destination, 0, 1)).isEqualTo(-1);
    }

    @Test
    void zeroLengthReadDoesNotAdvanceThePosition() throws IOException {
        ServletInputStream input = wrap(new MockHttpServletRequest(), new byte[] {7}).getInputStream();

        assertThat(input.read(new byte[1], 1, 0)).isZero();
        assertThat(input.isFinished()).isFalse();
        assertThat(input.read()).isEqualTo(7);
        assertThat(input.read(new byte[1], 1, 0)).isZero();
    }

    @Test
    void replaysAcrossMultipleChunks() throws IOException {
        byte[] content = "Tiếng Việt 🙂\n".repeat(1_500).getBytes(StandardCharsets.UTF_8);
        ServletInputStream input = wrap(new MockHttpServletRequest(), content).getInputStream();

        assertThat(input.readNBytes(content.length)).isEqualTo(content);
        assertThat(input.isFinished()).isTrue();
        assertThat(input.read()).isEqualTo(-1);
    }

    @Test
    void readerUsesDeclaredUtf8ForVietnameseAndEmoji() throws IOException {
        String content = "Tiếng Việt 🙂";
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setCharacterEncoding(StandardCharsets.UTF_8.name());
        BufferedReader reader = wrap(request, content.getBytes(StandardCharsets.UTF_8)).getReader();

        assertThat(reader.readLine()).isEqualTo(content);
        assertThat(reader.read()).isEqualTo(-1);
    }

    @Test
    void readerHonorsAnExplicitNonUtf8Encoding() throws IOException {
        String content = "Tiếng Việt 🙂";
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setCharacterEncoding(StandardCharsets.UTF_16LE.name());
        BufferedReader reader = wrap(request, content.getBytes(StandardCharsets.UTF_16LE)).getReader();

        assertThat(reader.readLine()).isEqualTo(content);
    }

    @Test
    void readerUsesServletFallbackWhenEncodingIsAbsent() throws IOException {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setContentType("application/json");
        ReplayableRequestBodyWrapper wrapper = wrap(request, new byte[] {(byte) 0xe9});

        assertThat(wrapper.getReader().read()).isEqualTo(0xe9);
        assertThat(wrapper.getCharacterEncoding()).isNull();
    }

    @Test
    void repeatedGetInputStreamReusesPositionAndDisallowsGetReader() throws IOException {
        ReplayableRequestBodyWrapper wrapper = wrap(new MockHttpServletRequest(), new byte[] {1, 2});
        ServletInputStream input = wrapper.getInputStream();

        assertThat(input.read()).isEqualTo(1);
        assertThat(wrapper.getInputStream()).isSameAs(input);
        assertThat(wrapper.getInputStream().read()).isEqualTo(2);
        assertThatIllegalStateException().isThrownBy(wrapper::getReader);
    }

    @Test
    void repeatedGetReaderReusesPositionAndDisallowsGetInputStream() throws IOException {
        ReplayableRequestBodyWrapper wrapper = wrap(new MockHttpServletRequest(), new byte[] {'a', 'b'});
        BufferedReader reader = wrapper.getReader();

        assertThat(reader.read()).isEqualTo((int) 'a');
        assertThat(wrapper.getReader()).isSameAs(reader);
        assertThat(wrapper.getReader().read()).isEqualTo((int) 'b');
        assertThatIllegalStateException().isThrownBy(wrapper::getInputStream);
    }

    @Test
    void replayAndCloseDoNotReadOrCloseOriginalInputStream() throws IOException {
        byte[] content = {1, 2, 3};
        HttpServletRequest request = mock(HttpServletRequest.class);
        ServletInputStream original = spy(new DelegatingServletInputStream(new ByteArrayInputStream(content)));
        when(request.getInputStream()).thenReturn(original);
        BoundedRequestBodyReader.Body body = BoundedRequestBodyReader.read(request.getInputStream(), 8);
        clearInvocations(request, original);
        ReplayableRequestBodyWrapper wrapper = new ReplayableRequestBodyWrapper(request, body);

        try (ServletInputStream replay = wrapper.getInputStream()) {
            assertThat(replay.readNBytes(content.length)).isEqualTo(content);
        }
        verifyNoInteractions(request, original);
    }

    @Test
    void delegatesRequestMetadataAndKnownContentLength() throws IOException {
        byte[] content = {1, 2, 3};
        MockHttpServletRequest request = new MockHttpServletRequest("PUT", "/api/v1/diagrams/diagram-id");
        request.setContentType("application/json");
        request.setContent(content);
        request.addHeader("Content-Length", "3");
        request.addHeader("X-Trace-Id", "trace-id");
        request.setAttribute("request-marker", "marker");
        Principal principal = () -> "diagram-owner";
        request.setUserPrincipal(principal);
        ReplayableRequestBodyWrapper wrapper = wrap(request, content);

        assertThat(wrapper.getMethod()).isEqualTo("PUT");
        assertThat(wrapper.getRequestURI()).isEqualTo("/api/v1/diagrams/diagram-id");
        assertThat(wrapper.getContentType()).isEqualTo("application/json");
        assertThat(wrapper.getHeader("X-Trace-Id")).isEqualTo("trace-id");
        assertThat(wrapper.getAttribute("request-marker")).isEqualTo("marker");
        assertThat(wrapper.getUserPrincipal()).isSameAs(principal);
        assertThat(wrapper.getHeader("Content-Length")).isEqualTo("3");
        assertThat(wrapper.getContentLength()).isEqualTo(3);
        assertThat(wrapper.getContentLengthLong()).isEqualTo(3);
    }

    @Test
    void preservesUnknownLengthAndChunkedHeader() throws IOException {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Transfer-Encoding", "chunked");
        byte[] content = {1, 2, 3};
        ReplayableRequestBodyWrapper wrapper = wrap(request, content);

        assertThat(wrapper.getHeader("Transfer-Encoding")).isEqualTo("chunked");
        assertThat(wrapper.getHeader("Content-Length")).isNull();
        assertThat(wrapper.getContentLength()).isEqualTo(-1);
        assertThat(wrapper.getContentLengthLong()).isEqualTo(-1);
        assertThat(wrapper.getInputStream().readNBytes(content.length)).isEqualTo(content);
    }

    @Test
    void rejectsNonBlockingReadListener() throws IOException {
        ServletInputStream input = wrap(new MockHttpServletRequest(), new byte[] {1}).getInputStream();
        ReadListener listener = mock(ReadListener.class);

        assertThatIllegalStateException().isThrownBy(() -> input.setReadListener(listener));
        verifyNoInteractions(listener);
    }

    private static ReplayableRequestBodyWrapper wrap(HttpServletRequest request, byte[] content) throws IOException {
        BoundedRequestBodyReader.Body body = BoundedRequestBodyReader.read(
                new ByteArrayInputStream(content), Math.max(1, content.length));
        return new ReplayableRequestBodyWrapper(request, body);
    }
}
