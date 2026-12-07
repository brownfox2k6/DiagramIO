package com.diagramio.infrastructure.security;

import com.diagramio.domain.security.AuthRateLimiter;
import com.diagramio.domain.security.RateLimitDecision;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Locale;
import java.util.Map;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Chặn sớm các yêu cầu vượt ngưỡng trên 3 endpoint xác thực công khai
 * (/login, /register, /refresh-token) trước khi đi tới AuthService / BCrypt.
 *
 * <p>Không đánh dấu @Component; được đăng ký duy nhất trong chuỗi SecurityConfig.
 */
public class AuthRateLimitFilter extends OncePerRequestFilter {

    private static final Map<String, String> AUTH_ENDPOINTS = Map.of(
            "/api/v1/auth/login", "login",
            "/api/v1/auth/register", "register",
            "/api/v1/auth/refresh-token", "refresh-token");

    private final AuthRateLimiter rateLimiter;
    private final RateLimitRejectionHandler rejectionHandler;

    public AuthRateLimitFilter(AuthRateLimiter rateLimiter, RateLimitRejectionHandler rejectionHandler) {
        this.rateLimiter = rateLimiter;
        this.rejectionHandler = rejectionHandler;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String endpoint = extractEndpoint(request);
        if (endpoint == null) {
            chain.doFilter(request, response);
            return;
        }
        RateLimitDecision decision = rateLimiter.check(endpoint, extractClientIp(request));
        if (!decision.allowed()) {
            rejectionHandler.onRejected(request, response, decision.retryAfterSeconds());
            return;
        }
        chain.doFilter(request, response);
    }

    private static String extractEndpoint(HttpServletRequest request) {
        if (!"POST".equalsIgnoreCase(request.getMethod())) {
            return null;
        }
        String uri = request.getRequestURI();
        if (uri == null) {
            return null;
        }
        String contextPath = request.getContextPath();
        String path = (contextPath != null && !contextPath.isEmpty() && uri.startsWith(contextPath))
                ? uri.substring(contextPath.length())
                : uri;
        return AUTH_ENDPOINTS.get(path);
    }

    private static String extractClientIp(HttpServletRequest request) {
        String remoteAddr = request.getRemoteAddr();
        if (remoteAddr == null || remoteAddr.isBlank()) {
            return "unknown";
        }
        return remoteAddr.trim().toLowerCase(Locale.ROOT);
    }
}
