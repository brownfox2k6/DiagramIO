package com.diagramio.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import com.diagramio.domain.FeatureFlags;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "diagramio.features.rate-limiting=false",
                "diagramio.security.rate-limit.auth-capacity=2",
                "diagramio.security.rate-limit.window-seconds=60"
        })
class AuthRateLimitDisabledE2eTest extends E2eTestBase {

    @Autowired
    private FeatureFlags featureFlags;

    @Test
    void disabledFlagAllowsRequestsBeyondCapacityWithout429() {
        assertThat(featureFlags.rateLimiting()).isFalse();
        Actor user = registerAndLogin();
        String clientIp = "203.0.113.51";

        for (int i = 0; i < 5; i++) {
            Res res = post(API + "/auth/login")
                    .header("X-Forwarded-For", clientIp)
                    .json(obj("email", user.email(), "password", PASSWORD))
                    .send();
            assertStatus(res, 200);
            assertThat(res.status()).isNotEqualTo(429);
        }
    }
}
