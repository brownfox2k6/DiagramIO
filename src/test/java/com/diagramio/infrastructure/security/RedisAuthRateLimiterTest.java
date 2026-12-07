package com.diagramio.infrastructure.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.diagramio.domain.security.RateLimitDecision;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

class RedisAuthRateLimiterTest {

    @Test
    void allowsWithinCapacityAndRejectsWithRoundedRetryAfterWhenExceeded() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        RateLimitMetrics metrics = new RateLimitMetrics(registry);
        RedisAuthRateLimiter limiter = new RedisAuthRateLimiter(redisTemplate, 3, Duration.ofSeconds(60), metrics);

        when(redisTemplate.execute(any(RedisScript.class), eq(List.of("diagramio:ratelimit:auth:login:1.2.3.4")), eq("60000")))
                .thenReturn(List.of(1L, 60000L))
                .thenReturn(List.of(3L, 55000L))
                .thenReturn(List.of(4L, 1201L))
                .thenReturn(List.of(5L, 50L));

        assertThat(limiter.check("login", "1.2.3.4")).isEqualTo(RateLimitDecision.allow());
        assertThat(limiter.check("login", "1.2.3.4")).isEqualTo(RateLimitDecision.allow());

        RateLimitDecision thirdOver = limiter.check("login", "1.2.3.4");
        assertThat(thirdOver.allowed()).isFalse();
        assertThat(thirdOver.retryAfterSeconds()).isEqualTo(2L);

        RateLimitDecision nearEnd = limiter.check("login", "1.2.3.4");
        assertThat(nearEnd.allowed()).isFalse();
        assertThat(nearEnd.retryAfterSeconds()).isEqualTo(1L);

        assertThat(registry.get("diagramio.ratelimit.requests").tag("endpoint", "login").tag("result", "allowed")
                .counter().count()).isEqualTo(2.0);
        assertThat(registry.get("diagramio.ratelimit.requests").tag("endpoint", "login").tag("result", "rejected")
                .counter().count()).isEqualTo(2.0);
        assertThat(registry.get("diagramio.ratelimit.errors").counter().count()).isZero();
    }

    @Test
    void failsOpenAndIncrementsErrorMetricOnRedisFailureOrNullResult() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        RateLimitMetrics metrics = new RateLimitMetrics(registry);
        RedisAuthRateLimiter limiter = new RedisAuthRateLimiter(redisTemplate, 5, Duration.ofSeconds(30), metrics);

        when(redisTemplate.execute(any(RedisScript.class), anyList(), any()))
                .thenThrow(new RedisConnectionFailureException("connection refused"))
                .thenReturn(null);

        assertThat(limiter.check("register", "10.0.0.1")).isEqualTo(RateLimitDecision.allow());
        assertThat(limiter.check("refresh-token", "10.0.0.1")).isEqualTo(RateLimitDecision.allow());
        assertThat(registry.get("diagramio.ratelimit.errors").counter().count()).isEqualTo(2.0);
    }
}
