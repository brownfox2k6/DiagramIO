package com.diagramio.infrastructure.cache;

import com.diagramio.domain.FeatureFlags;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.RedisConnectionFactory;

/**
 * Readiness probe có điều kiện theo FeatureFlags: chỉ kiểm tra Redis khi có ít nhất
 * một cờ dùng Redis được bật; ở chế độ C0 luôn báo UP để app chạy độc lập với PostgreSQL.
 */
public class RedisReadinessHealthIndicator implements HealthIndicator {

    private final FeatureFlags featureFlags;
    private final RedisConnectionFactory connectionFactory;

    public RedisReadinessHealthIndicator(FeatureFlags featureFlags, RedisConnectionFactory connectionFactory) {
        this.featureFlags = featureFlags;
        this.connectionFactory = connectionFactory;
    }

    @Override
    public Health health() {
        if (!featureFlags.usesRedis()) {
            return Health.up().withDetail("mode", "disabled").build();
        }
        try (RedisConnection connection = connectionFactory.getConnection()) {
            String pong = connection.ping();
            if ("PONG".equalsIgnoreCase(pong)) {
                return Health.up().build();
            }
            return Health.down().withDetail("ping", String.valueOf(pong)).build();
        } catch (Exception ex) {
            return Health.down(ex).build();
        }
    }
}
