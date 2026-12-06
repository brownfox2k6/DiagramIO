package com.diagramio.infrastructure.cache;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.diagramio.domain.access.ShareRole;
import com.diagramio.domain.share.DiagramShare;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.HexFormat;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.core.SetOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class RedisShareTokenCacheTest {

    private static ObjectMapper objectMapper() {
        ObjectMapper mapper = new ObjectMapper();
        mapper.registerModule(new JavaTimeModule());
        return mapper;
    }

    private static String sha256(String token) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
        return HexFormat.of().formatHex(digest);
    }

    @Test
    @SuppressWarnings("unchecked")
    void putAndGetHashShareTokenWithSha256AndTrackDiagramIndexSet() throws Exception {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        SetOperations<String, String> setOps = mock(SetOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        when(redisTemplate.opsForSet()).thenReturn(setOps);

        SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
        RedisShareTokenCache cache = new RedisShareTokenCache(
                redisTemplate, objectMapper(), new CacheMetrics(meterRegistry));

        UUID shareId = UUID.randomUUID();
        UUID diagramId = UUID.randomUUID();
        String rawToken = "secret-raw-token-abc";
        String expectedHash = sha256(rawToken);
        String expectedKey = "diagramio:share-token:" + expectedHash;
        String expectedIndexKey = "diagramio:diagram-shares:" + diagramId;
        Instant createdAt = Instant.parse("2026-12-06T01:00:00Z");
        DiagramShare share = new DiagramShare(shareId, diagramId, rawToken, ShareRole.EDIT, createdAt);

        Duration ttl = Duration.ofMinutes(5);
        cache.put(share, ttl);

        ArgumentCaptor<String> keyCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> jsonCaptor = ArgumentCaptor.forClass(String.class);
        verify(valueOps).set(keyCaptor.capture(), jsonCaptor.capture(), eq(ttl));
        assertThat(keyCaptor.getValue()).isEqualTo(expectedKey);
        assertThat(keyCaptor.getValue()).doesNotContain(rawToken);
        verify(setOps).add(expectedIndexKey, expectedHash);
        verify(redisTemplate).expire(expectedIndexKey, ttl.plusMinutes(1));

        when(valueOps.get(expectedKey)).thenReturn(jsonCaptor.getValue());
        Optional<DiagramShare> loaded = cache.get(rawToken);
        assertThat(loaded).hasValueSatisfying(s -> {
            assertThat(s.getId()).isEqualTo(shareId);
            assertThat(s.getDiagramId()).isEqualTo(diagramId);
            assertThat(s.getShareToken()).isEqualTo(rawToken);
            assertThat(s.getRole()).isEqualTo(ShareRole.EDIT);
            assertThat(s.getCreatedAt()).isEqualTo(createdAt);
        });
    }

    @Test
    void evictHashesShareTokenBeforeDeleting() throws Exception {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        String rawToken = "raw-token-to-evict";
        String expectedKey = "diagramio:share-token:" + sha256(rawToken);
        when(redisTemplate.delete(expectedKey)).thenReturn(Boolean.TRUE);

        RedisShareTokenCache cache = new RedisShareTokenCache(
                redisTemplate, objectMapper(), new CacheMetrics(new SimpleMeterRegistry()));

        cache.evict(rawToken);

        ArgumentCaptor<String> keyCaptor = ArgumentCaptor.forClass(String.class);
        verify(redisTemplate).delete(keyCaptor.capture());
        assertThat(keyCaptor.getValue()).isEqualTo(expectedKey);
        assertThat(keyCaptor.getValue()).doesNotContain(rawToken);
    }

    @Test
    @SuppressWarnings("unchecked")
    void evictByDiagramIdDeletesAllTrackedTokenKeysAndIndexSet() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        SetOperations<String, String> setOps = mock(SetOperations.class);
        when(redisTemplate.opsForSet()).thenReturn(setOps);

        UUID diagramId = UUID.randomUUID();
        String indexKey = "diagramio:diagram-shares:" + diagramId;
        when(setOps.members(indexKey)).thenReturn(Set.of("hash1", "hash2"));
        when(redisTemplate.delete(anyCollection())).thenReturn(3L);

        SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
        RedisShareTokenCache cache = new RedisShareTokenCache(
                redisTemplate, objectMapper(), new CacheMetrics(meterRegistry));

        cache.evictByDiagramId(diagramId);

        ArgumentCaptor<Collection<String>> keysCaptor = ArgumentCaptor.forClass(Collection.class);
        verify(redisTemplate).delete(keysCaptor.capture());
        assertThat(keysCaptor.getValue()).containsExactlyInAnyOrder(
                indexKey,
                "diagramio:share-token:hash1",
                "diagramio:share-token:hash2");
        assertThat(meterRegistry.get("diagramio.cache.evictions").tag("cache", "share_token").counter().count())
                .isEqualTo(1.0);
    }

    @Test
    @SuppressWarnings("unchecked")
    void evictByDiagramIdDefersUntilAfterCommitAndSkipsOnRollback() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        SetOperations<String, String> setOps = mock(SetOperations.class);
        when(redisTemplate.opsForSet()).thenReturn(setOps);
        when(redisTemplate.delete(anyCollection())).thenReturn(1L);

        UUID diagramIdCommit = UUID.randomUUID();
        UUID diagramIdRollback = UUID.randomUUID();
        when(setOps.members("diagramio:diagram-shares:" + diagramIdCommit)).thenReturn(Set.of("h1"));
        when(setOps.members("diagramio:diagram-shares:" + diagramIdRollback)).thenReturn(Set.of("h2"));

        RedisShareTokenCache cache = new RedisShareTokenCache(
                redisTemplate, objectMapper(), new CacheMetrics(new SimpleMeterRegistry()));

        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            cache.evictByDiagramId(diagramIdCommit);
            verify(redisTemplate, never()).delete(anyCollection());

            for (TransactionSynchronization sync : TransactionSynchronizationManager.getSynchronizations()) {
                sync.afterCommit();
            }
            verify(redisTemplate).delete(anyCollection());

            cache.evictByDiagramId(diagramIdRollback);
            for (TransactionSynchronization sync : TransactionSynchronizationManager.getSynchronizations()) {
                sync.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK);
            }
            verify(setOps, never()).members("diagramio:diagram-shares:" + diagramIdRollback);
        } finally {
            TransactionSynchronizationManager.clear();
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void evictByDiagramIdAndIndexFailuresDegradeGracefullyWithoutThrowing() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        SetOperations<String, String> setOps = mock(SetOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        when(redisTemplate.opsForSet()).thenReturn(setOps);

        UUID diagramId = UUID.randomUUID();
        when(setOps.add(anyString(), anyString())).thenThrow(new RuntimeException("redis down"));
        when(setOps.members(anyString())).thenThrow(new RuntimeException("redis down"));

        SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
        RedisShareTokenCache cache = new RedisShareTokenCache(
                redisTemplate, objectMapper(), new CacheMetrics(meterRegistry));
        DiagramShare share = new DiagramShare(UUID.randomUUID(), diagramId, "tok-1", ShareRole.VIEW, Instant.now());

        assertThatCode(() -> cache.put(share, Duration.ofMinutes(5))).doesNotThrowAnyException();
        assertThatCode(() -> cache.evictByDiagramId(diagramId)).doesNotThrowAnyException();

        double errorCount = meterRegistry.get("diagramio.cache.requests")
                .tag("cache", "share_token")
                .tag("result", "error")
                .counter()
                .count();
        assertThat(errorCount).isEqualTo(2.0);
    }
}
