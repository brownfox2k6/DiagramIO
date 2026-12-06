package com.diagramio.config;

import com.diagramio.domain.FeatureFlags;
import com.diagramio.domain.cache.DiagramCache;
import com.diagramio.domain.cache.ShareTokenCache;
import com.diagramio.infrastructure.cache.CacheMetrics;
import com.diagramio.infrastructure.cache.NoOpDiagramCache;
import com.diagramio.infrastructure.cache.NoOpShareTokenCache;
import com.diagramio.infrastructure.cache.RedisDiagramCache;
import com.diagramio.infrastructure.cache.RedisReadinessHealthIndicator;
import com.diagramio.infrastructure.cache.RedisShareTokenCache;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

/** Lắp ghép các cổng Cache (Redis hoặc No-op theo FeatureFlags) và readiness probe có điều kiện. */
@Configuration
@EnableConfigurationProperties(CacheProperties.class)
public class CacheConfig {

    @Bean
    public CacheMetrics cacheMetrics(MeterRegistry meterRegistry) {
        return new CacheMetrics(meterRegistry);
    }

    @Bean
    public DiagramCache diagramCache(
            FeatureFlags featureFlags,
            StringRedisTemplate redisTemplate,
            ObjectMapper objectMapper,
            CacheMetrics cacheMetrics) {
        if (featureFlags.readCache()) {
            return new RedisDiagramCache(redisTemplate, objectMapper, cacheMetrics);
        }
        return new NoOpDiagramCache();
    }

    @Bean
    public ShareTokenCache shareTokenCache(
            FeatureFlags featureFlags,
            StringRedisTemplate redisTemplate,
            ObjectMapper objectMapper,
            CacheMetrics cacheMetrics) {
        if (featureFlags.shareTokenCache()) {
            return new RedisShareTokenCache(redisTemplate, objectMapper, cacheMetrics);
        }
        return new NoOpShareTokenCache();
    }

    @Bean("redisReadiness")
    public HealthIndicator redisReadiness(FeatureFlags featureFlags, RedisConnectionFactory connectionFactory) {
        return new RedisReadinessHealthIndicator(featureFlags, connectionFactory);
    }
}
