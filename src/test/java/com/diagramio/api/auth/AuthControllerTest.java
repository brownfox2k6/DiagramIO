package com.diagramio.api.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.diagramio.config.SecurityConfig;
import com.diagramio.domain.access.Caller;
import com.diagramio.domain.access.ShareRole;
import com.diagramio.domain.auth.AuthService;
import com.diagramio.domain.auth.AuthTokens;
import com.diagramio.domain.exception.ConflictException;
import com.diagramio.domain.exception.UnauthorizedException;
import com.diagramio.domain.security.AuthRateLimiter;
import com.diagramio.domain.security.RateLimitDecision;
import com.diagramio.domain.user.User;
import com.diagramio.domain.share.ShareService;
import com.diagramio.infrastructure.security.JwtTokenProvider;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

@WebMvcTest(AuthController.class)
@Import(SecurityConfig.class)
class AuthControllerTest {

    private static final UUID USER_ID = UUID.randomUUID();
    private static final User USER = new User(USER_ID, "minh", "minh@gmail.com", "$2a$10$hash",
            Instant.parse("2026-10-26T10:00:00Z"));

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @MockitoBean
    private AuthService authService;

    @MockitoBean
    private JwtTokenProvider jwtTokenProvider; // SecurityConfig cần; mặc định coi mọi token là không hợp lệ

    @MockitoBean
    private ShareService shareService; // filter X-Share-Token cần; mặc định coi mọi token là không hợp lệ

    @MockitoBean
    private AuthRateLimiter authRateLimiter;

    @BeforeEach
    void allowAuthRateLimitByDefault() {
        when(authRateLimiter.check(any(), any())).thenReturn(RateLimitDecision.allow());
    }

    // ---- register ----

    @Test
    void registerReturns201WithoutPasswordHash() throws Exception {
        when(authService.register("minh", "minh@gmail.com", "secret123")).thenReturn(USER);

        mockMvc.perform(json(post("/api/v1/auth/register"),
                        "{\"username\":\"minh\",\"email\":\"minh@gmail.com\",\"password\":\"secret123\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(USER_ID.toString()))
                .andExpect(jsonPath("$.username").value("minh"))
                .andExpect(jsonPath("$.email").value("minh@gmail.com"))
                .andExpect(jsonPath("$.createdAt").value("2026-10-26T10:00:00Z"))
                .andExpect(jsonPath("$.passwordHash").doesNotExist())
                .andExpect(jsonPath("$.password").doesNotExist());
    }

    @Test
    void registerRejectsInvalidEmail() throws Exception {
        mockMvc.perform(json(post("/api/v1/auth/register"),
                        "{\"username\":\"minh\",\"email\":\"not-an-email\",\"password\":\"secret123\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400));
        verify(authService, never()).register(any(), any(), any());
    }

    @Test
    void registerRejectsShortPassword() throws Exception {
        mockMvc.perform(json(post("/api/v1/auth/register"),
                        "{\"username\":\"minh\",\"email\":\"minh@gmail.com\",\"password\":\"short\"}"))
                .andExpect(status().isBadRequest());
        verify(authService, never()).register(any(), any(), any());
    }

    @Test
    void registerKeepsMinimumOfEightUtf16Units() throws Exception {
        String path = "/api/v1/auth/register";
        // Each emoji occupies two UTF-16 units. These values have seven and eight units.
        String tooShort = "\uD83D\uDE00".repeat(3) + "a";
        String minimum = "\uD83D\uDE00".repeat(4);
        assertThat(tooShort.length()).isEqualTo(7);
        assertThat(minimum.length()).isEqualTo(8);

        mockMvc.perform(authRequest(path, authBody(path).put("password", tooShort)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(containsString("password: ")));
        verifyNoInteractions(authService);

        when(authService.register(USER.username(), USER.email(), minimum)).thenReturn(USER);
        mockMvc.perform(authRequest(path, authBody(path).put("password", minimum)))
                .andExpect(status().isCreated());
        verify(authService).register(USER.username(), USER.email(), minimum);
    }

    @ParameterizedTest(name = "{0}, {1}")
    @MethodSource("absentOrBlankPasswords")
    void registerAndLoginRejectAbsentOrBlankPassword(String path, String scenario, String jsonValue) throws Exception {
        ObjectNode body = authBody(path);
        if (jsonValue != null) {
            body.set("password", objectMapper.readTree(jsonValue));
        }

        mockMvc.perform(authRequest(path, body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(containsString("password: must not be blank")));
        verifyNoInteractions(authService);
    }

    @ParameterizedTest(name = "{0}, {2} UTF-8 bytes ({index})")
    @MethodSource("oversizedPasswords")
    void registerAndLoginRejectOversizedPasswordBeforeService(String path, String password, int byteLength)
            throws Exception {
        assertThat(password.getBytes(StandardCharsets.UTF_8)).hasSize(byteLength);

        ResultActions response = mockMvc.perform(authRequest(path, authBody(path).put("password", password)));

        response.andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.error").value("Bad Request"))
                .andExpect(jsonPath("$.path").value(path))
                .andExpect(jsonPath("$.message").value("password: must be at most 72 UTF-8 bytes"))
                .andExpect(result -> {
                    var error = objectMapper.readTree(result.getResponse().getContentAsByteArray());
                    assertThat(error.size()).isEqualTo(5);
                    Instant.parse(error.path("timestamp").asText());
                });
        verifyNoInteractions(authService);
    }

    @Test
    void registerRejectsMissingFields() throws Exception {
        mockMvc.perform(json(post("/api/v1/auth/register"), "{}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void registerRejectsMalformedJson() throws Exception {
        mockMvc.perform(json(post("/api/v1/auth/register"), "{not json"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void registerDuplicateReturns409() throws Exception {
        when(authService.register(any(), any(), any())).thenThrow(new ConflictException("Email is already registered"));

        mockMvc.perform(json(post("/api/v1/auth/register"),
                        "{\"username\":\"uet\",\"email\":\"uet@gmail.com\",\"password\":\"secret123\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("Email is already registered"));
    }

    // ---- login ----

    @Test
    void loginReturnsTokens() throws Exception {
        when(authService.login("uet@gmail.com", "uet123456")).thenReturn(new AuthTokens("access", "refresh"));

        mockMvc.perform(json(post("/api/v1/auth/login"), "{\"email\":\"uet@gmail.com\",\"password\":\"uet123456\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").value("access"))
                .andExpect(jsonPath("$.refreshToken").value("refresh"))
                .andExpect(jsonPath("$.tokenType").value("Bearer"));
    }

    @Test
    void loginWithWrongCredentialsReturns401() throws Exception {
        when(authService.login(any(), any())).thenThrow(new UnauthorizedException("Invalid email or password"));

        mockMvc.perform(json(post("/api/v1/auth/login"), "{\"email\":\"uet@gmail.com\",\"password\":\"wrong\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value("Invalid email or password"));
        verify(authService).login("uet@gmail.com", "wrong");
    }

    @Test
    void loginRejectsBlankPassword() throws Exception {
        mockMvc.perform(json(post("/api/v1/auth/login"), "{\"email\":\"uet@gmail.com\",\"password\":\"\"}"))
                .andExpect(status().isBadRequest());
    }

    // ---- refresh-token ----

    @Test
    void refreshTokenReturnsNewTokens() throws Exception {
        when(authService.refresh("old")).thenReturn(new AuthTokens("access2", "refresh2"));

        mockMvc.perform(json(post("/api/v1/auth/refresh-token"), "{\"refreshToken\":\"old\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").value("access2"))
                .andExpect(jsonPath("$.refreshToken").value("refresh2"));
    }

    @Test
    void refreshTokenWithInvalidTokenReturns401() throws Exception {
        when(authService.refresh(any())).thenThrow(new UnauthorizedException("Invalid or expired refresh token"));

        mockMvc.perform(json(post("/api/v1/auth/refresh-token"), "{\"refreshToken\":\"bad\"}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void refreshTokenRejectsBlankToken() throws Exception {
        mockMvc.perform(json(post("/api/v1/auth/refresh-token"), "{\"refreshToken\":\" \"}"))
                .andExpect(status().isBadRequest());
    }

    // ---- logout ----

    @Test
    void logoutRevokesTokenOfCurrentUser() throws Exception {
        mockMvc.perform(json(post("/api/v1/auth/logout"), "{\"refreshToken\":\"rt\"}").with(loggedIn()))
                .andExpect(status().isNoContent());

        verify(authService).logout(USER_ID, "rt");
    }

    @Test
    void logoutRequiresAuthentication() throws Exception {
        mockMvc.perform(json(post("/api/v1/auth/logout"), "{\"refreshToken\":\"rt\"}"))
                .andExpect(status().isUnauthorized());

        verify(authService, never()).logout(any(), any());
    }

    @Test
    void logoutWithOnlyShareLinkReturns401() throws Exception {
        mockMvc.perform(json(post("/api/v1/auth/logout"), "{\"refreshToken\":\"rt\"}").with(shareLinkOnly()))
                .andExpect(status().isUnauthorized());

        verify(authService, never()).logout(any(), any());
    }

    @Test
    void rateLimitedLoginReturns429ErrorResponseWithRetryAfterAndSkipsAuthService() throws Exception {
        when(authRateLimiter.check(org.mockito.ArgumentMatchers.eq("login"), any()))
                .thenReturn(RateLimitDecision.reject(37));

        mockMvc.perform(json(post("/api/v1/auth/login"),
                        "{\"email\":\"minh@gmail.com\",\"password\":\"secret123\"}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                        .string(HttpHeaders.RETRY_AFTER, "37"))
                .andExpect(jsonPath("$.timestamp").isString())
                .andExpect(jsonPath("$.status").value(429))
                .andExpect(jsonPath("$.error").value("Too Many Requests"))
                .andExpect(jsonPath("$.message").isString())
                .andExpect(jsonPath("$.path").value("/api/v1/auth/login"));

        verifyNoInteractions(authService);
    }

    private static Stream<Arguments> absentOrBlankPasswords() {
        return Stream.of("/api/v1/auth/register", "/api/v1/auth/login").flatMap(path -> Stream.of(
                Arguments.of(path, "missing", null),
                Arguments.of(path, "null", "null"),
                Arguments.of(path, "empty", "\"\""),
                Arguments.of(path, "blank", "\"   \"")));
    }

    private static Stream<Arguments> oversizedPasswords() {
        return Stream.of("/api/v1/auth/register", "/api/v1/auth/login").flatMap(path -> Stream.of(
                Arguments.of(path, "a".repeat(73), 73),
                Arguments.of(path, "\u1EC7".repeat(24) + "a", 73),
                Arguments.of(path, "\uD83D\uDE00".repeat(19), 76)));
    }

    private ObjectNode authBody(String path) {
        ObjectNode body = objectMapper.createObjectNode().put("email", USER.email());
        if (path.endsWith("/register")) {
            body.put("username", USER.username());
        }
        return body;
    }

    private MockHttpServletRequestBuilder authRequest(String path, ObjectNode body) throws Exception {
        return json(post(path), objectMapper.writeValueAsString(body));
    }

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder request, String body) {
        return request.contentType(MediaType.APPLICATION_JSON).content(body);
    }

    /** Giả lập người đã đăng nhập như filter JWT sẽ làm: principal là id người dùng. */
    private static RequestPostProcessor loggedIn() {
        return authentication(new UsernamePasswordAuthenticationToken(USER_ID, null, List.of()));
    }

    /** Chỉ cầm link chia sẻ (filter X-Share-Token đặt principal là Caller, không có userId). */
    private static RequestPostProcessor shareLinkOnly() {
        return authentication(new UsernamePasswordAuthenticationToken(
                Caller.shareToken(UUID.randomUUID(), ShareRole.EDIT), null, List.of()));
    }
}
