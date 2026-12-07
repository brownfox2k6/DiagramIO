package com.diagramio.e2e;

import static com.diagramio.e2e.AuthE2eTest.assertNoPasswordDisclosure;
import static com.diagramio.e2e.AuthE2eTest.assertPasswordByteLimitError;
import static com.diagramio.e2e.AuthE2eTest.assertPasswordValidationError;
import static com.diagramio.e2e.AuthE2eTest.assertSuccessfulLogin;
import static com.diagramio.e2e.AuthE2eTest.passwordWith73Utf8Bytes;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class UserE2eTest extends E2eTestBase {

    private static final String PASSWORD_PATH = API + "/users/me/password";

    // ------------------------------------------------------------------ GET /users/me

    @Test
    void meAuthenticatedReturnsOwnProfileWithoutSecrets() {
        Actor a = registerAndLogin();
        Res r = get(API + "/users/me").bearer(a.accessToken()).send();
        assertStatus(r, 200);
        JsonNode j = r.json();
        assertThat(j.path("id").asText()).isEqualTo(a.userId());
        assertThat(j.path("email").asText()).isEqualTo(a.email());
        assertThat(j.path("username").asText()).isEqualTo(a.username());
        assertThat(j.path("createdAt").isTextual()).isTrue();
        assertThat(j.has("password")).isFalse();
        assertThat(j.has("passwordHash")).isFalse();
        assertThat(r.body()).doesNotContain("$2a$").doesNotContain("$2b$");
    }

    @Test
    void meAnonymousReturns401() {
        assertError(get(API + "/users/me").send(), 401);
    }

    @Test
    void meInvalidBearerReturns401() {
        assertError(get(API + "/users/me").bearer("abc.def.ghi").send(), 401);
    }

    @Test
    void meTamperedJwtReturns401() {
        Actor a = registerAndLogin();
        String[] parts = a.accessToken().split("\\.");
        String tampered = parts[0] + "." + parts[1] + "." + new StringBuilder(parts[2]).reverse();
        assertError(get(API + "/users/me").bearer(tampered).send(), 401);
    }

    @Test
    void meWithOnlyShareTokenReturns401() {
        Actor owner = registerAndLogin();
        String token = shareToken(owner, createDiagramId(owner), "edit");
        // A share token is not a user identity.
        Res r = get(API + "/users/me").share(token).send();
        assertError(r, 401);
    }

    @Test
    void changePasswordWithOnlyShareTokenReturns401() {
        Actor owner = registerAndLogin();
        String token = shareToken(owner, createDiagramId(owner), "edit");
        Res r = patch(API + "/users/me/password").share(token)
                .json(obj("currentPassword", PASSWORD, "newPassword", "NewPassw0rd!9")).send();
        assertError(r, 401);
    }

    @Test
    void logoutWithOnlyShareTokenReturns401() {
        Actor owner = registerAndLogin();
        String token = shareToken(owner, createDiagramId(owner), "edit");
        Res r = post(API + "/auth/logout").share(token).json(obj("refreshToken", owner.refreshToken())).send();
        Res refresh = post(API + "/auth/refresh-token").json(obj("refreshToken", owner.refreshToken())).send();
        assertThat(refresh.status()).as("logout status was %s; owner's refresh token must survive a link-only logout: %s",
                r.status(), refresh.body()).isEqualTo(200);
        assertError(r, 401);
    }

    @Test
    void listMyDiagramsWithOnlyShareTokenReturns401() {
        Actor owner = registerAndLogin();
        String token = shareToken(owner, createDiagramId(owner), "edit");
        Res r = get(API + "/diagrams").share(token).send();
        assertError(r, 401);
    }

    // ------------------------------------------------------------------ PATCH /users/me/password

    @Test
    void changePasswordCorrectOldPasswordReturns204AndNewPasswordWorks() {
        Actor a = registerAndLogin();
        String newPw = "NewPassw0rd!9";
        Res r = patch(API + "/users/me/password").bearer(a.accessToken())
                .json(obj("currentPassword", PASSWORD, "newPassword", newPw)).send();
        assertStatus(r, 204);
        assertError(login(a.email(), PASSWORD), 401);
        assertStatus(login(a.email(), newPw), 200);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("passwordPairsAt72Bytes")
    void changePasswordAcceptsBothPasswordsAt72Utf8Bytes(String encoding, String oldPassword, String newPassword) {
        assertThat(oldPassword.getBytes(StandardCharsets.UTF_8)).hasSize(72);
        assertThat(newPassword.getBytes(StandardCharsets.UTF_8)).hasSize(72);
        assertThat(newPassword).isNotEqualTo(oldPassword);
        String username = "u" + uniq();
        String email = username + "@e2e.test";

        Res registered = register(username, email, oldPassword);
        assertStatus(registered, 201);
        assertNoPasswordDisclosure(registered.json(), oldPassword, newPassword);
        String accessToken = assertSuccessfulLogin(login(email, oldPassword), oldPassword, newPassword);

        Res changed = patch(PASSWORD_PATH).bearer(accessToken)
                .json(obj("currentPassword", oldPassword, "newPassword", newPassword)).send();
        assertStatus(changed, 204);
        assertThat(changed.body()).isEmpty();

        Res rejectedLogin = login(email, oldPassword);
        assertError(rejectedLogin, 401);
        assertThat(rejectedLogin.json().path("message").asText()).isEqualTo("Invalid email or password");
        assertNoPasswordDisclosure(rejectedLogin.json(), oldPassword, newPassword);
        assertSuccessfulLogin(login(email, newPassword), oldPassword, newPassword);
    }

    @Test
    void changePasswordWrongOldPasswordReturns400AndKeepsOldPassword() {
        Actor a = registerAndLogin();
        Res r = patch(API + "/users/me/password").bearer(a.accessToken())
                .json(obj("currentPassword", "WrongOld123", "newPassword", "NewPassw0rd!9")).send();
        // README error table: "400 ... mật khẩu cũ sai"
        assertError(r, 400);
        assertThat(r.json().path("message").asText()).isEqualTo("Current password is incorrect");
        assertStatus(login(a.email(), PASSWORD), 200);
        assertError(login(a.email(), "NewPassw0rd!9"), 401);
    }

    @Test
    void changePasswordMissingOldPasswordReturns400() {
        Actor a = registerAndLogin();
        Res r = patch(API + "/users/me/password").bearer(a.accessToken())
                .json(obj("newPassword", "NewPassw0rd!9")).send();
        assertError(r, 400);
        assertStatus(login(a.email(), PASSWORD), 200);
    }

    @Test
    void changePasswordTooShortNewPasswordReturns400() {
        Actor a = registerAndLogin();
        Res r = patch(API + "/users/me/password").bearer(a.accessToken())
                .json(obj("currentPassword", PASSWORD, "newPassword", "short")).send();
        assertError(r, 400);
        assertStatus(login(a.email(), PASSWORD), 200);
    }

    @Test
    void changePasswordRejectsNewPasswordExceeding72Utf8Bytes() {
        Actor a = registerAndLogin();
        String password = passwordWith73Utf8Bytes();
        String path = API + "/users/me/password";
        Res r = patch(path).bearer(a.accessToken())
                .json(obj("currentPassword", PASSWORD, "newPassword", password)).send();
        assertPasswordByteLimitError(r, path, "newPassword", password);
        assertSuccessfulLogin(login(a.email(), PASSWORD), PASSWORD, password);
    }

    @Test
    void changePasswordRejectsCurrentPasswordExceeding72Utf8Bytes() {
        Actor a = registerAndLogin();
        String password = passwordWith73Utf8Bytes();
        String path = API + "/users/me/password";
        Res r = patch(path).bearer(a.accessToken())
                .json(obj("currentPassword", password, "newPassword", "NewPassw0rd!9")).send();
        assertPasswordByteLimitError(r, path, "currentPassword", password);
        assertSuccessfulLogin(login(a.email(), PASSWORD), PASSWORD, password);
        assertError(login(a.email(), "NewPassw0rd!9"), 401);
    }

    @ParameterizedTest(name = "{1} UTF-8 bytes")
    @MethodSource("com.diagramio.e2e.AuthE2eTest#additionalOversizedPasswords")
    void changePasswordRejectsAdditionalOversizedCurrentPasswords(String password, int byteLength) {
        assertThat(password.getBytes(StandardCharsets.UTF_8)).hasSize(byteLength);
        Actor a = registerAndLogin();
        String newPassword = "NewPassw0rd!9";

        Res r = patch(PASSWORD_PATH).bearer(a.accessToken())
                .json(obj("currentPassword", password, "newPassword", newPassword)).send();
        assertPasswordByteLimitError(r, PASSWORD_PATH, "currentPassword", password);
        assertSuccessfulLogin(login(a.email(), PASSWORD), PASSWORD, password, newPassword);
        assertError(login(a.email(), newPassword), 401);
    }

    @ParameterizedTest(name = "{1} UTF-8 bytes")
    @MethodSource("com.diagramio.e2e.AuthE2eTest#additionalOversizedPasswords")
    void changePasswordRejectsAdditionalOversizedNewPasswords(String password, int byteLength) {
        assertThat(password.getBytes(StandardCharsets.UTF_8)).hasSize(byteLength);
        Actor a = registerAndLogin();

        Res r = patch(PASSWORD_PATH).bearer(a.accessToken())
                .json(obj("currentPassword", PASSWORD, "newPassword", password)).send();
        assertPasswordByteLimitError(r, PASSWORD_PATH, "newPassword", password);
        assertSuccessfulLogin(login(a.email(), PASSWORD), PASSWORD, password);
    }

    @Test
    void changePasswordRejectsBothPasswordsExceeding72Utf8Bytes() {
        String currentPassword = passwordWith73Utf8Bytes();
        String newPassword = "\uD83D\uDE00".repeat(18) + "a";
        assertThat(newPassword.getBytes(StandardCharsets.UTF_8)).hasSize(73);
        Actor a = registerAndLogin();

        Res response = patch(PASSWORD_PATH).bearer(a.accessToken())
                .json(obj("currentPassword", currentPassword, "newPassword", newPassword)).send();
        JsonNode error = assertPasswordValidationError(response, PASSWORD_PATH, currentPassword, newPassword);
        assertThat(error.path("message").asText().split("; ")).containsExactlyInAnyOrder(
                "currentPassword: must be at most 72 UTF-8 bytes", "newPassword: must be at most 72 UTF-8 bytes");
        assertSuccessfulLogin(login(a.email(), PASSWORD), PASSWORD, currentPassword, newPassword);
    }

    private static Stream<Arguments> passwordPairsAt72Bytes() {
        return Stream.of(
                Arguments.of("ASCII", "a".repeat(72), "b".repeat(72)),
                Arguments.of("Vietnamese", "\u1EC7".repeat(24), "\u1ED9".repeat(24)),
                Arguments.of("Emoji", "\uD83D\uDE00".repeat(18), "\uD83D\uDE01".repeat(18)));
    }

    @Test
    void changePasswordAnonymousReturns401() {
        Res r = patch(API + "/users/me/password")
                .json(obj("currentPassword", PASSWORD, "newPassword", "NewPassw0rd!9")).send();
        assertError(r, 401);
    }

    @Test
    void changePasswordMalformedJsonReturns400() {
        Actor a = registerAndLogin();
        assertError(patch(API + "/users/me/password").bearer(a.accessToken()).rawJson("{oops").send(), 400);
    }
}
