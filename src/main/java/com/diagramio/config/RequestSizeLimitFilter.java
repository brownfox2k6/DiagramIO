package com.diagramio.config;

import com.diagramio.api.dto.ErrorResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.InvalidMediaTypeException;
import org.springframework.http.MediaType;
import org.springframework.http.server.RequestPath;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

final class RequestSizeLimitFilter extends OncePerRequestFilter {

    private static final PathPattern API_PATH = PathPatternParser.defaultInstance.parse("/api/v1/**");
    private static final MediaType JSON_SUFFIX = new MediaType("application", "*+json");

    private final int maxRequestBodyBytes;
    private final ObjectMapper objectMapper;

    RequestSizeLimitFilter(RequestBodyLimitProperties properties, ObjectMapper objectMapper) {
        this.maxRequestBodyBytes = properties.maxRequestBodyBytes();
        this.objectMapper = objectMapper;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        if (HttpMethod.OPTIONS.matches(request.getMethod()) || !isJson(request.getContentType())) {
            return true;
        }
        RequestPath path = RequestPath.parse(request.getRequestURI(), request.getContextPath());
        return !API_PATH.matches(path.pathWithinApplication());
    }

    private static boolean isJson(String contentType) {
        if (contentType == null) {
            return false;
        }
        try {
            MediaType type = MediaType.parseMediaType(contentType);
            // Match the standard Jackson MVC converter's JSON media types.
            return MediaType.APPLICATION_JSON.includes(type) || JSON_SUFFIX.includes(type);
        } catch (InvalidMediaTypeException ex) {
            return false;
        }
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (request.getContentLengthLong() > maxRequestBodyBytes) {
            writePayloadTooLarge(request, response);
            return;
        }

        BoundedRequestBodyReader.Body body;
        try {
            body = BoundedRequestBodyReader.read(request.getInputStream(), maxRequestBodyBytes);
        } catch (BoundedRequestBodyReader.BodyTooLargeException ex) {
            writePayloadTooLarge(request, response);
            return;
        }

        chain.doFilter(new ReplayableRequestBodyWrapper(request, body), response);
    }

    private void writePayloadTooLarge(HttpServletRequest request, HttpServletResponse response) throws IOException {
        HttpStatus status = HttpStatus.PAYLOAD_TOO_LARGE;
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        GzipResponseLengthFilter.prepareJsonWrite(response);
        objectMapper.writeValue(response.getOutputStream(), new ErrorResponse(Instant.now(), status.value(),
                status.getReasonPhrase(), "Request body exceeds the limit of " + maxRequestBodyBytes + " bytes",
                request.getRequestURI()));
    }
}
