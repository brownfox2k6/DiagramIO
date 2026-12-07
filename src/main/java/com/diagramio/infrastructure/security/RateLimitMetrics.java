package com.diagramio.infrastructure.security;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

/** Ghi nhận metrics cho giới hạn tần suất (cho phép / từ chối 429 / lỗi Redis fail-open). */
public class RateLimitMetrics {

    private static final String REQUESTS_METRIC = "diagramio.ratelimit.requests";
    private static final String ERRORS_METRIC = "diagramio.ratelimit.errors";

    private final MeterRegistry meterRegistry;
    private final Counter errorCounter;

    public RateLimitMetrics(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
        this.errorCounter = Counter.builder(ERRORS_METRIC)
                .description("Total number of rate limiter backend errors resulting in fail-open")
                .register(meterRegistry);
    }

    public void recordAllowed(String endpoint) {
        requestCounter(endpoint, "allowed").increment();
    }

    public void recordRejected(String endpoint) {
        requestCounter(endpoint, "rejected").increment();
    }

    public void recordError() {
        errorCounter.increment();
    }

    private Counter requestCounter(String endpoint, String result) {
        return Counter.builder(REQUESTS_METRIC)
                .description("Total number of auth rate limit decisions")
                .tag("endpoint", endpoint)
                .tag("result", result)
                .register(meterRegistry);
    }
}
