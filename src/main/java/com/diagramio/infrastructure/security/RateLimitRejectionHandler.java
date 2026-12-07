package com.diagramio.infrastructure.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;

/** Callback xử lý phản hồi 429 khi vượt ngưỡng tần suất, tách biệt khỏi lớp API/JSON DTO. */
@FunctionalInterface
public interface RateLimitRejectionHandler {

    void onRejected(HttpServletRequest request, HttpServletResponse response, long retryAfterSeconds)
            throws IOException;
}
