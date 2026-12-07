package com.diagramio.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import com.diagramio.domain.FeatureFlags;
import com.diagramio.domain.security.RateLimitDecision;
import com.diagramio.infrastructure.security.RateLimitMetrics;
import com.diagramio.infrastructure.security.RedisAuthRateLimiter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "diagramio.features.rate-limiting=true",
                "diagramio.security.rate-limit.auth-capacity=3",
                "diagramio.security.rate-limit.window-seconds=2",
                // Allow for Testcontainers scheduling delays when testing a healthy Redis connection.
                "spring.data.redis.connect-timeout=1s",
                "spring.data.redis.timeout=1s"
        })
class AuthRateLimitEnabledE2eTest extends E2eTestBase {

    static final GenericContainer<?> redis = new GenericContainer<>("redis:7-alpine")
            .withExposedPorts(6379);

    static {
        redis.start();
    }

    @DynamicPropertySource
    static void redisProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.data.redis.host", redis::getHost);
        registry.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
    }

    @Autowired
    private FeatureFlags featureFlags;

    @Autowired
    private StringRedisTemplate redisTemplate;

    @Autowired
    private MeterRegistry meterRegistry;

    @Test
    void exceedingLimitBlocksAuthEndpointsWith429AndRetryAfterAndRecoversAfterWindow() throws Exception {
        assertThat(featureFlags.rateLimiting()).isTrue();
        Actor user = registerAndLogin();

        // /auth/login: 3 requests allowed, 4th rejected with 429 + Retry-After + ErrorResponse
        String loginIp = "203.0.113.11";
        exhaustLoginLimitAndAssert429(user, loginIp);

        // /auth/register: 3 requests allowed, 4th rejected with 429
        String registerIp = "203.0.113.12";
        for (int i = 0; i < 3; i++) {
            String u = "rl" + uniq();
            Res attempt = post(API + "/auth/register")
                    .header("X-Forwarded-For", registerIp)
                    .json(obj("username", u, "email", u + "@e2e.test", "password", PASSWORD))
                    .send();
            assertStatus(attempt, 201);
        }
        Res blockedRegister = post(API + "/auth/register")
                .header("X-Forwarded-For", registerIp)
                .json(obj("username", "rl" + uniq(), "email", "blocked@e2e.test", "password", PASSWORD))
                .send();
        assertRateLimited429(blockedRegister, API + "/auth/register");

        // /auth/refresh-token: 3 requests allowed, 4th rejected with 429
        String refreshIp = "203.0.113.13";
        for (int i = 0; i < 3; i++) {
            Res attempt = post(API + "/auth/refresh-token")
                    .header("X-Forwarded-For", refreshIp)
                    .json(obj("refreshToken", "invalid-refresh-token"))
                    .send();
            assertStatus(attempt, 401);
        }
        Res blockedRefresh = post(API + "/auth/refresh-token")
                .header("X-Forwarded-For", refreshIp)
                .json(obj("refreshToken", user.refreshToken()))
                .send();
        assertRateLimited429(blockedRefresh, API + "/auth/refresh-token");

        // Wait past the 2-second window and verify /auth/login opens again
        Thread.sleep(2300L);
        Res recoveredLogin = post(API + "/auth/login")
                .header("X-Forwarded-For", loginIp)
                .json(obj("email", user.email(), "password", PASSWORD))
                .send();
        assertStatus(recoveredLogin, 200);

        Res prometheus = get("/actuator/prometheus")
                .header("Accept", "text/plain; version=0.0.4; charset=utf-8")
                .send();
        assertStatus(prometheus, 200);
        assertThat(prometheus.body()).contains("diagramio_ratelimit_requests_total");
        assertThat(meterRegistry.get("diagramio.ratelimit.errors").counter().count()).isZero();
    }

    @Test
    void blockedIpOnAuthDoesNotAffectDiagramHealthOrShareEndpoints() {
        Actor owner = registerAndLogin();
        String diagramId = createDiagramId(owner);
        String token = shareToken(owner, diagramId, "view");
        String blockedIp = "203.0.113.21";
        exhaustLoginLimitAndAssert429(owner, blockedIp);

        // Same client IP keeps full access to diagram, share, and health endpoints
        assertStatus(get(API + "/diagrams").as(owner).header("X-Forwarded-For", blockedIp).send(), 200);
        assertStatus(post(API + "/diagrams").as(owner).header("X-Forwarded-For", blockedIp)
                .json(obj("title", "While Auth Blocked", "diagramType", "UML")).send(), 201);
        assertStatus(get(API + "/shares/" + token).header("X-Forwarded-For", blockedIp).send(), 200);
        assertStatus(get(API + "/health").header("X-Forwarded-For", blockedIp).send(), 200);
    }

    @Test
    void differentForwardedClientIpsHaveIndependentCounters() {
        Actor user = registerAndLogin();
        String firstIp = "203.0.113.31";
        String secondIp = "203.0.113.32";
        exhaustLoginLimitAndAssert429(user, firstIp);

        Res otherClientLogin = post(API + "/auth/login")
                .header("X-Forwarded-For", secondIp)
                .json(obj("email", user.email(), "password", PASSWORD))
                .send();
        assertStatus(otherClientLogin, 200);
    }

    @Test
    void twoInstancesShareSingleRedisCounterAccurately() {
        RateLimitMetrics sharedMetrics = new RateLimitMetrics(new SimpleMeterRegistry());
        RedisAuthRateLimiter instance1 = new RedisAuthRateLimiter(
                redisTemplate, 3, Duration.ofSeconds(10), sharedMetrics);
        RedisAuthRateLimiter instance2 = new RedisAuthRateLimiter(
                redisTemplate, 3, Duration.ofSeconds(10), sharedMetrics);
        String clientIp = "198.51.100." + uniq();

        assertThat(instance1.check("login", clientIp)).isEqualTo(RateLimitDecision.allow());
        assertThat(instance1.check("login", clientIp)).isEqualTo(RateLimitDecision.allow());
        assertThat(instance2.check("login", clientIp)).isEqualTo(RateLimitDecision.allow());

        RateLimitDecision fourthFromInstance1 = instance1.check("login", clientIp);
        RateLimitDecision fifthFromInstance2 = instance2.check("login", clientIp);
        assertThat(fourthFromInstance1.allowed()).isFalse();
        assertThat(fourthFromInstance1.retryAfterSeconds()).isPositive();
        assertThat(fifthFromInstance2.allowed()).isFalse();
        assertThat(fifthFromInstance2.retryAfterSeconds()).isPositive();
    }

    private void exhaustLoginLimitAndAssert429(Actor user, String clientIp) {
        for (int i = 0; i < 3; i++) {
            Res attempt = post(API + "/auth/login")
                    .header("X-Forwarded-For", clientIp)
                    .json(obj("email", user.email(), "password", "WrongPassword1!"))
                    .send();
            assertStatus(attempt, 401);
        }
        Res blocked = post(API + "/auth/login")
                .header("X-Forwarded-For", clientIp)
                .json(obj("email", user.email(), "password", PASSWORD))
                .send();
        assertRateLimited429(blocked, API + "/auth/login");
    }

    private static void assertRateLimited429(Res response, String expectedPath) {
        assertError(response, 429);
        assertThat(response.json().path("error").asText()).isEqualTo("Too Many Requests");
        assertThat(response.json().path("path").asText()).isEqualTo(expectedPath);
        String retryAfter = response.header(HttpHeaders.RETRY_AFTER);
        assertThat(retryAfter).as("Retry-After header").isNotNull();
        assertThat(Long.parseLong(retryAfter)).isPositive();
    }
}
