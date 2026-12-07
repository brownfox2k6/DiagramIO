package com.diagramio.infrastructure.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.diagramio.domain.security.AuthRateLimiter;
import com.diagramio.domain.security.RateLimitDecision;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class AuthRateLimitFilterTest {

    private final AuthRateLimiter rateLimiter = mock(AuthRateLimiter.class);
    private final RateLimitRejectionHandler rejectionHandler = mock(RateLimitRejectionHandler.class);
    private final AuthRateLimitFilter filter = new AuthRateLimitFilter(rateLimiter, rejectionHandler);

    @Test
    void checksThreePublicAuthPostEndpointsAndPassesThroughWhenAllowed() throws Exception {
        when(rateLimiter.check(any(), any())).thenReturn(RateLimitDecision.allow());

        for (String[] pair : new String[][]{
                {"/api/v1/auth/login", "login"},
                {"/api/v1/auth/register", "register"},
                {"/api/v1/auth/refresh-token", "refresh-token"}
        }) {
            MockHttpServletRequest req = new MockHttpServletRequest("POST", pair[0]);
            req.setRemoteAddr(" 203.0.113.10 ");
            MockHttpServletResponse res = new MockHttpServletResponse();
            FilterChain chain = mock(FilterChain.class);

            filter.doFilter(req, res, chain);

            verify(rateLimiter).check(pair[1], "203.0.113.10");
            verify(chain).doFilter(req, res);
        }
        verifyNoInteractions(rejectionHandler);
    }

    @Test
    void rejectsEarlyWithoutInvokingChainWhenRateLimited() throws Exception {
        when(rateLimiter.check("login", "198.51.100.7")).thenReturn(RateLimitDecision.reject(42));
        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/api/v1/auth/login");
        req.setRemoteAddr("198.51.100.7");
        MockHttpServletResponse res = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        filter.doFilter(req, res, chain);

        verify(rejectionHandler).onRejected(req, res, 42L);
        verify(chain, never()).doFilter(any(), any());
    }

    @Test
    void bypassesNonAuthPathsAndNonPostMethods() throws Exception {
        for (String[] pair : new String[][]{
                {"POST", "/api/v1/auth/logout"},
                {"GET", "/api/v1/auth/login"},
                {"OPTIONS", "/api/v1/auth/login"},
                {"GET", "/api/v1/diagrams"},
                {"POST", "/api/v1/diagrams"},
                {"GET", "/api/v1/shares/abc"},
                {"GET", "/api/v1/health"}
        }) {
            MockHttpServletRequest req = new MockHttpServletRequest(pair[0], pair[1]);
            MockHttpServletResponse res = new MockHttpServletResponse();
            FilterChain chain = mock(FilterChain.class);

            filter.doFilter(req, res, chain);

            verify(chain).doFilter(req, res);
        }
        verifyNoInteractions(rateLimiter);
        verifyNoInteractions(rejectionHandler);
    }

    @Test
    void stripsContextPathAndNormalizesBlankRemoteAddr() throws Exception {
        when(rateLimiter.check("register", "unknown")).thenReturn(RateLimitDecision.allow());
        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/app/api/v1/auth/register");
        req.setContextPath("/app");
        req.setRemoteAddr("   ");
        MockHttpServletResponse res = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        filter.doFilter(req, res, chain);

        verify(rateLimiter).check("register", "unknown");
        verify(chain).doFilter(req, res);
        assertThat(res.getStatus()).isEqualTo(200);
        verify(rejectionHandler, never()).onRejected(any(), any(), anyLong());
    }
}
