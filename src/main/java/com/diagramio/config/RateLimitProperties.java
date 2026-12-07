package com.diagramio.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Cấu hình ngưỡng và độ dài cửa sổ cho giới hạn tần suất các endpoint xác thực. */
@ConfigurationProperties(prefix = "diagramio.security.rate-limit")
public record RateLimitProperties(int authCapacity, int windowSeconds) {

    public static final int DEFAULT_AUTH_CAPACITY = 20;
    public static final int DEFAULT_WINDOW_SECONDS = 60;

    public int effectiveAuthCapacity() {
        return authCapacity > 0 ? authCapacity : DEFAULT_AUTH_CAPACITY;
    }

    public Duration window() {
        return Duration.ofSeconds(windowSeconds > 0 ? windowSeconds : DEFAULT_WINDOW_SECONDS);
    }
}
