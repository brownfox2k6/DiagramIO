package com.diagramio.config;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

final class BoundedRequestBodyReader {

    private static final int CHUNK_SIZE = 8 * 1024;

    private BoundedRequestBodyReader() {
    }

    static Body read(InputStream input, int maxBytes) throws IOException {
        if (maxBytes <= 0) {
            throw new IllegalArgumentException("maxBytes must be positive");
        }

        List<byte[]> chunks = new ArrayList<>();
        int size = 0;
        while (size < maxBytes) {
            int firstByte = input.read();
            if (firstByte == -1) {
                break;
            }

            byte[] chunk = new byte[Math.min(CHUNK_SIZE, maxBytes - size)];
            chunk[0] = (byte) firstByte;
            int length = 1 + input.readNBytes(chunk, 1, chunk.length - 1);
            chunks.add(length == chunk.length ? chunk : Arrays.copyOf(chunk, length));
            size += length;
            if (length < chunk.length) {
                break;
            }
        }

        // At the limit, one more read distinguishes EOF from an oversized body.
        if (size == maxBytes && input.read() != -1) {
            throw new BodyTooLargeException(maxBytes);
        }
        return new Body(chunks, size);
    }

    static final class Body {
        private final List<byte[]> chunks;
        private final int size;

        private Body(List<byte[]> chunks, int size) {
            this.chunks = chunks;
            this.size = size;
        }

        int size() {
            return size;
        }

        InputStream openStream() {
            List<InputStream> streams = chunks.stream().<InputStream>map(ByteArrayInputStream::new).toList();
            return new SequenceInputStream(Collections.enumeration(streams));
        }
    }

    static final class BodyTooLargeException extends IOException {
        private BodyTooLargeException(int maxBytes) {
            super("Request body exceeds " + maxBytes + " bytes");
        }
    }
}
