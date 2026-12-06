package com.diagramio.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.diagramio.domain.FeatureFlags;
import com.diagramio.domain.access.Caller;
import com.diagramio.domain.access.ShareRole;
import com.diagramio.domain.cache.DiagramCache;
import com.diagramio.domain.cache.ShareTokenCache;
import com.diagramio.domain.diagram.DiagramData;
import com.diagramio.domain.diagram.DiagramRepository;
import com.diagramio.domain.diagram.DiagramService;
import com.diagramio.domain.diagram.DiagramType;
import com.diagramio.domain.exception.ForbiddenException;
import com.diagramio.domain.exception.NotFoundException;
import com.diagramio.domain.share.DiagramShareRepository;
import com.diagramio.domain.share.ShareService;
import com.diagramio.e2e.SqlStatementRecorder.CapturedCall;
import com.diagramio.infrastructure.cache.CacheMetrics;
import com.diagramio.infrastructure.cache.RedisShareTokenCache;
import com.diagramio.infrastructure.security.ShareTokenAuthenticationFilter;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.FilterChain;
import java.time.Duration;
import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "diagramio.features.share-token-cache=true",
                "spring.data.redis.timeout=150ms",
                "diagramio.cache.share-token-ttl-seconds=300"
        })
@Import(SqlStatementRecorder.Config.class)
class ShareTokenCacheE2eTest extends E2eTestBase {

    static final GenericContainer<?> redis = new GenericContainer<>("redis:7-alpine")
            .withExposedPorts(6379);

    static {
        redis.start();
    }

    @DynamicPropertySource
    static void redisProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.data.redis.host", redis::getHost);
        registry.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
    }

    @Autowired
    private SqlStatementRecorder sqlRecorder;

    @Autowired
    private MeterRegistry meterRegistry;

    @Autowired
    private StringRedisTemplate redisTemplate;

    @Autowired
    private DiagramShareRepository shareRepository;

    @Autowired
    private DiagramRepository diagramRepository;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private CacheMetrics cacheMetrics;

    @Autowired
    private FeatureFlags featureFlags;

    @Test
    void repeatedShareTokenRequestsResolveFromRedisWithZeroDiagramSharesSelects() {
        Actor owner = registerAndLogin();
        String id = createDiagramId(owner);
        JsonNode payload = dataWith("shared-hot");
        setData(owner, id, payload);
        String token = shareToken(owner, id, "view");

        double missesBefore = shareTokenCount("miss");
        double hitsBefore = shareTokenCount("hit");

        CapturedCall<Res> firstCall = sqlRecorder.capture(
                () -> get(API + "/diagrams/" + id).share(token).send());
        assertStatus(firstCall.result(), 200);
        assertThat(firstCall.result().json().path("data")).isEqualTo(payload);
        assertThat(diagramSharesSelectCount(firstCall)).isGreaterThanOrEqualTo(1);

        CapturedCall<Res> secondCall = sqlRecorder.capture(
                () -> get(API + "/diagrams/" + id).share(token).send());
        assertStatus(secondCall.result(), 200);
        assertThat(secondCall.result().json().path("data")).isEqualTo(payload);
        assertThat(diagramSharesSelectCount(secondCall)).isZero();

        assertThat(shareTokenCount("miss") - missesBefore).isGreaterThanOrEqualTo(1.0);
        assertThat(shareTokenCount("hit") - hitsBefore).isGreaterThanOrEqualTo(1.0);

        Set<String> allKeys = redisTemplate.keys("*");
        assertThat(allKeys).isNotNull();
        assertThat(allKeys).noneMatch(key -> key.contains(token));
        assertThat(allKeys).anyMatch(key -> key.startsWith("diagramio:share-token:"));

        Res metricsRes = get("/actuator/prometheus")
                .header("Accept", "text/plain; version=0.0.4; charset=utf-8")
                .send();
        assertStatus(metricsRes, 200);
        assertThat(Arrays.asList(metricsRes.body().split("\n")))
                .anyMatch(line -> line.startsWith("diagramio_cache_requests_total{")
                        && line.contains("cache=\"share_token\"")
                        && line.contains("result=\"hit\""));
    }

    @Test
    void revokeAndRoleDowngradeOnInstanceATakeEffectImmediatelyOnInstanceBSharingRedis() throws Exception {
        Actor owner = registerAndLogin();
        String diagramIdStr = createDiagramId(owner);
        UUID diagramId = UUID.fromString(diagramIdStr);
        UUID ownerUuid = UUID.fromString(owner.userId());
        JsonNode shareJson = createShare(owner, diagramIdStr, "edit");
        UUID shareId = UUID.fromString(shareJson.path("id").asText());
        String token = shareJson.path("shareToken").asText();

        ShareTokenCache cacheA = new RedisShareTokenCache(redisTemplate, objectMapper, cacheMetrics);
        ShareService shareServiceA = new ShareService(
                shareRepository, diagramRepository, featureFlags,
                DiagramCache.NO_OP, DiagramCache.DEFAULT_TTL, cacheA, Duration.ofMinutes(5));

        ShareTokenCache cacheB = new RedisShareTokenCache(redisTemplate, objectMapper, cacheMetrics);
        ShareService shareServiceB = new ShareService(
                shareRepository, diagramRepository, featureFlags,
                DiagramCache.NO_OP, DiagramCache.DEFAULT_TTL, cacheB, Duration.ofMinutes(5));
        ShareTokenAuthenticationFilter filterB = new ShareTokenAuthenticationFilter(shareServiceB);
        DiagramService diagramServiceB = new DiagramService(
                diagramRepository, featureFlags, DiagramCache.NO_OP, DiagramCache.DEFAULT_TTL, cacheB);

        // Warm shared Redis via Instance B filter with EDIT role
        Caller editCaller = authenticateViaFilter(filterB, token);
        assertThat(editCaller).isNotNull();
        assertThat(editCaller.shareRole()).isEqualTo(ShareRole.EDIT);
        diagramServiceB.updateDiagram(diagramId, "Edited via B", DiagramType.UML, DiagramData.EMPTY,
                false, editCaller, 1);

        // Downgrade EDIT -> VIEW on Instance A
        shareServiceA.updateShareRole(diagramId, shareId, ShareRole.VIEW, Caller.user(ownerUuid));

        // Instance B filter must immediately see VIEW and deny edits (403)
        Caller downgradedCaller = authenticateViaFilter(filterB, token);
        assertThat(downgradedCaller).isNotNull();
        assertThat(downgradedCaller.shareRole()).isEqualTo(ShareRole.VIEW);
        assertThatThrownBy(() -> diagramServiceB.updateDiagram(
                diagramId, "Should fail", DiagramType.UML, DiagramData.EMPTY, false, downgradedCaller, 2))
                .isInstanceOf(ForbiddenException.class);
        assertError(updateDiagram(Actor.shareOnly(token), diagramIdStr, "HTTP 403", "UML",
                2, dataWith("blocked"), null), 403);

        // Revoke share on Instance A
        shareServiceA.revokeShare(diagramId, shareId, Caller.user(ownerUuid));

        // Instance B must immediately reject token everywhere (null principal / 404 / 401)
        assertThat(authenticateViaFilter(filterB, token)).isNull();
        assertThatThrownBy(() -> shareServiceB.getDiagramByShareToken(token))
                .isInstanceOf(NotFoundException.class);
        assertError(get(API + "/shares/" + token).send(), 404);
        assertError(get(API + "/diagrams/" + diagramIdStr).share(token).send(), 401);
    }

    @Test
    void deleteDiagramEvictsAllCachedShareTokensImmediately() {
        Actor owner = registerAndLogin();
        String diagramId = createDiagramId(owner);
        String viewToken = shareToken(owner, diagramId, "view");
        String editToken = shareToken(owner, diagramId, "edit");

        assertStatus(get(API + "/diagrams/" + diagramId).share(viewToken).send(), 200);
        assertStatus(get(API + "/diagrams/" + diagramId).share(editToken).send(), 200);

        Set<String> indexBefore = redisTemplate.keys("diagramio:diagram-shares:" + diagramId);
        assertThat(indexBefore).isNotEmpty();

        assertStatus(delete(API + "/diagrams/" + diagramId).as(owner).send(), 204);

        assertError(get(API + "/shares/" + viewToken).send(), 404);
        assertError(get(API + "/shares/" + editToken).send(), 404);
        assertError(get(API + "/diagrams/" + diagramId).share(viewToken).send(), 404);
        assertError(get(API + "/diagrams/" + diagramId).share(editToken).send(), 404);
        assertThat(redisTemplate.keys("diagramio:diagram-shares:" + diagramId)).isEmpty();
    }

    @Test
    void randomInvalidTokensDoNotPopulateRedis() {
        Actor owner = registerAndLogin();
        String diagramId = createDiagramId(owner);
        Set<String> keysBefore = redisTemplate.keys("diagramio:share-token:*");

        for (int i = 0; i < 10; i++) {
            String fakeToken = "scan-" + UUID.randomUUID();
            assertError(get(API + "/diagrams/" + diagramId).share(fakeToken).send(), 401);
            assertError(get(API + "/shares/" + fakeToken).send(), 404);
        }

        Set<String> keysAfter = redisTemplate.keys("diagramio:share-token:*");
        assertThat(keysAfter).isEqualTo(keysBefore);
    }

    private static Caller authenticateViaFilter(ShareTokenAuthenticationFilter filter, String token)
            throws Exception {
        SecurityContextHolder.clearContext();
        try {
            MockHttpServletRequest request = new MockHttpServletRequest("GET", API + "/diagrams/any");
            request.addHeader(ShareTokenAuthenticationFilter.HEADER, token);
            MockHttpServletResponse response = new MockHttpServletResponse();
            FilterChain chain = (req, res) -> { };
            filter.doFilter(request, response, chain);
            Authentication auth = SecurityContextHolder.getContext().getAuthentication();
            return auth != null && auth.getPrincipal() instanceof Caller caller ? caller : null;
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private double shareTokenCount(String result) {
        Counter counter = meterRegistry.find("diagramio.cache.requests")
                .tags("cache", "share_token", "result", result)
                .counter();
        return counter != null ? counter.count() : 0.0;
    }

    private static long diagramSharesSelectCount(CapturedCall<Res> call) {
        return call.statements().stream()
                .map(sql -> sql.toLowerCase(Locale.ROOT))
                .filter(sql -> sql.contains("select ") && sql.contains(" from diagram_shares"))
                .count();
    }
}
