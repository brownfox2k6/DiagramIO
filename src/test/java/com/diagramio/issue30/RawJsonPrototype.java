package com.diagramio.issue30;

import com.diagramio.api.diagram.dto.DiagramResponse;
import com.diagramio.api.share.dto.SharedDiagramResponse;
import com.diagramio.api.version.dto.DiagramVersionResponse;
import com.diagramio.api.version.dto.RestoreVersionResponse;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.SerializableString;
import com.fasterxml.jackson.core.io.SerializedString;
import com.fasterxml.jackson.core.json.UTF8JsonGenerator;
import com.fasterxml.jackson.databind.JsonSerializer;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializerProvider;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

final class RawJsonPrototype {
    enum Variant {
        A("RawSerializer"),
        B("SerializedString"),
        C("JDK UTF-8"),
        D("Chunked UTF-8");

        private final String description;

        Variant(String description) {
            this.description = description;
        }

        String description() {
            return description;
        }
    }

    private static final ObjectMapper BASE_MAPPER = bootMapper();

    private RawJsonPrototype() {}

    private static ObjectMapper bootMapper() {
        try (var context = new AnnotationConfigApplicationContext(JacksonAutoConfiguration.class)) {
            return context.getBean(ObjectMapper.class);
        }
    }

    static ObjectMapper mapper(Variant variant) {
        ObjectMapper mapper = BASE_MAPPER.copy();
        Class<?> mixIn = switch (variant) {
            case A -> null;
            case B -> SerializedData.class;
            case C -> JdkData.class;
            case D -> ChunkedData.class;
        };
        if (mixIn != null) {
            for (Class<?> dto : new Class<?>[]{
                    DiagramResponse.class, SharedDiagramResponse.class,
                    DiagramVersionResponse.class, RestoreVersionResponse.class}) {
                mapper.addMixIn(dto, mixIn);
            }
        }
        return mapper;
    }

    abstract static class JdkData {
        @JsonSerialize(using = JdkDataWriter.class)
        abstract String data();
    }

    abstract static class SerializedData {
        @JsonSerialize(using = SerializedDataWriter.class)
        abstract String data();
    }

    abstract static class ChunkedData {
        @JsonSerialize(using = ChunkedDataWriter.class)
        abstract String data();
    }

    public static final class ChunkedDataWriter extends JsonSerializer<String> {
        @Override
        public void serialize(String value, JsonGenerator generator, SerializerProvider provider) throws IOException {
            if (useBaseline(value, generator)) {
                generator.writeRawValue(value);
                return;
            }
            ChunkedUtf8.write(value, generator);
        }
    }

    public static final class SerializedDataWriter extends JsonSerializer<String> {
        @Override
        public void serialize(String value, JsonGenerator generator, SerializerProvider provider) throws IOException {
            if (useBaseline(value, generator)) {
                generator.writeRawValue(value);
                return;
            }
            generator.writeRawValue(new SerializedString(value));
        }
    }

    public static final class JdkDataWriter extends JsonSerializer<String> {
        @Override
        public void serialize(String value, JsonGenerator generator, SerializerProvider provider) throws IOException {
            if (useBaseline(value, generator)) {
                generator.writeRawValue(value);
                return;
            }
            generator.writeRawValue(new Utf8RawValue(value, value.getBytes(StandardCharsets.UTF_8)));
        }
    }

    private static boolean useBaseline(String value, JsonGenerator generator) {
        return generator.getClass() != UTF8JsonGenerator.class || hasUnpairedSurrogate(value);
    }

    private static boolean hasUnpairedSurrogate(String value) {
        for (int i = 0; i < value.length(); i++) {
            char unit = value.charAt(i);
            if (Character.isHighSurrogate(unit)) {
                if (++i == value.length() || !Character.isLowSurrogate(value.charAt(i))) {
                    return true;
                }
            } else if (Character.isLowSurrogate(unit)) {
                return true;
            }
        }
        return false;
    }

    private static final class Utf8RawValue implements SerializableString {
        private final String value;
        private final byte[] bytes;
        private SerializedString otherForms;

        private Utf8RawValue(String value, byte[] bytes) {
            this.value = value;
            this.bytes = bytes;
        }

        private SerializedString otherForms() {
            if (otherForms == null) {
                otherForms = new SerializedString(value);
            }
            return otherForms;
        }

        @Override
        public String getValue() {
            return value;
        }

        @Override
        public int charLength() {
            return value.length();
        }

        @Override
        public byte[] asUnquotedUTF8() {
            return bytes;
        }

        @Override
        public int appendUnquotedUTF8(byte[] target, int offset) {
            if (bytes.length > target.length - offset) {
                return -1;
            }
            System.arraycopy(bytes, 0, target, offset, bytes.length);
            return bytes.length;
        }

        @Override
        public int putUnquotedUTF8(ByteBuffer target) {
            if (bytes.length > target.remaining()) {
                return -1;
            }
            target.put(bytes);
            return bytes.length;
        }

        @Override
        public int writeUnquotedUTF8(OutputStream target) throws IOException {
            target.write(bytes);
            return bytes.length;
        }

        @Override
        public char[] asQuotedChars() {
            return otherForms().asQuotedChars();
        }

        @Override
        public byte[] asQuotedUTF8() {
            return otherForms().asQuotedUTF8();
        }

        @Override
        public int appendQuotedUTF8(byte[] target, int offset) {
            return otherForms().appendQuotedUTF8(target, offset);
        }

        @Override
        public int appendQuoted(char[] target, int offset) {
            return otherForms().appendQuoted(target, offset);
        }

        @Override
        public int appendUnquoted(char[] target, int offset) {
            return otherForms().appendUnquoted(target, offset);
        }

        @Override
        public int putQuotedUTF8(ByteBuffer target) throws IOException {
            return otherForms().putQuotedUTF8(target);
        }

        @Override
        public int writeQuotedUTF8(OutputStream target) throws IOException {
            return otherForms().writeQuotedUTF8(target);
        }
    }
}
