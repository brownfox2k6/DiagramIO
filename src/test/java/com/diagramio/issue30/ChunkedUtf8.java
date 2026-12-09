package com.diagramio.issue30;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.SerializableString;
import com.fasterxml.jackson.core.io.SerializedString;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CoderResult;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

final class ChunkedUtf8 {
    static final int BLOCK_BYTES = 8 * 1024;
    private static final int INPUT_CHARS = 4 * 1024;

    private ChunkedUtf8() {}

    /** The caller has already verified support for the UTF-8 generator and well-formed input. */
    static void write(String text, JsonGenerator generator) throws IOException {
        var encoder = StandardCharsets.UTF_8.newEncoder();
        var input = CharBuffer.allocate(Math.min(INPUT_CHARS, text.length()));
        int capacity = (int) Math.min(BLOCK_BYTES, Math.max(4L, 3L * text.length()));
        var output = ByteBuffer.allocate(capacity);
        var chunk = new Chunk(text, output.array());
        int inputStart = 0;
        do {
            int length = Math.min(input.capacity(), text.length() - inputStart);
            text.getChars(inputStart, inputStart + length, input.array(), 0);
            input.clear().limit(length);
            boolean end = inputStart + length == text.length();
            CoderResult result;
            do {
                result = encoder.encode(input, output, end);
                if (result.isError()) {
                    result.throwException();
                }
                if (result.isOverflow()) {
                    chunk.emit(generator, inputStart + input.position(), output.position(), false);
                    output.clear();
                }
            } while (result.isOverflow());
            // On underflow, an unconsumed high surrogate is included in the next input window.
            inputStart += input.position();
        } while (inputStart < text.length());

        CoderResult result;
        do {
            result = encoder.flush(output);
            if (result.isError()) {
                result.throwException();
            }
            if (result.isOverflow()) {
                chunk.emit(generator, inputStart, output.position(), false);
                output.clear();
            }
        } while (result.isOverflow());
        chunk.emit(generator, inputStart, output.position(), true);
    }

    /**
     * One cursor is borrowed by the verified generator for each synchronous write.
     * The generator copies or writes its bytes before the cursor or scratch is reused.
     */
    private static final class Chunk implements SerializableString {
        private final String text;
        private final byte[] scratch;
        private final byte[][] overflowLengths = new byte[3][];
        private int start;
        private int end;
        private int size;
        private boolean last;
        private boolean started;
        private SerializedString otherForms;

        private Chunk(String text, byte[] scratch) {
            this.text = text;
            this.scratch = scratch;
        }

        private void emit(JsonGenerator generator, int charEnd, int byteCount, boolean finalChunk) throws IOException {
            if (started && byteCount == 0) {
                return;
            }
            end = charEnd;
            size = byteCount;
            last = finalChunk;
            otherForms = null;
            if (started) {
                generator.writeRaw(this);
            } else {
                generator.writeRawValue(this);
                started = true;
            }
            start = end;
        }

        @Override
        public String getValue() {
            return text.substring(start, end);
        }

        @Override
        public int charLength() {
            return end - start;
        }

        @Override
        public int appendUnquotedUTF8(byte[] target, int offset) {
            if (size > target.length - offset) {
                return -1;
            }
            System.arraycopy(scratch, 0, target, offset, size);
            return size;
        }

        @Override
        public byte[] asUnquotedUTF8() {
            if (size == scratch.length) {
                return scratch;
            }
            if (last) {
                return Arrays.copyOf(scratch, size);
            }
            // Overflow leaves at most three bytes free because the next UTF-8 scalar needs at most four.
            int index = scratch.length - size - 1;
            byte[] exact = overflowLengths[index];
            if (exact == null) {
                exact = new byte[size];
                overflowLengths[index] = exact;
            }
            System.arraycopy(scratch, 0, exact, 0, size);
            return exact;
        }

        @Override
        public int putUnquotedUTF8(ByteBuffer target) {
            if (size > target.remaining()) {
                return -1;
            }
            target.put(scratch, 0, size);
            return size;
        }

        @Override
        public int writeUnquotedUTF8(OutputStream target) throws IOException {
            target.write(scratch, 0, size);
            return size;
        }

        private SerializedString otherForms() {
            if (otherForms == null) {
                otherForms = new SerializedString(getValue());
            }
            return otherForms;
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
