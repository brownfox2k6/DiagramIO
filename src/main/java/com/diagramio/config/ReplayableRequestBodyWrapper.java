package com.diagramio.config;

import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

final class ReplayableRequestBodyWrapper extends HttpServletRequestWrapper {

    private final BoundedRequestBodyReader.Body body;
    private ServletInputStream inputStream;
    private BufferedReader reader;

    ReplayableRequestBodyWrapper(HttpServletRequest request, BoundedRequestBodyReader.Body body) {
        super(request);
        this.body = Objects.requireNonNull(body, "body");
    }

    @Override
    public ServletInputStream getInputStream() {
        if (reader != null) {
            throw new IllegalStateException("getReader() has already been called");
        }
        if (inputStream == null) {
            inputStream = new ReplayServletInputStream(body);
        }
        return inputStream;
    }

    @Override
    public BufferedReader getReader() throws IOException {
        if (inputStream != null) {
            throw new IllegalStateException("getInputStream() has already been called");
        }
        if (reader == null) {
            String encoding = getCharacterEncoding();
            if (encoding == null) {
                encoding = StandardCharsets.ISO_8859_1.name();
            }
            reader = new BufferedReader(new InputStreamReader(new ReplayServletInputStream(body), encoding));
        }
        return reader;
    }

    private static final class ReplayServletInputStream extends ServletInputStream {
        private final InputStream replay;
        private int remaining;
        private boolean closed;

        private ReplayServletInputStream(BoundedRequestBodyReader.Body body) {
            replay = body.openStream();
            remaining = body.size();
        }

        @Override
        public int read() throws IOException {
            requireOpen();
            if (isFinished()) {
                return -1;
            }
            int value = replay.read();
            if (value != -1) {
                remaining--;
            }
            return value;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            Objects.checkFromIndexSize(offset, length, buffer.length);
            requireOpen();
            if (length == 0) {
                return 0;
            }
            if (isFinished()) {
                return -1;
            }
            int count = replay.read(buffer, offset, length);
            if (count > 0) {
                remaining -= count;
            }
            return count;
        }

        @Override
        public boolean isFinished() {
            return remaining == 0;
        }

        @Override
        public boolean isReady() {
            return !closed && !isFinished();
        }

        @Override
        public void setReadListener(ReadListener listener) {
            Objects.requireNonNull(listener, "listener");
            throw new IllegalStateException("Request body replay supports synchronous reads only");
        }

        @Override
        public void close() throws IOException {
            if (!closed) {
                closed = true;
                replay.close();
            }
        }

        private void requireOpen() throws IOException {
            if (closed) {
                throw new IOException("Request body replay stream is closed");
            }
        }
    }
}
