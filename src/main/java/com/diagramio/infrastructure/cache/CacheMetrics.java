package com.diagramio.infrastructure.cache;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

/** Ghi nhận metrics hit/miss/error/eviction cho các cache của DiagramIO qua Micrometer. */
public class CacheMetrics {

    private static final String REQUESTS_METRIC = "diagramio.cache.requests";
    private static final String EVICTIONS_METRIC = "diagramio.cache.evictions";

    private final MeterRegistry meterRegistry;

    public CacheMetrics(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
    }

    public void recordHit(String cache) {
        requestCounter(cache, "hit").increment();
    }

    public void recordMiss(String cache) {
        requestCounter(cache, "miss").increment();
    }

    public void recordError(String cache) {
        requestCounter(cache, "error").increment();
    }

    public void recordEviction(String cache) {
        Counter.builder(EVICTIONS_METRIC)
                .description("Total number of explicit cache evictions")
                .tag("cache", cache)
                .register(meterRegistry)
                .increment();
    }

    private Counter requestCounter(String cache, String result) {
        return Counter.builder(REQUESTS_METRIC)
                .description("Total number of cache lookup/operation results")
                .tag("cache", cache)
                .tag("result", result)
                .register(meterRegistry);
    }
}
