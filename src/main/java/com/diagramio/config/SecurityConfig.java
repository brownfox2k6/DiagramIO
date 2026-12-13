package com.diagramio.config;

import com.diagramio.api.dto.ErrorResponse;
import com.diagramio.domain.security.AuthRateLimiter;
import com.diagramio.domain.share.ShareService;
import com.diagramio.infrastructure.security.AuthRateLimitFilter;
import com.diagramio.infrastructure.security.JwtAuthenticationFilter;
import com.diagramio.infrastructure.security.JwtTokenProvider;
import com.diagramio.infrastructure.security.RateLimitRejectionHandler;
import com.diagramio.infrastructure.security.ShareTokenAuthenticationFilter;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.util.matcher.AntPathRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

/**
 * Bảo mật: stateless, endpoint công khai được mở, còn lại phải xác thực.
 * /api/v1/shares/** công khai để xem sơ đồ qua link chia sẻ; GET /api/v1/diagrams/* công khai cho sơ đồ public.
 * Người gọi được xác định bởi filter JWT rồi filter X-Share-Token (link chia sẻ); hai filter không tự
 * từ chối, request chưa xác thực vào endpoint cần đăng nhập sẽ nhận 401 dạng JSON.
 */
@Configuration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@EnableConfigurationProperties(CorsProperties.class)
public class SecurityConfig {

    private static final String[] PUBLIC_ENDPOINTS = {
            "/api/v1/health",
            "/api/v1/auth/register",
            "/api/v1/auth/login",
            "/api/v1/auth/refresh-token",
            "/api/v1/shares/**",
            "/v3/api-docs/**",
            "/v3/api-docs.yaml",
            "/swagger-ui.html",
            "/swagger-ui/**"
    };

    private static final String[] PUBLIC_ACTUATOR_GET_ENDPOINTS = {
            "/actuator/health",
            "/actuator/health/liveness",
            "/actuator/health/readiness",
            "/actuator/prometheus"
    };

    private static final RequestMatcher EXPORT_ENDPOINTS = new OrRequestMatcher(
            AntPathRequestMatcher.antMatcher(HttpMethod.POST, "/api/v1/diagrams/*/exports"),
            AntPathRequestMatcher.antMatcher(HttpMethod.GET, "/api/v1/diagrams/*/exports/*"),
            AntPathRequestMatcher.antMatcher(HttpMethod.GET, "/api/v1/diagrams/*/exports/*/download"),
            AntPathRequestMatcher.antMatcher(HttpMethod.HEAD, "/api/v1/diagrams/*/exports/*"),
            AntPathRequestMatcher.antMatcher(HttpMethod.HEAD, "/api/v1/diagrams/*/exports/*/download"));

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http,
                                                   JwtTokenProvider jwtTokenProvider,
                                                   ShareService shareService,
                                                   ObjectMapper objectMapper,
                                                   ObjectProvider<AuthRateLimiter> authRateLimiterProvider)
            throws Exception {
        http
                .cors(Customizer.withDefaults())
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .exceptionHandling(e -> e.authenticationEntryPoint(jsonUnauthorizedEntryPoint(objectMapper)))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.GET, PUBLIC_ACTUATOR_GET_ENDPOINTS).permitAll()
                        .requestMatchers("/actuator/**").denyAll()
                        .requestMatchers(PUBLIC_ENDPOINTS).permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/v1/diagrams/*").permitAll()
                        .requestMatchers(EXPORT_ENDPOINTS).permitAll()
                        .anyRequest().authenticated())
                .addFilterBefore(new JwtAuthenticationFilter(jwtTokenProvider),
                        UsernamePasswordAuthenticationFilter.class)
                .addFilterAfter(new ShareTokenAuthenticationFilter(shareService, EXPORT_ENDPOINTS),
                        JwtAuthenticationFilter.class);
        AuthRateLimiter rateLimiter = authRateLimiterProvider.getIfAvailable();
        if (rateLimiter != null) {
            http.addFilterBefore(
                    new AuthRateLimitFilter(rateLimiter, jsonRateLimitRejectionHandler(objectMapper)),
                    JwtAuthenticationFilter.class);
        }
        return http.build();
    }

    @Bean
    public UrlBasedCorsConfigurationSource corsConfigurationSource(CorsProperties properties) {
        CorsConfiguration cors = new CorsConfiguration();
        cors.setAllowedOrigins(properties.allowedOrigins());
        cors.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        cors.setAllowedHeaders(List.of("Authorization", "Content-Type", "X-Share-Token", "If-None-Match",
                "Accept", "Origin"));
        List<String> exposedHeaders = List.of("Location", "ETag", "Retry-After", "X-Total-Count");
        cors.setExposedHeaders(exposedHeaders);
        cors.setMaxAge(3600L);

        CorsConfiguration downloadCors = new CorsConfiguration(cors);
        List<String> downloadHeaders = new ArrayList<>(exposedHeaders);
        downloadHeaders.add(HttpHeaders.CONTENT_DISPOSITION);
        downloadCors.setExposedHeaders(downloadHeaders);

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/v1/diagrams/*/exports/*/download", downloadCors);
        source.registerCorsConfiguration("/**", cors);
        return source;
    }

    /** Trả 401 cùng khung JSON với GlobalExceptionHandler. */
    private static AuthenticationEntryPoint jsonUnauthorizedEntryPoint(ObjectMapper objectMapper) {
        return (request, response, exception) -> writeJsonError(
                response, objectMapper, HttpStatus.UNAUTHORIZED, "Authentication required", request.getRequestURI());
    }

    /** Trả 429 kèm Retry-After và khung JSON ErrorResponse chuẩn. */
    private static RateLimitRejectionHandler jsonRateLimitRejectionHandler(ObjectMapper objectMapper) {
        return (request, response, retryAfterSeconds) -> {
            response.setHeader(HttpHeaders.RETRY_AFTER, String.valueOf(retryAfterSeconds));
            writeJsonError(response, objectMapper, HttpStatus.TOO_MANY_REQUESTS,
                    "Too many authentication requests, please retry later", request.getRequestURI());
        };
    }

    private static void writeJsonError(
            HttpServletResponse response,
            ObjectMapper objectMapper,
            HttpStatus status,
            String message,
            String path) throws IOException {
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        GzipResponseLengthFilter.prepareJsonWrite(response);
        objectMapper.writeValue(response.getOutputStream(), new ErrorResponse(
                Instant.now(), status.value(), status.getReasonPhrase(), message, path));
    }
}
