package com.diagramio.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.diagramio.domain.FeatureFlags;
import com.diagramio.domain.security.AuthRateLimiter;
import com.diagramio.infrastructure.security.NoOpAuthRateLimiter;
import com.diagramio.infrastructure.security.RateLimitMetrics;
import com.diagramio.infrastructure.security.RedisAuthRateLimiter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.data.redis.core.StringRedisTemplate;

class RateLimitConfigTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(RateLimitConfig.class)
            .withBean(SimpleMeterRegistry.class, SimpleMeterRegistry::new)
            .withBean(StringRedisTemplate.class, () -> mock(StringRedisTemplate.class))
            .withInitializer(new ConfigDataApplicationContextInitializer());

    @Test
    void defaults_useNoOpLimiterAndStandardWindowProperties() {
        contextRunner
                .withBean(FeatureFlags.class, FeatureFlags::allDisabled)
                .run(context -> {
                    RateLimitProperties props = context.getBean(RateLimitProperties.class);
                    assertThat(props.effectiveAuthCapacity()).isEqualTo(20);
                    assertThat(props.window()).isEqualTo(Duration.ofSeconds(60));
                    assertThat(context.getBean(AuthRateLimiter.class)).isInstanceOf(NoOpAuthRateLimiter.class);
                    assertThat(context.getBean(RateLimitMetrics.class)).isNotNull();
                });
    }

    @Test
    void whenRateLimitingFlagEnabled_wiresRedisAuthRateLimiterWithCustomProperties() {
        FeatureFlags enabled = new FeatureFlags(false, false, false, false, false, true, false, false);
        contextRunner
                .withBean(FeatureFlags.class, () -> enabled)
                .withPropertyValues(
                        "diagramio.security.rate-limit.auth-capacity=7",
                        "diagramio.security.rate-limit.window-seconds=15")
                .run(context -> {
                    RateLimitProperties props = context.getBean(RateLimitProperties.class);
                    assertThat(props.effectiveAuthCapacity()).isEqualTo(7);
                    assertThat(props.window()).isEqualTo(Duration.ofSeconds(15));
                    assertThat(context.getBean(AuthRateLimiter.class)).isInstanceOf(RedisAuthRateLimiter.class);
                });
    }

    @Test
    void nonPositivePropertiesFallBackToSafeDefaults() {
        RateLimitProperties zero = new RateLimitProperties(0, -5);
        assertThat(zero.effectiveAuthCapacity()).isEqualTo(RateLimitProperties.DEFAULT_AUTH_CAPACITY);
        assertThat(zero.window()).isEqualTo(Duration.ofSeconds(RateLimitProperties.DEFAULT_WINDOW_SECONDS));
    }
}
