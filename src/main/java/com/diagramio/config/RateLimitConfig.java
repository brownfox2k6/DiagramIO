package com.diagramio.config;

import com.diagramio.domain.FeatureFlags;
import com.diagramio.domain.security.AuthRateLimiter;
import com.diagramio.infrastructure.security.NoOpAuthRateLimiter;
import com.diagramio.infrastructure.security.RateLimitMetrics;
import com.diagramio.infrastructure.security.RedisAuthRateLimiter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;

/** Lắp ghép AuthRateLimiter (Redis phân tán hoặc No-op theo FeatureFlags.rateLimiting()). */
@Configuration
@EnableConfigurationProperties(RateLimitProperties.class)
public class RateLimitConfig {

    @Bean
    public RateLimitMetrics rateLimitMetrics(MeterRegistry meterRegistry) {
        return new RateLimitMetrics(meterRegistry);
    }

    @Bean
    public AuthRateLimiter authRateLimiter(
            FeatureFlags featureFlags,
            StringRedisTemplate redisTemplate,
            RateLimitProperties properties,
            RateLimitMetrics rateLimitMetrics) {
        if (featureFlags.rateLimiting()) {
            return new RedisAuthRateLimiter(
                    redisTemplate,
                    properties.effectiveAuthCapacity(),
                    properties.window(),
                    rateLimitMetrics);
        }
        return new NoOpAuthRateLimiter();
    }
}
