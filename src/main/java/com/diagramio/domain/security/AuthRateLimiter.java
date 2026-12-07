package com.diagramio.domain.security;

/**
 * Cổng kiểm tra giới hạn tần suất cho các endpoint xác thực công khai.
 * Triển khai Redis (phân tán) hoặc No-op được lắp ở tầng cấu hình theo FeatureFlags.rateLimiting().
 */
public interface AuthRateLimiter {

    /** Kiểm tra xem clientIp có được phép gọi endpoint auth ở cửa sổ hiện tại không. */
    RateLimitDecision check(String endpoint, String clientIp);
}
