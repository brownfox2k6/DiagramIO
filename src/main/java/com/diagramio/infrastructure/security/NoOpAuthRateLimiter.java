package com.diagramio.infrastructure.security;

import com.diagramio.domain.security.AuthRateLimiter;
import com.diagramio.domain.security.RateLimitDecision;

/** Bộ giới hạn no-op khi cờ FeatureFlags.rateLimiting() tắt (baseline C0). */
public class NoOpAuthRateLimiter implements AuthRateLimiter {

    @Override
    public RateLimitDecision check(String endpoint, String clientIp) {
        return RateLimitDecision.allow();
    }
}
