package com.diagramio.issue30;

import static com.diagramio.issue30.RawJsonFixtures.diagram;
import static com.diagramio.issue30.RawJsonFixtures.writeBytes;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.diagramio.api.version.dto.RestoreVersionResponse;
import com.diagramio.issue30.RawJsonPrototype.Variant;
import com.fasterxml.jackson.core.JsonGenerationException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;

class RawJsonPrototypeTest {
    private static final int BLOCK_BYTES = 8 * 1024;
    private static final Map<Variant, MappingJackson2HttpMessageConverter> CONVERTERS = converters();
    private static final ObjectMapper PARSER = CONVERTERS.get(Variant.A).getObjectMapper();

    private static Map<Variant, MappingJackson2HttpMessageConverter> converters() {
        var converters = new EnumMap<Variant, MappingJackson2HttpMessageConverter>(Variant.class);
        for (var variant : Variant.values()) {
            converters.put(variant, new MappingJackson2HttpMessageConverter(RawJsonPrototype.mapper(variant)));
        }
        return converters;
    }

    @ParameterizedTest
    @EnumSource(value = Variant.class, names = {"B", "C", "D"})
    void candidateKeepsDataAsAnObject(Variant variant) throws IOException {
        byte[] body = writeBytes(CONVERTERS.get(variant), diagram(RawJsonFixtures.EMPTY));
        assertThat(PARSER.readTree(body).path("data").isObject()).isTrue();
    }

    static Stream<RawJsonFixtures.Payload> payloads() {
        return RawJsonFixtures.chunkedPayloads().stream();
    }

    @ParameterizedTest(name = "[{index}] UTF-8 matrix payload")
    @MethodSource("payloads")
    void candidatesKeepTheWholeEnvelopeAndExactBytes(RawJsonFixtures.Payload payload) throws IOException {
        assertThat(RawJsonFixtures.byteLength(payload.json())).isEqualTo(payload.sizeBytes());
        assertEnvelopeParity(payload.json());
    }

    @ParameterizedTest
    @ValueSource(ints = {2499, 2500, 3999, 4000, 7999, 8000})
    void candidatesKeepEmojiAcrossBufferBoundaries(int offset) throws IOException {
        String padding = "x".repeat(offset - RawJsonFixtures.PREFIX.length());
        assertEnvelopeParity(RawJsonFixtures.PREFIX + padding + "😀 " + RawJsonFixtures.ESCAPED + RawJsonFixtures.SUFFIX);
    }

    @Test
    void legacyDataAboveValidationDepthStillSerializes() throws IOException {
        int depth = 220;
        String legacy = "{\"nodes\":[],\"edges\":[],\"legacy\":"
                + "[".repeat(depth) + "0" + "]".repeat(depth) + "}";
        assertEnvelopeParity(legacy);
    }

    private void assertEnvelopeParity(String data) throws IOException {
        JsonNode expectedData = PARSER.readTree(data);
        for (Object dto : RawJsonFixtures.responses(data)) {
            byte[] baseline = writeBytes(CONVERTERS.get(Variant.A), dto);
            JsonNode expected = PARSER.readTree(baseline);
            assertThat(expected.path("data")).isEqualTo(expectedData);
            assertThat(expected.path("data").isObject()).isTrue();
            if (dto instanceof RestoreVersionResponse) {
                assertThat(expected.path("backupVersion")).isEqualTo(PARSER.readTree("""
                        {"id":"00000000-0000-0000-0000-000000000003","versionNumber":3,
                         "note":"Ghi chú\\nbackup","createdBy":"00000000-0000-0000-0000-000000000002",
                         "createdAt":"2026-12-01T10:00:00Z"}
                        """));
            }
            for (var variant : new Variant[]{Variant.B, Variant.C, Variant.D}) {
                byte[] body = writeBytes(CONVERTERS.get(variant), dto);
                assertThat(PARSER.readTree(body)).as("%s %s envelope", variant, dto.getClass()).isEqualTo(expected);
                assertThat(body).as("%s %s bytes", variant, dto.getClass()).isEqualTo(baseline);
            }
        }
    }

    @Test
    void candidatesPreserveWriterOutputWithoutAUtf8Generator() throws IOException {
        String valid = RawJsonFixtures.PREFIX + RawJsonFixtures.ESCAPED + RawJsonFixtures.SUFFIX;
        String malformed = RawJsonFixtures.PREFIX + "\uD800" + RawJsonFixtures.SUFFIX;
        for (String data : new String[]{valid, malformed}) {
            for (Object dto : RawJsonFixtures.responses(data)) {
                String expected = writeToWriter(Variant.A, dto);
                assertThat(writeToWriter(Variant.B, dto)).isEqualTo(expected);
                assertThat(writeToWriter(Variant.C, dto)).isEqualTo(expected);
                assertThat(writeToWriter(Variant.D, dto)).isEqualTo(expected);
            }
        }
    }

    private String writeToWriter(Variant variant, Object dto) throws IOException {
        var writer = new StringWriter();
        CONVERTERS.get(variant).getObjectMapper().writeValue(writer, dto);
        return writer.toString();
    }

    @ParameterizedTest
    @ValueSource(ints = {0xD800, 0xDC00})
    void candidatesPreserveTheBaselineErrorForUnpairedSurrogates(int surrogate) {
        String data = RawJsonFixtures.PREFIX + (char) surrogate + RawJsonFixtures.SUFFIX;
        for (Object dto : RawJsonFixtures.responses(data)) {
            assertMalformedParity(dto);
        }
    }

    private void assertMalformedParity(Object dto) {
        Throwable baseline = catchThrowable(() -> writeBytes(CONVERTERS.get(Variant.A), dto));
        assertThat(baseline).isNotNull();
        Throwable cause = deepestCause(baseline);
        assertThat(cause).isInstanceOf(JsonGenerationException.class);
        for (var variant : new Variant[]{Variant.B, Variant.C, Variant.D}) {
            Throwable failure = catchThrowable(() -> writeBytes(CONVERTERS.get(variant), dto));
            assertThat(failure).as("%s failure", variant).isExactlyInstanceOf(baseline.getClass());
            assertThat(deepestCause(failure)).as("%s root cause", variant)
                    .isExactlyInstanceOf(cause.getClass()).hasMessage(cause.getMessage());
        }
    }

    private Throwable deepestCause(Throwable error) {
        while (error.getCause() != null) {
            error = error.getCause();
        }
        return error;
    }

    @Test
    void candidatesLeaveUnrelatedStringAndJsonNodePropertiesAlone() throws IOException {
        var dto = new Unrelated("{\"a\":1}", PARSER.readTree("{\"b\":2}"));
        JsonNode expected = PARSER.readTree("{\"data\":\"{\\\"a\\\":1}\",\"payload\":{\"b\":2}}");
        for (var converter : CONVERTERS.values()) {
            assertThat(PARSER.readTree(writeBytes(converter, dto))).isEqualTo(expected);
        }
    }

    @Test
    void largeValueUsesBulkWritesInBothCandidates() throws IOException {
        String payload = RawJsonFixtures.PREFIX + "x".repeat(64 * 1024) + RawJsonFixtures.SUFFIX;
        DiagramWriteSizes baseline = writeSizes(Variant.A, payload);
        assertThat(baseline.largestWrite).isLessThan(payload.length());
        for (var variant : new Variant[]{Variant.B, Variant.C}) {
            assertThat(writeSizes(variant, payload).largestWrite).isEqualTo(payload.length());
        }
    }

    @Test
    void chunkedCandidateWritesTwoFullBlocksAndKeepsTheEnvelope() throws IOException {
        String data = RawJsonFixtures.PREFIX + "x".repeat(2 * BLOCK_BYTES) + RawJsonFixtures.SUFFIX;
        var converter = CONVERTERS.get(Variant.D);
        for (Object dto : RawJsonFixtures.responses(data)) {
            var sink = new DiagramWriteSizes();
            converter.write(dto, MediaType.APPLICATION_JSON, new RawJsonFixtures.Message(sink));
            assertThat(sink.fullBlocks).isEqualTo(2);
            assertThat(sink.largestWrite).isEqualTo(BLOCK_BYTES);
            assertThat(writeBytes(converter, dto)).isEqualTo(writeBytes(CONVERTERS.get(Variant.A), dto));
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {8191, 8192, 8193, 16384, 16385})
    void chunkedCandidatePreservesExactSizeAndShortTail(int byteLength) throws IOException {
        String data = RawJsonFixtures.PREFIX
                + "x".repeat(byteLength - RawJsonFixtures.PREFIX.length() - RawJsonFixtures.SUFFIX.length())
                + RawJsonFixtures.SUFFIX;
        assertEnvelopeParity(data);
    }

    @ParameterizedTest
    @CsvSource({"4095,😀", "8189,😀", "8190,😀", "8191,😀", "8190,ệ", "8191,ệ", "8191,é", "8192,😀"})
    void chunkedCandidateKeepsCompleteUnicodeCharactersAtBlockEdges(int offset, String marker) throws IOException {
        String prefix = RawJsonFixtures.PREFIX;
        String data = prefix + "x".repeat(offset - prefix.length())
                + marker + ("y".repeat(BLOCK_BYTES - RawJsonFixtures.byteLength(marker)) + marker).repeat(3)
                + RawJsonFixtures.ESCAPED + RawJsonFixtures.SUFFIX;
        assertEnvelopeParity(data);
    }

    @Test
    void chunkedCandidateFallsBackBeforeWritingAnyBlockForLateMalformedInput() {
        String data = RawJsonFixtures.PREFIX + "x".repeat(2 * BLOCK_BYTES) + "\uD800" + RawJsonFixtures.SUFFIX;
        Object dto = diagram(data);
        var baseline = new ByteArrayOutputStream();
        var chunked = new ByteArrayOutputStream();
        Throwable baselineFailure = catchThrowable(() -> CONVERTERS.get(Variant.A)
                .write(dto, MediaType.APPLICATION_JSON, new RawJsonFixtures.Message(baseline)));
        Throwable chunkedFailure = catchThrowable(() -> CONVERTERS.get(Variant.D)
                .write(dto, MediaType.APPLICATION_JSON, new RawJsonFixtures.Message(chunked)));
        assertThat(chunkedFailure).isExactlyInstanceOf(baselineFailure.getClass());
        assertThat(deepestCause(chunkedFailure)).isInstanceOf(JsonGenerationException.class)
                .hasMessage(deepestCause(baselineFailure).getMessage());
        assertThat(chunked.toByteArray()).isEqualTo(baseline.toByteArray());
    }

    @Test
    void chunkedCandidatePropagatesFailedSecondBlockWithoutWritingTheResponseAgain() throws IOException {
        String data = RawJsonFixtures.PREFIX + "x".repeat(3 * BLOCK_BYTES) + RawJsonFixtures.SUFFIX;
        for (Object dto : RawJsonFixtures.responses(data)) {
            var sink = new FailingSecondBlock();
            Throwable failure = catchThrowable(() -> CONVERTERS.get(Variant.D)
                    .write(dto, MediaType.APPLICATION_JSON, new RawJsonFixtures.Message(sink)));
            assertThat(deepestCause(failure)).isSameAs(sink.failure);
            assertThat(sink.fullBlocks).isEqualTo(2);
            // Jackson's close() can finish the outer object; no bytes from the failed block are retried.
            assertThat(sink.cleanup.toString(StandardCharsets.UTF_8)).isEqualTo("}");
            byte[] baseline = writeBytes(CONVERTERS.get(Variant.A), dto);
            byte[] written = sink.written.toByteArray();
            assertThat(written.length).isBetween(BLOCK_BYTES + 1, 2 * BLOCK_BYTES - 1);
            assertThat(written).isEqualTo(Arrays.copyOf(baseline, written.length));
        }
    }

    private DiagramWriteSizes writeSizes(Variant variant, String payload) throws IOException {
        var sink = new DiagramWriteSizes();
        CONVERTERS.get(variant).write(diagram(payload), MediaType.APPLICATION_JSON, new RawJsonFixtures.Message(sink));
        return sink;
    }

    record Unrelated(String data, JsonNode payload) {}

    private static final class DiagramWriteSizes extends OutputStream {
        private int largestWrite;
        private int fullBlocks;

        @Override
        public void write(int value) {
            largestWrite = Math.max(largestWrite, 1);
        }

        @Override
        public void write(byte[] bytes, int offset, int length) {
            largestWrite = Math.max(largestWrite, length);
            if (length == BLOCK_BYTES) {
                fullBlocks++;
            }
        }
    }

    private static final class FailingSecondBlock extends OutputStream {
        private final IOException failure = new IOException("Second data block stopped");
        private final ByteArrayOutputStream written = new ByteArrayOutputStream();
        private final ByteArrayOutputStream cleanup = new ByteArrayOutputStream();
        private int fullBlocks;

        @Override
        public void write(int value) {
            (fullBlocks == 2 ? cleanup : written).write(value);
        }

        @Override
        public void write(byte[] bytes, int offset, int length) throws IOException {
            if (fullBlocks == 2) {
                cleanup.write(bytes, offset, length);
                return;
            } else if (length == BLOCK_BYTES && ++fullBlocks == 2) {
                throw failure;
            }
            written.write(bytes, offset, length);
        }
    }
}
