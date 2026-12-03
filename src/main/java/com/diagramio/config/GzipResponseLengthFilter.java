package com.diagramio.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;
import java.io.IOException;
import java.util.Arrays;
import org.springframework.http.HttpHeaders;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.WebUtils;

/** Lets Tomcat see the byte count of small JSON bodies before it chooses a content encoding. */
final class GzipResponseLengthFilter extends OncePerRequestFilter {

    private final int threshold;
    private final String[] mimeTypes;

    GzipResponseLengthFilter(int threshold, String[] mimeTypes) {
        this.threshold = threshold;
        this.mimeTypes = mimeTypes;
    }

    static void prepareJsonWrite(HttpServletResponse response) {
        LengthResponse wrapped = WebUtils.getNativeResponse(response, LengthResponse.class);
        if (wrapped != null) {
            wrapped.jsonWrite = true;
        }
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return "HEAD".equals(request.getMethod());
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        LengthResponse wrapped = new LengthResponse(request, response);
        chain.doFilter(request, wrapped);
        wrapped.setLengthIfBuffered();
    }

    private final class LengthResponse extends HttpServletResponseWrapper {
        private final HttpServletRequest request;
        private ServletOutputStream stream;
        private boolean jsonWrite;
        private int bufferedBytes;
        private boolean buffering;
        private boolean passThrough;

        private LengthResponse(HttpServletRequest request, HttpServletResponse response) {
            super(response);
            this.request = request;
        }

        @Override
        public ServletOutputStream getOutputStream() throws IOException {
            // A direct servlet writer may stream and explicitly flush at any time.
            if (!jsonWrite) {
                return super.getOutputStream();
            }
            if (stream == null) {
                ServletOutputStream output = super.getOutputStream();
                stream = new ServletOutputStream() {
                    @Override
                    public void write(int value) throws IOException {
                        beforeWrite(1);
                        output.write(value);
                    }

                    @Override
                    public void write(byte[] bytes, int offset, int length) throws IOException {
                        beforeWrite(length);
                        output.write(bytes, offset, length);
                    }

                    @Override
                    public void flush() throws IOException {
                        // Jackson flushes after serialization. Let the filter finish small bodies first.
                        if (!buffering || !canSetLength()) {
                            passThrough = true;
                            output.flush();
                        }
                    }

                    @Override
                    public void close() throws IOException {
                        setLengthIfBuffered();
                        output.close();
                    }

                    @Override
                    public boolean isReady() {
                        return output.isReady();
                    }

                    @Override
                    public void setWriteListener(WriteListener listener) {
                        passThrough = true;
                        output.setWriteListener(listener);
                    }
                };
            }
            return stream;
        }

        @Override
        public void flushBuffer() throws IOException {
            if (!buffering || !canSetLength()) {
                passThrough = true;
                super.flushBuffer();
            }
        }

        @Override
        public void resetBuffer() {
            super.resetBuffer();
            clearBufferState();
        }

        @Override
        public void reset() {
            super.reset();
            stream = null;
            jsonWrite = false;
            clearBufferState();
        }

        private void clearBufferState() {
            bufferedBytes = 0;
            buffering = false;
            passThrough = false;
        }

        private void beforeWrite(int length) {
            if (passThrough || length == 0) {
                return;
            }
            if (!canSetLength() || length >= threshold - bufferedBytes) {
                passThrough = true;
                return;
            }
            if (!buffering) {
                // Reuse the servlet buffer. The threshold is enough to hold any smaller body.
                if (getBufferSize() < threshold) {
                    setBufferSize(threshold);
                }
                buffering = true;
            }
            bufferedBytes += length;
        }

        private void setLengthIfBuffered() {
            if (buffering && canSetLength()) {
                setContentLength(bufferedBytes);
            }
        }

        private boolean canSetLength() {
            int status = getStatus();
            if (passThrough || request.isAsyncStarted() || isCommitted() || containsHeader(HttpHeaders.CONTENT_LENGTH)
                    || containsHeader(HttpHeaders.CONTENT_ENCODING) || containsHeader(HttpHeaders.TRANSFER_ENCODING)
                    || status < 200 || status == 204 || status == 205 || status == 304) {
                return false;
            }
            String contentType = getContentType();
            if (contentType == null) {
                return false;
            }
            int separator = contentType.indexOf(';');
            String mimeType = separator < 0 ? contentType : contentType.substring(0, separator).trim();
            return Arrays.stream(mimeTypes).anyMatch(mimeType::equalsIgnoreCase);
        }
    }
}
