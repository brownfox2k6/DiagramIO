package com.diagramio.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import com.diagramio.domain.FeatureFlags;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "diagramio.features.rate-limiting=true",
                "diagramio.security.rate-limit.auth-capacity=2",
                "diagramio.security.rate-limit.window-seconds=60",
                "spring.data.redis.host=127.0.0.1",
                "spring.data.redis.port=1",
                "spring.data.redis.timeout=150ms"
        })
class AuthRateLimitRedisUnavailableE2eTest extends E2eTestBase {

    @Autowired
    private FeatureFlags featureFlags;

    @Autowired
    private MeterRegistry meterRegistry;

    @Test
    void authEndpointsFailOpenWithout500AndRecordErrorMetricWhenRedisIsUnavailable() {
        assertThat(featureFlags.rateLimiting()).isTrue();
        double errorsBefore = errorCount();
        String clientIp = "203.0.113.61";
        String u = "failopen" + uniq();
        String email = u + "@e2e.test";

        Res registered = post(API + "/auth/register")
                .header("X-Forwarded-For", clientIp)
                .json(obj("username", u, "email", email, "password", PASSWORD))
                .send();
        assertStatus(registered, 201);

        Res loggedIn = post(API + "/auth/login")
                .header("X-Forwarded-For", clientIp)
                .json(obj("email", email, "password", PASSWORD))
                .send();
        assertStatus(loggedIn, 200);

        Res refreshed = post(API + "/auth/refresh-token")
                .header("X-Forwarded-For", clientIp)
                .json(obj("refreshToken", loggedIn.json().path("refreshToken").asText()))
                .send();
        assertStatus(refreshed, 200);

        assertThat(errorCount()).isGreaterThanOrEqualTo(errorsBefore + 3.0);

        Res metrics = get("/actuator/prometheus")
                .header("Accept", "text/plain; version=0.0.4; charset=utf-8")
                .send();
        assertStatus(metrics, 200);
        assertThat(metrics.body()).contains("diagramio_ratelimit_errors_total");

        assertStatus(get("/actuator/health/readiness").send(), 503);
        assertStatus(get("/actuator/health/liveness").send(), 200);
    }

    private double errorCount() {
        return meterRegistry.get("diagramio.ratelimit.errors").counter().count();
    }
}
