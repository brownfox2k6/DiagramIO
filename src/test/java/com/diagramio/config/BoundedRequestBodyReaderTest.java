package com.diagramio.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.diagramio.config.BoundedRequestBodyReader.Body;
import com.diagramio.config.BoundedRequestBodyReader.BodyTooLargeException;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class BoundedRequestBodyReaderTest {

    @Test
    void readsEmptyBody() throws IOException {
        byte[] content = new byte[0];

        assertBody(BoundedRequestBodyReader.read(new ByteArrayInputStream(content), 8), content);
    }

    @ParameterizedTest
    @ValueSource(ints = {8, Integer.MAX_VALUE})
    void readsBodyBelowLimit(int maxBytes) throws IOException {
        byte[] content = {0, 1, -1};

        assertBody(BoundedRequestBodyReader.read(new ByteArrayInputStream(content), maxBytes), content);
    }

    @Test
    void acceptsBodyExactlyAtLimit() throws IOException {
        byte[] content = {0, 1, -1};
        TrackingInputStream input = new TrackingInputStream(content, content.length);

        assertBody(BoundedRequestBodyReader.read(input, content.length), content);
        assertThat(input.eofReads).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(ints = {9, 96})
    void rejectsOversizedBodyAtFirstExcessByte(int contentLength) {
        TrackingInputStream input = new TrackingInputStream(new byte[contentLength], contentLength);

        assertThatThrownBy(() -> BoundedRequestBodyReader.read(input, 8))
                .isExactlyInstanceOf(BodyTooLargeException.class);
        assertThat(input.bytesRead).isEqualTo(9);
        assertThat(input.eofReads).isZero();
        assertThat(input.closed).isFalse();
    }

    @Test
    void readsShortChunksAndReplaysAcrossBufferBoundaries() throws IOException {
        byte[] content = "diagram-data\n".repeat(1_500).getBytes(StandardCharsets.UTF_8);
        TrackingInputStream input = new TrackingInputStream(content, 3);

        Body body = BoundedRequestBodyReader.read(input, content.length + 10);

        assertBody(body, content);
        assertBody(body, content);
        assertThat(input.bytesRead).isEqualTo(content.length);
    }

    @Test
    void measuresUtf8InBytesAndReplaysItUnchanged() throws IOException {
        String text = "Việt🙂";
        byte[] content = text.getBytes(StandardCharsets.UTF_8);

        assertBody(BoundedRequestBodyReader.read(new ByteArrayInputStream(content), content.length), content);
        assertThatThrownBy(() -> BoundedRequestBodyReader.read(new ByteArrayInputStream(content), text.length()))
                .isExactlyInstanceOf(BodyTooLargeException.class);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1})
    void rejectsNonPositiveLimitBeforeReading(int maxBytes) {
        TrackingInputStream input = new TrackingInputStream(new byte[] {1}, 1);

        assertThatIllegalArgumentException().isThrownBy(() -> BoundedRequestBodyReader.read(input, maxBytes));
        assertThat(input.bytesRead).isZero();
        assertThat(input.eofReads).isZero();
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 8})
    void propagatesOriginalIOException(int maxBytes) {
        IOException failure = new IOException("source read failed");
        InputStream input = new InputStream() {
            private boolean firstByteRead;

            @Override
            public int read() throws IOException {
                if (firstByteRead) {
                    throw failure;
                }
                firstByteRead = true;
                return 1;
            }
        };

        assertThatThrownBy(() -> BoundedRequestBodyReader.read(input, maxBytes)).isSameAs(failure);
    }

    @Test
    void leavesSourceOpenAfterReadingAndClosingReplay() throws IOException {
        byte[] content = {1, 2, 3};
        TrackingInputStream input = new TrackingInputStream(content, content.length);

        assertBody(BoundedRequestBodyReader.read(input, 8), content);
        assertThat(input.closed).isFalse();
    }

    private static void assertBody(Body body, byte[] expected) throws IOException {
        assertThat(body.size()).isEqualTo(expected.length);
        try (InputStream replay = body.openStream()) {
            assertThat(replay.readNBytes(expected.length)).isEqualTo(expected);
            assertThat(replay.read()).isEqualTo(-1);
        }
    }

    private static final class TrackingInputStream extends InputStream {
        private final ByteArrayInputStream source;
        private final int maxChunkSize;
        private int bytesRead;
        private int eofReads;
        private boolean closed;

        private TrackingInputStream(byte[] content, int maxChunkSize) {
            this.source = new ByteArrayInputStream(content);
            this.maxChunkSize = maxChunkSize;
        }

        @Override
        public int read() {
            int value = source.read();
            recordRead(value == -1 ? -1 : 1);
            return value;
        }

        @Override
        public int read(byte[] bytes, int offset, int length) {
            int count = source.read(bytes, offset, Math.min(length, maxChunkSize));
            recordRead(count);
            return count;
        }

        @Override
        public void close() {
            closed = true;
        }

        private void recordRead(int count) {
            if (count < 0) {
                eofReads++;
            } else {
                bytesRead += count;
            }
        }
    }
}
