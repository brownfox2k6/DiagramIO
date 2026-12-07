package com.diagramio.infrastructure.security;

import com.diagramio.domain.security.AuthRateLimiter;
import com.diagramio.domain.security.RateLimitDecision;
import java.time.Duration;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

/**
 * Giới hạn tần suất phân tán theo cửa sổ cố định (Fixed Window) nguyên tử trên Redis dùng chung.
 * Khi Redis lỗi hoặc hết thời gian chờ, tự động fail-open (cho đi qua) kèm log WARN và metric lỗi.
 */
public class RedisAuthRateLimiter implements AuthRateLimiter {

    private static final Logger log = LoggerFactory.getLogger(RedisAuthRateLimiter.class);
    private static final String KEY_PREFIX = "diagramio:ratelimit:auth:";
    private static final DefaultRedisScript<List> RATE_LIMIT_SCRIPT = createScript();

    private final StringRedisTemplate redisTemplate;
    private final int authCapacity;
    private final String windowMillisArg;
    private final RateLimitMetrics metrics;

    public RedisAuthRateLimiter(
            StringRedisTemplate redisTemplate,
            int authCapacity,
            Duration window,
            RateLimitMetrics metrics) {
        this.redisTemplate = redisTemplate;
        this.authCapacity = authCapacity;
        this.windowMillisArg = String.valueOf(Math.max(1000L, window.toMillis()));
        this.metrics = metrics;
    }

    @Override
    public RateLimitDecision check(String endpoint, String clientIp) {
        String key = KEY_PREFIX + endpoint + ":" + clientIp;
        try {
            List<?> result = redisTemplate.execute(RATE_LIMIT_SCRIPT, List.of(key), windowMillisArg);
            if (result == null || result.size() < 2
                    || !(result.get(0) instanceof Number currentNumber)
                    || !(result.get(1) instanceof Number ttlNumber)) {
                log.warn("Redis rate limit returned unexpected result for key [{}]: {}; failing open", key, result);
                metrics.recordError();
                return RateLimitDecision.allow();
            }
            long currentCount = currentNumber.longValue();
            long ttlMillis = ttlNumber.longValue();
            if (currentCount <= authCapacity) {
                metrics.recordAllowed(endpoint);
                return RateLimitDecision.allow();
            }
            long retryAfterSeconds = Math.max(1L, (ttlMillis + 999L) / 1000L);
            metrics.recordRejected(endpoint);
            return RateLimitDecision.reject(retryAfterSeconds);
        } catch (RuntimeException ex) {
            log.warn("Redis rate limit failed for key [{}] ({}: {}); failing open",
                    key, ex.getClass().getSimpleName(), ex.getMessage());
            metrics.recordError();
            return RateLimitDecision.allow();
        }
    }

    private static DefaultRedisScript<List> createScript() {
        DefaultRedisScript<List> script = new DefaultRedisScript<>();
        script.setResultType(List.class);
        script.setScriptText("""
                local current = redis.call('INCR', KEYS[1])
                if current == 1 then
                    redis.call('PEXPIRE', KEYS[1], ARGV[1])
                end
                local ttl = redis.call('PTTL', KEYS[1])
                if ttl < 0 then
                    redis.call('PEXPIRE', KEYS[1], ARGV[1])
                    ttl = tonumber(ARGV[1])
                end
                return {current, ttl}
                """);
        return script;
    }
}
