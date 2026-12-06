package com.diagramio.infrastructure.cache;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class RedisJsonCacheSupportTest {

    @Test
    void evictFailureDoesNotLogRawKeyAndRecordsErrorMetric() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        when(redisTemplate.delete("diagramio:share:secret-bearer-token-123"))
                .thenThrow(new RuntimeException("connection reset"));
        SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
        RedisJsonCacheSupport support = new RedisJsonCacheSupport(
                "share_token", "diagramio:share:", redisTemplate, new ObjectMapper(), new CacheMetrics(meterRegistry));

        Logger logger = (Logger) LoggerFactory.getLogger(RedisJsonCacheSupport.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            assertThatCode(() -> support.evict("secret-bearer-token-123")).doesNotThrowAnyException();

            double errorCount = meterRegistry.get("diagramio.cache.requests")
                    .tag("cache", "share_token")
                    .tag("result", "error")
                    .counter()
                    .count();
            assertThat(errorCount).isEqualTo(1.0);
            assertThat(appender.list).isNotEmpty();
            assertThat(appender.list)
                    .extracting(ILoggingEvent::getFormattedMessage)
                    .noneMatch(msg -> msg.contains("secret-bearer-token-123"));
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    @Test
    void evictInsideActiveTransactionDefersUntilAfterCommitAndSkipsOnRollback() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        when(redisTemplate.delete("diagramio:diagram:id-1")).thenReturn(Boolean.TRUE);
        SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
        RedisJsonCacheSupport support = new RedisJsonCacheSupport(
                "diagram", "diagramio:diagram:", redisTemplate, new ObjectMapper(), new CacheMetrics(meterRegistry));

        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            support.evict("id-1");
            verify(redisTemplate, never()).delete(anyString());

            for (TransactionSynchronization sync : TransactionSynchronizationManager.getSynchronizations()) {
                sync.afterCommit();
            }
            verify(redisTemplate).delete("diagramio:diagram:id-1");

            support.evict("id-2");
            for (TransactionSynchronization sync : TransactionSynchronizationManager.getSynchronizations()) {
                sync.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK);
            }
            verify(redisTemplate, never()).delete("diagramio:diagram:id-2");
        } finally {
            TransactionSynchronizationManager.clear();
        }
    }

    @Test
    void evictWhenTransactionActiveWithoutSynchronizationDoesNotThrowAndEvictsImmediately() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        when(redisTemplate.delete("diagramio:diagram:id-3")).thenReturn(Boolean.TRUE);
        SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
        RedisJsonCacheSupport support = new RedisJsonCacheSupport(
                "diagram", "diagramio:diagram:", redisTemplate, new ObjectMapper(), new CacheMetrics(meterRegistry));

        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            assertThatCode(() -> support.evict("id-3")).doesNotThrowAnyException();
            verify(redisTemplate).delete("diagramio:diagram:id-3");
        } finally {
            TransactionSynchronizationManager.clear();
        }
    }
}
