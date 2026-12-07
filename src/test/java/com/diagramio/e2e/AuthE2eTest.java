package com.diagramio.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class AuthE2eTest extends E2eTestBase {

    static String passwordWith73Utf8Bytes() {
        String password = "\u1EC7".repeat(24) + "a";
        assertThat(password.getBytes(StandardCharsets.UTF_8)).hasSize(73);
        return password;
    }

    static void assertPasswordByteLimitError(Res response, String path, String field, String password) {
        JsonNode error = assertPasswordValidationError(response, path, password);
        assertThat(error.path("message").asText()).isEqualTo(field + ": must be at most 72 UTF-8 bytes");
    }

    static JsonNode assertPasswordValidationError(Res response, String path, String... passwords) {
        for (String password : passwords) {
            assertThat(response.body().contains(password)).as("response echoes the rejected password").isFalse();
        }
        JsonNode error = response.json();
        assertNoPasswordDisclosure(error, passwords);
        String body = response.body().toLowerCase(Locale.ROOT);
        boolean exposesInternals = Stream.of("\"trace\"", "\"stacktrace\"", "at org.", "at com.",
                "illegalargumentexception", "bcrypt", "password cannot be more than 72 bytes")
                .anyMatch(body::contains);
        assertThat(exposesInternals).as("response exposes BCrypt or exception internals").isFalse();

        assertError(response, 400);
        assertThat(error.size()).isEqualTo(5);
        assertThat(error.path("error").asText()).isEqualTo("Bad Request");
        assertThatCode(() -> Instant.parse(error.path("timestamp").asText())).doesNotThrowAnyException();
        assertThat(error.path("path").asText()).isEqualTo(path);
        return error;
    }

    static void assertNoPasswordDisclosure(JsonNode body, String... passwords) {
        assertThat(body.has("password")).isFalse();
        assertThat(body.has("passwordHash")).isFalse();
        body.forEach(value -> {
            String decodedValue = value.asText();
            for (String password : passwords) {
                assertThat(decodedValue.contains(password)).as("response echoes a password").isFalse();
            }
            boolean containsHash = Stream.of("$2a$", "$2b$", "$2x$", "$2y$").anyMatch(decodedValue::contains);
            assertThat(containsHash).as("response exposes a BCrypt hash").isFalse();
        });
    }

    static String assertSuccessfulLogin(Res response, String... passwords) {
        assertStatus(response, 200);
        JsonNode tokens = response.json();
        assertNoPasswordDisclosure(tokens, passwords);
        String accessToken = tokens.path("accessToken").asText();
        String refreshToken = tokens.path("refreshToken").asText();
        assertThat(accessToken).isNotBlank();
        assertThat(accessToken.split("\\.")).hasSize(3);
        assertThat(refreshToken).isNotBlank().isNotEqualTo(accessToken);
        assertThat(tokens.path("tokenType").asText()).isEqualToIgnoringCase("Bearer");
        return accessToken;
    }

    // ------------------------------------------------------------------ register

    @Test
    void registerValidInputReturns201WithUserWithoutPassword() {
        String u = "u" + uniq();
        String email = u + "@e2e.test";
        Res r = register(u, email, PASSWORD);
        assertStatus(r, 201);
        JsonNode j = r.json();
        assertUuid(j.path("id"));
        assertThat(j.path("username").asText()).isEqualTo(u);
        assertThat(j.path("email").asText()).isEqualTo(email);
        assertThat(j.path("createdAt").isTextual()).isTrue();
        assertThat(j.has("password")).isFalse();
        assertThat(j.has("passwordHash")).isFalse();
        assertThat(r.body()).doesNotContain(PASSWORD).doesNotContain("$2a$").doesNotContain("$2b$");
    }

    @Test
    void registerDuplicateEmailReturns409() {
        Actor a = registerAndLogin();
        Res r = register("u" + uniq(), a.email(), PASSWORD);
        assertError(r, 409);
    }

    @Test
    void registerDuplicateUsernameReturns409() {
        Actor a = registerAndLogin();
        Res r = register(a.username(), "x" + uniq() + "@e2e.test", PASSWORD);
        assertError(r, 409);
    }

    @Test
    void registerConcurrentSameEmailOnlyOneSucceedsOthersGet409() throws Exception {
        String email = "race" + uniq() + "@e2e.test";
        List<Res> results = concurrently(8, () -> register("r" + uniq(), email, PASSWORD));
        assertOneCreatedRestConflict(results);
        assertStatus(login(email, PASSWORD), 200);
    }

    @Test
    void registerConcurrentSameUsernameOnlyOneSucceedsOthersGet409() throws Exception {
        String username = "race" + uniq();
        List<Res> results = concurrently(8, () -> register(username, "r" + uniq() + "@e2e.test", PASSWORD));
        assertOneCreatedRestConflict(results);
    }

    private static void assertOneCreatedRestConflict(List<Res> results) {
        int created = 0;
        for (Res r : results) {
            if (r.status() == 201) {
                created++;
            } else {
                assertError(r, 409);
            }
        }
        assertThat(created).isEqualTo(1);
    }

    private static List<Res> concurrently(int n, Callable<Res> call) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(n);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Res>> fs = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            fs.add(pool.submit(() -> {
                start.await();
                return call.call();
            }));
        }
        start.countDown();
        List<Res> out = new ArrayList<>();
        for (Future<Res> f : fs) {
            out.add(f.get());
        }
        pool.shutdown();
        return out;
    }

    @Test
    void registerMissingEmailReturns400() {
        Res r = post(API + "/auth/register").json(obj("username", "u" + uniq(), "password", PASSWORD)).send();
        assertError(r, 400);
    }

    @Test
    void registerMissingPasswordReturns400() {
        String u = "u" + uniq();
        Res r = post(API + "/auth/register").json(obj("username", u, "email", u + "@e2e.test")).send();
        assertError(r, 400);
    }

    @Test
    void registerMissingUsernameReturns400() {
        // SPEC-AMBIGUOUS: openapi lists no required fields; username is a NOT NULL unique column, so we expect 400.
        Res r = post(API + "/auth/register").json(obj("email", "m" + uniq() + "@e2e.test", "password", PASSWORD)).send();
        assertError(r, 400);
    }

    @Test
    void registerInvalidEmailFormatReturns400() {
        Res r = register("u" + uniq(), "not-an-email", PASSWORD);
        assertError(r, 400);
    }

    @Test
    void registerShortPasswordReturns400() {
        String u = "u" + uniq();
        Res r = register(u, u + "@e2e.test", "short1");
        assertError(r, 400);
    }

    @Test
    void registerTooLongPasswordReturns400() {
        String u = "u" + uniq();
        String password = "a".repeat(73);
        assertThat(password.getBytes(StandardCharsets.UTF_8)).hasSize(73);
        Res r = register(u, u + "@e2e.test", password);
        assertError(r, 400);
        assertPasswordByteLimitError(r, API + "/auth/register", "password", password);
    }

    @Test
    void registerRejectsPasswordExceeding72Utf8Bytes() {
        String u = "u" + uniq();
        String password = passwordWith73Utf8Bytes();
        Res r = register(u, u + "@e2e.test", password);
        assertPasswordByteLimitError(r, API + "/auth/register", "password", password);

        String validPassword = "a".repeat(71);
        assertThat(validPassword.getBytes(StandardCharsets.UTF_8)).hasSize(71);
        Res retry = register(u, u + "@e2e.test", validPassword);
        assertStatus(retry, 201);
        assertNoPasswordDisclosure(retry.json(), password, validPassword);
        assertSuccessfulLogin(login(u + "@e2e.test", validPassword), password, validPassword);
    }

    @ParameterizedTest(name = "{1} UTF-8 bytes")
    @MethodSource("oversizedUnicodePasswords")
    void registerRejectsAdditionalOversizedUnicodePasswords(String password, int byteLength) {
        assertThat(password.getBytes(StandardCharsets.UTF_8)).hasSize(byteLength);
        String u = "u" + uniq();
        Res r = register(u, u + "@e2e.test", password);
        assertPasswordByteLimitError(r, API + "/auth/register", "password", password);
    }

    @Test
    void registerTooLongUsernameReturns400() {
        Res r = register("u".repeat(51), "l" + uniq() + "@e2e.test", PASSWORD);
        assertError(r, 400);
    }

    @Test
    void registerMalformedJsonReturns400() {
        Res r = post(API + "/auth/register").rawJson("{\"email\": ").send();
        assertError(r, 400);
    }

    // ------------------------------------------------------------------ login

    @Test
    void loginValidCredentialsReturnsAccessAndRefreshTokens() {
        String u = "u" + uniq();
        String email = u + "@e2e.test";
        assertStatus(register(u, email, PASSWORD), 201);
        Res r = login(email, PASSWORD);
        assertStatus(r, 200);
        JsonNode j = r.json();
        assertThat(j.path("accessToken").asText()).isNotBlank();
        assertThat(j.path("refreshToken").asText()).isNotBlank();
        assertThat(j.path("accessToken").asText()).isNotEqualTo(j.path("refreshToken").asText());
        assertThat(j.path("tokenType").asText()).isEqualToIgnoringCase("Bearer");
        // the access token is a JWT
        assertThat(j.path("accessToken").asText().split("\\.")).hasSize(3);
    }

    @Test
    void loginWrongPasswordReturns401() {
        Actor a = registerAndLogin();
        assertError(login(a.email(), "WrongPassword1"), 401);
    }

    @Test
    void loginRejectsPasswordExceeding72Utf8Bytes() {
        Actor a = registerAndLogin();
        String password = passwordWith73Utf8Bytes();
        Res r = login(a.email(), password);
        assertPasswordByteLimitError(r, API + "/auth/login", "password", password);
        assertPasswordByteLimitError(login("unknown" + uniq() + "@e2e.test", password),
                API + "/auth/login", "password", password);
    }

    @ParameterizedTest(name = "{1} UTF-8 bytes")
    @MethodSource("additionalOversizedPasswords")
    void loginRejectsAdditionalOversizedPasswordsRegardlessOfAccountExistence(String password, int byteLength) {
        assertThat(password.getBytes(StandardCharsets.UTF_8)).hasSize(byteLength);
        Actor a = registerAndLogin();
        assertPasswordByteLimitError(login(a.email(), password), API + "/auth/login", "password", password);
        assertPasswordByteLimitError(login("unknown" + uniq() + "@e2e.test", password),
                API + "/auth/login", "password", password);
    }

    @Test
    void loginRejects72BytePasswordWithExtraByteWithoutTruncating() {
        String password = "\uD83D\uDE00".repeat(18);
        String oversized = password + "a";
        assertThat(password.getBytes(StandardCharsets.UTF_8)).hasSize(72);
        assertThat(oversized.getBytes(StandardCharsets.UTF_8)).hasSize(73);
        String u = "u" + uniq();
        String email = u + "@e2e.test";

        Res registered = register(u, email, password);
        assertStatus(registered, 201);
        assertNoPasswordDisclosure(registered.json(), password, oversized);
        assertSuccessfulLogin(login(email, password), password, oversized);
        assertPasswordByteLimitError(login(email, oversized), API + "/auth/login", "password", oversized);
        assertSuccessfulLogin(login(email, password), password, oversized);
    }

    static Stream<Arguments> additionalOversizedPasswords() {
        return Stream.concat(Stream.of(Arguments.of("a".repeat(73), 73)), oversizedUnicodePasswords());
    }

    private static Stream<Arguments> oversizedUnicodePasswords() {
        return Stream.of(Arguments.of("\u1EC7".repeat(25), 75), Arguments.of("\uD83D\uDE00".repeat(19), 76));
    }

    @Test
    void loginUnknownEmailReturns401WithSameMessageAsWrongPassword() {
        Actor a = registerAndLogin();
        Res wrongPw = login(a.email(), "WrongPassword1");
        Res unknown = login("nobody" + uniq() + "@e2e.test", "WrongPassword1");
        assertError(unknown, 401);
        assertError(wrongPw, 401);
        // README: "Sai email hay sai mật khẩu đều trả cùng một thông báo"
        assertThat(unknown.json().path("message").asText()).isEqualTo(wrongPw.json().path("message").asText());
    }

    @Test
    void loginMissingPasswordReturns400() {
        Res r = post(API + "/auth/login").json(obj("email", "a@b.c")).send();
        assertError(r, 400);
    }

    @Test
    void loginBlankEmailReturns400() {
        Res r = post(API + "/auth/login").json(obj("email", "", "password", PASSWORD)).send();
        assertError(r, 400);
    }

    @Test
    void loginTwiceIssuesDifferentRefreshTokens() {
        Actor a = registerAndLogin();
        Res second = login(a.email(), PASSWORD);
        assertStatus(second, 200);
        assertThat(second.json().path("refreshToken").asText()).isNotEqualTo(a.refreshToken());
    }

    // ------------------------------------------------------------------ refresh

    @Test
    void refreshValidTokenReturnsNewTokenPairThatWorks() {
        Actor a = registerAndLogin();
        Res r = post(API + "/auth/refresh-token").json(obj("refreshToken", a.refreshToken())).send();
        assertStatus(r, 200);
        JsonNode j = r.json();
        String newAccess = j.path("accessToken").asText();
        String newRefresh = j.path("refreshToken").asText();
        assertThat(newAccess).isNotBlank();
        assertThat(newRefresh).isNotBlank().isNotEqualTo(a.refreshToken());
        assertStatus(get(API + "/users/me").bearer(newAccess).send(), 200);
    }

    @Test
    void reusingARotatedTokenRevokesTheLatestTokenButPreservesOtherSessions() {
        Actor a = registerAndLogin();
        var otherSession = login(a.email(), PASSWORD);
        assertStatus(otherSession, 200);
        String latest = rotatedRefreshToken(rotatedRefreshToken(a.refreshToken()));

        assertError(refresh(a.refreshToken()), 401);
        assertError(refresh(latest), 401);
        assertStatus(refresh(otherSession.json().path("refreshToken").asText()), 200);
    }

    @Test
    void concurrentRefreshOfOneTokenIssuesExactlyOnePairAndRevokesItsFamily() throws Exception {
        Actor a = registerAndLogin();
        List<Res> outcomes = concurrently(2, () -> refresh(a.refreshToken()));

        assertThat(outcomes).extracting(Res::status).containsExactlyInAnyOrder(200, 401);
        Res issued = outcomes.stream().filter(response -> response.status() == 200).findFirst().orElseThrow();
        Res denied = outcomes.stream().filter(response -> response.status() == 401).findFirst().orElseThrow();
        assertError(denied, 401);
        assertError(refresh(issued.json().path("refreshToken").asText()), 401);
    }

    @Test
    void concurrentFamilyRevocationCannotLeaveANewlyRotatedTokenUsable() throws Exception {
        Actor a = registerAndLogin();
        String latest = rotatedRefreshToken(a.refreshToken());
        var position = new AtomicInteger();
        List<Res> outcomes = concurrently(2, () -> {
            String token = position.getAndIncrement() == 0 ? a.refreshToken() : latest;
            Res response = refresh(token);
            if (token.equals(a.refreshToken())) {
                assertError(response, 401);
            }
            return response;
        });

        assertThat(outcomes).allSatisfy(response -> assertThat(response.status()).isIn(200, 401));
        for (Res response : outcomes) {
            if (response.status() == 200) {
                assertError(refresh(response.json().path("refreshToken").asText()), 401);
            }
        }
        assertError(refresh(latest), 401);
    }

    @Test
    void refreshUnknownTokenReturns401() {
        Res r = post(API + "/auth/refresh-token").json(obj("refreshToken", "garbage-" + uniq())).send();
        assertError(r, 401);
    }

    @Test
    void refreshWithAccessTokenInsteadOfRefreshTokenReturns401() {
        Actor a = registerAndLogin();
        Res r = post(API + "/auth/refresh-token").json(obj("refreshToken", a.accessToken())).send();
        assertError(r, 401);
    }

    @Test
    void refreshMissingTokenReturns400() {
        Res r = post(API + "/auth/refresh-token").json(obj()).send();
        assertError(r, 400);
    }

    @Test
    void refreshBlankTokenReturns400() {
        Res r = post(API + "/auth/refresh-token").json(obj("refreshToken", "")).send();
        assertError(r, 400);
    }

    @Test
    void refreshTokenUsedAsBearerReturns401() {
        Actor a = registerAndLogin();
        assertError(get(API + "/users/me").bearer(a.refreshToken()).send(), 401);
    }

    // ------------------------------------------------------------------ logout

    @Test
    void logoutAuthenticatedReturns204AndRevokesRefreshToken() {
        Actor a = registerAndLogin();
        Res r = post(API + "/auth/logout").bearer(a.accessToken()).json(obj("refreshToken", a.refreshToken())).send();
        assertStatus(r, 204);
        Res refresh = post(API + "/auth/refresh-token").json(obj("refreshToken", a.refreshToken())).send();
        assertError(refresh, 401);
    }

    @Test
    void logoutAnonymousReturns401AndDoesNotRevoke() {
        Actor a = registerAndLogin();
        Res r = post(API + "/auth/logout").json(obj("refreshToken", a.refreshToken())).send();
        assertError(r, 401);
        Res refresh = post(API + "/auth/refresh-token").json(obj("refreshToken", a.refreshToken())).send();
        assertStatus(refresh, 200);
    }

    @Test
    void logoutWithAnotherUsersRefreshTokenDoesNotRevokeIt() {
        // Security: user B must not be able to log user A out by posting A's refresh token.
        // SPEC-AMBIGUOUS: response code unspecified (204 no-op, 403, 404 all reasonable); we only require A's token survives.
        Actor a = registerAndLogin();
        Actor b = registerAndLogin();
        Res r = post(API + "/auth/logout").bearer(b.accessToken()).json(obj("refreshToken", a.refreshToken())).send();
        assertThat(r.status()).isIn(204, 400, 401, 403, 404);
        Res refresh = post(API + "/auth/refresh-token").json(obj("refreshToken", a.refreshToken())).send();
        assertThat(refresh.status()).as("A's refresh token must still be valid: %s", refresh.body()).isEqualTo(200);
    }

    @Test
    void logoutMissingRefreshTokenReturns400() {
        Actor a = registerAndLogin();
        Res r = post(API + "/auth/logout").bearer(a.accessToken()).json(obj()).send();
        assertError(r, 400);
    }

    @Test
    void logoutOnlyRevokesGivenSessionNotOtherSessions() {
        Actor a = registerAndLogin();
        Res second = login(a.email(), PASSWORD);
        String otherRefresh = second.json().path("refreshToken").asText();
        String latest = rotatedRefreshToken(a.refreshToken());
        assertStatus(post(API + "/auth/logout").bearer(a.accessToken())
                .json(obj("refreshToken", a.refreshToken())).send(), 204);
        assertError(refresh(latest), 401);
        assertStatus(refresh(otherRefresh), 200);
    }

    private Res refresh(String rawToken) {
        return post(API + "/auth/refresh-token").json(obj("refreshToken", rawToken)).send();
    }

    private String rotatedRefreshToken(String rawToken) {
        Res response = refresh(rawToken);
        assertStatus(response, 200);
        String next = response.json().path("refreshToken").asText();
        assertThat(next).isNotBlank().isNotEqualTo(rawToken);
        return next;
    }
}
