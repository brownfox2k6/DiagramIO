package com.diagramio.api.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.diagramio.config.SecurityConfig;
import com.diagramio.domain.access.Caller;
import com.diagramio.domain.access.ShareRole;
import com.diagramio.domain.exception.InvalidInputException;
import com.diagramio.domain.user.User;
import com.diagramio.domain.user.UserService;
import com.diagramio.domain.share.ShareService;
import com.diagramio.infrastructure.security.JwtTokenProvider;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

@WebMvcTest(UserController.class)
@Import(SecurityConfig.class)
class UserControllerTest {

    private static final String CHANGE_PASSWORD_PATH = "/api/v1/users/me/password";
    private static final UUID USER_ID = UUID.randomUUID();
    private static final User USER = new User(USER_ID, "uet", "uet@gmail.com", "$2a$10$hash",
            Instant.parse("2026-01-01T00:00:00Z"));

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @MockitoBean
    private UserService userService;

    @MockitoBean
    private JwtTokenProvider jwtTokenProvider; // SecurityConfig cần; mặc định coi mọi token là không hợp lệ

    @MockitoBean
    private ShareService shareService; // filter X-Share-Token cần; mặc định coi mọi token là không hợp lệ

    // ---- qua filter JWT thật (header Authorization) ----

    @Test
    void meWithValidBearerTokenGoesThroughJwtFilter() throws Exception {
        when(jwtTokenProvider.parseUserId("valid-token")).thenReturn(Optional.of(USER_ID));
        when(userService.getById(USER_ID)).thenReturn(USER);

        mockMvc.perform(get("/api/v1/users/me").header("Authorization", "Bearer valid-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(USER_ID.toString()));
    }

    @Test
    void meWithInvalidBearerTokenReturns401Json() throws Exception {
        mockMvc.perform(get("/api/v1/users/me").header("Authorization", "Bearer expired-or-forged"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.message").value("Authentication required"));

        verify(userService, never()).getById(any());
    }

    @Test
    void meWithoutBearerPrefixReturns401() throws Exception {
        when(jwtTokenProvider.parseUserId("valid-token")).thenReturn(Optional.of(USER_ID));

        mockMvc.perform(get("/api/v1/users/me").header("Authorization", "valid-token"))
                .andExpect(status().isUnauthorized());
    }

    // ---- giả lập người đã đăng nhập ----

    @Test
    void meReturnsCurrentUserWithoutPasswordHash() throws Exception {
        when(userService.getById(USER_ID)).thenReturn(USER);

        mockMvc.perform(get("/api/v1/users/me").with(loggedIn()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(USER_ID.toString()))
                .andExpect(jsonPath("$.username").value("uet"))
                .andExpect(jsonPath("$.email").value("uet@gmail.com"))
                .andExpect(jsonPath("$.createdAt").value("2026-01-01T00:00:00Z"))
                .andExpect(jsonPath("$.passwordHash").doesNotExist());
    }

    @Test
    void meRequiresAuthentication() throws Exception {
        mockMvc.perform(get("/api/v1/users/me"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void changePasswordReturns204() throws Exception {
        mockMvc.perform(patch("/api/v1/users/me/password").with(loggedIn())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPassword\":\"uet123456\",\"newPassword\":\"newpass123\"}"))
                .andExpect(status().isNoContent());

        verify(userService).changePassword(USER_ID, "uet123456", "newpass123");
    }

    @Test
    void changePasswordWithWrongCurrentPasswordReturns400() throws Exception {
        doThrow(new InvalidInputException("Current password is incorrect"))
                .when(userService).changePassword(any(), any(), any());

        mockMvc.perform(patch("/api/v1/users/me/password").with(loggedIn())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPassword\":\"wrong\",\"newPassword\":\"newpass123\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Current password is incorrect"));
    }

    @Test
    void changePasswordRejectsShortNewPassword() throws Exception {
        mockMvc.perform(patch("/api/v1/users/me/password").with(loggedIn())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPassword\":\"uet123456\",\"newPassword\":\"short\"}"))
                .andExpect(status().isBadRequest());

        verify(userService, never()).changePassword(any(), any(), any());
    }

    @Test
    void changePasswordKeepsNewPasswordMinimumButAllowsShortCurrentPassword() throws Exception {
        // Each emoji occupies two UTF-16 units. These values have seven and eight units.
        String tooShort = "\uD83D\uDE00".repeat(3) + "a";
        String minimum = "\uD83D\uDE00".repeat(4);
        assertThat(tooShort.length()).isEqualTo(7);
        assertThat(minimum.length()).isEqualTo(8);

        changePasswordRequest(passwords("a", tooShort))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(containsString("newPassword: ")));
        verifyNoInteractions(userService);

        changePasswordRequest(passwords("a", minimum)).andExpect(status().isNoContent());
        verify(userService).changePassword(USER_ID, "a", minimum);
    }

    @ParameterizedTest(name = "{0}, {1}")
    @MethodSource("absentOrBlankPasswords")
    void changePasswordRejectsAbsentOrBlankFields(String field, String scenario, String jsonValue) throws Exception {
        ObjectNode body = passwords("old-password", "new-password");
        if (jsonValue == null) {
            body.remove(field);
        } else {
            body.set(field, objectMapper.readTree(jsonValue));
        }

        changePasswordRequest(body)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(containsString(field + ": must not be blank")));
        verifyNoInteractions(userService);
    }

    @ParameterizedTest(name = "{0}, {2} UTF-8 bytes ({index})")
    @MethodSource("oversizedPasswords")
    void changePasswordRejectsEitherOversizedFieldBeforeService(String field, String password, int byteLength)
            throws Exception {
        assertThat(password.getBytes(StandardCharsets.UTF_8)).hasSize(byteLength);
        ObjectNode body = passwords("old-password", "new-password").put(field, password);

        assertPasswordValidationError(changePasswordRequest(body), field + ": must be at most 72 UTF-8 bytes");
        verifyNoInteractions(userService);
    }

    @Test
    void changePasswordRejectsBothOversizedFieldsBeforeService() throws Exception {
        String currentPassword = "a".repeat(73);
        String newPassword = "\uD83D\uDE00".repeat(19);
        assertThat(currentPassword.getBytes(StandardCharsets.UTF_8)).hasSize(73);
        assertThat(newPassword.getBytes(StandardCharsets.UTF_8)).hasSize(76);

        assertPasswordValidationError(changePasswordRequest(passwords(currentPassword, newPassword)),
                "currentPassword: must be at most 72 UTF-8 bytes", "newPassword: must be at most 72 UTF-8 bytes");
        verifyNoInteractions(userService);
    }

    @Test
    void meWithOnlyShareLinkReturns401() throws Exception {
        mockMvc.perform(get("/api/v1/users/me").with(shareLinkOnly()))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401));
    }

    @Test
    void changePasswordWithOnlyShareLinkReturns401() throws Exception {
        mockMvc.perform(patch("/api/v1/users/me/password").with(shareLinkOnly())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPassword\":\"uet123456\",\"newPassword\":\"newpass123\"}"))
                .andExpect(status().isUnauthorized());
        verify(userService, never()).changePassword(any(), any(), any());
    }

    @Test
    void changePasswordRequiresAuthentication() throws Exception {
        mockMvc.perform(patch("/api/v1/users/me/password")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPassword\":\"uet123456\",\"newPassword\":\"newpass123\"}"))
                .andExpect(status().isUnauthorized());

        verify(userService, never()).changePassword(any(), any(), any());
    }

    private static Stream<Arguments> absentOrBlankPasswords() {
        return Stream.of("currentPassword", "newPassword").flatMap(field -> Stream.of(
                Arguments.of(field, "missing", null),
                Arguments.of(field, "null", "null"),
                Arguments.of(field, "empty", "\"\""),
                Arguments.of(field, "blank", "\"   \"")));
    }

    private static Stream<Arguments> oversizedPasswords() {
        return Stream.of("currentPassword", "newPassword").flatMap(field -> Stream.of(
                Arguments.of(field, "a".repeat(73), 73),
                Arguments.of(field, "\u1EC7".repeat(24) + "a", 73),
                Arguments.of(field, "\uD83D\uDE00".repeat(19), 76)));
    }

    private ObjectNode passwords(String currentPassword, String newPassword) {
        return objectMapper.createObjectNode().put("currentPassword", currentPassword).put("newPassword", newPassword);
    }

    private ResultActions changePasswordRequest(ObjectNode body) throws Exception {
        return mockMvc.perform(patch(CHANGE_PASSWORD_PATH).with(loggedIn())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsBytes(body)));
    }

    private void assertPasswordValidationError(ResultActions response, String... messages) throws Exception {
        response.andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.error").value("Bad Request"))
                .andExpect(jsonPath("$.path").value(CHANGE_PASSWORD_PATH))
                .andExpect(result -> {
                    JsonNode error = objectMapper.readTree(result.getResponse().getContentAsByteArray());
                    assertThat(error.size()).isEqualTo(5);
                    Instant.parse(error.path("timestamp").asText());
                    assertThat(error.path("message").asText().split("; ")).containsExactlyInAnyOrder(messages);
                });
    }

    private static RequestPostProcessor loggedIn() {
        return authentication(new UsernamePasswordAuthenticationToken(USER_ID, null, List.of()));
    }

    /** Chỉ cầm link chia sẻ (filter X-Share-Token đặt principal là Caller, không có userId). */
    private static RequestPostProcessor shareLinkOnly() {
        return authentication(new UsernamePasswordAuthenticationToken(
                Caller.shareToken(UUID.randomUUID(), ShareRole.EDIT), null, List.of()));
    }
}
