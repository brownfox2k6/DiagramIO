package com.diagramio.infrastructure.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.diagramio.domain.auth.PasswordHasher;
import com.diagramio.domain.exception.ServiceBusyException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

class BulkheadPasswordHasherTest {
    private final PasswordHasher delegate = mock(PasswordHasher.class);
    private final SimpleMeterRegistry metrics = new SimpleMeterRegistry();
    private final PasswordHasher hasher = new BulkheadPasswordHasher(delegate, 1, 0, metrics);

    @Test
    void cryptoFailureDoesNotLeakThePermitOrCountAsLoadShedding() {
        when(delegate.hash("failed")).thenThrow(new IllegalStateException());
        when(delegate.matches("password", "hash")).thenReturn(true);

        assertThatThrownBy(() -> hasher.hash("failed")).isInstanceOf(IllegalStateException.class);
        assertThat(hasher.matches("password", "hash")).isTrue();
        assertThat(metrics.get("diagramio.bcrypt.active").gauge().value()).isZero();
        assertThat(metrics.get("diagramio.bcrypt.shedded").counter().count()).isZero();
    }

    @Test
    void interruptionRejectsWorkAndPreservesInterruptStatus() {
        Thread.currentThread().interrupt();
        try {
            assertThatThrownBy(() -> hasher.matches("password", "hash"))
                    .isInstanceOf(ServiceBusyException.class);
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }
        assertThat(metrics.get("diagramio.bcrypt.active").gauge().value()).isZero();
        assertThat(metrics.get("diagramio.bcrypt.shedded").counter().count()).isEqualTo(1);
    }
}
