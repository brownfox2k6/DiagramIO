package com.diagramio.infrastructure.security;

import com.diagramio.domain.auth.PasswordHasher;
import com.diagramio.domain.exception.ServiceBusyException;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/** Giới hạn số thao tác BCrypt đang chạy trên mỗi replica. */
public final class BulkheadPasswordHasher implements PasswordHasher {
    private final PasswordHasher delegate;
    private final Semaphore permits;
    private final long maxWaitMs;
    private final Counter rejectedOperations;

    public BulkheadPasswordHasher(PasswordHasher delegate, int maxConcurrent, long maxWaitMs,
                                  MeterRegistry meterRegistry) {
        if (maxConcurrent < 1 || maxWaitMs < 0) {
            throw new IllegalArgumentException("BCRYPT_MAX_CONCURRENT must be positive and BCRYPT_MAX_WAIT_MS nonnegative");
        }
        this.delegate = delegate;
        this.permits = new Semaphore(maxConcurrent, true);
        this.maxWaitMs = maxWaitMs;
        this.rejectedOperations = Counter.builder("diagramio.bcrypt.shedded")
                .description("Number of BCrypt operations rejected before cryptographic work")
                .register(meterRegistry);
        Gauge.builder("diagramio.bcrypt.active", permits, semaphore -> maxConcurrent - semaphore.availablePermits())
                .description("Number of BCrypt operations currently holding a permit")
                .register(meterRegistry);
    }

    @Override
    public String hash(String rawPassword) {
        return withPermit(() -> delegate.hash(rawPassword));
    }

    @Override
    public boolean matches(String rawPassword, String passwordHash) {
        return withPermit(() -> delegate.matches(rawPassword, passwordHash));
    }

    private <T> T withPermit(Supplier<T> operation) {
        boolean acquired;
        try {
            acquired = permits.tryAcquire(maxWaitMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw reject();
        }
        if (!acquired) {
            throw reject();
        }
        try {
            return operation.get();
        } finally {
            permits.release();
        }
    }

    private ServiceBusyException reject() {
        rejectedOperations.increment();
        return new ServiceBusyException("Password processing is busy, please retry");
    }
}
