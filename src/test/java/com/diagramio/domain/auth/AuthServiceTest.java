package com.diagramio.domain.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.diagramio.domain.TransactionRunner;
import com.diagramio.domain.exception.ConflictException;
import com.diagramio.domain.exception.InvalidInputException;
import com.diagramio.domain.exception.UnauthorizedException;
import com.diagramio.domain.user.User;
import com.diagramio.domain.user.UserRepository;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;

class AuthServiceTest {

    private static final Instant NOW = Instant.parse("2026-10-22T10:00:00Z");
    private static final User USER = new User(UUID.randomUUID(), "uet", "uet@gmail.com", "hashed:secret",
            NOW.minus(Duration.ofDays(30)));

    private UserRepository userRepository;
    private RefreshTokenRepository refreshTokenRepository;
    private PasswordHasher passwordHasher;
    private TokenIssuer tokenIssuer;
    private AuthService authService;

    // Runner giả: chạy thẳng khối code, đồng thời ghi lại để kiểm tra transaction được dùng đúng chỗ
    private int transactionsStarted;
    private boolean insideTransaction;
    private final List<Boolean> refreshTokenSavedInsideTransaction = new ArrayList<>();
    private final TransactionRunner recordingTransaction = new TransactionRunner() {
        @Override
        public <T> T inTransaction(Supplier<T> work) {
            transactionsStarted++;
            insideTransaction = true;
            try {
                return work.get();
            } finally {
                insideTransaction = false;
            }
        }
    };

    @BeforeEach
    void setUp() {
        userRepository = mock(UserRepository.class);
        refreshTokenRepository = mock(RefreshTokenRepository.class);
        passwordHasher = spy(new PasswordHasher() {
            @Override
            public String hash(String rawPassword) {
                return "hashed:" + rawPassword;
            }

            @Override
            public boolean matches(String rawPassword, String passwordHash) {
                return passwordHash.equals("hashed:" + rawPassword);
            }
        });
        tokenIssuer = mock(TokenIssuer.class);
        when(tokenIssuer.issueAccessToken(any())).thenAnswer(inv -> "access-for-" + inv.<User>getArgument(0).username());
        authService = new AuthService(userRepository, refreshTokenRepository, passwordHasher, tokenIssuer,
                recordingTransaction, Duration.ofDays(7), Clock.fixed(NOW, ZoneOffset.UTC), Optional.empty());

        when(userRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(refreshTokenRepository.save(any())).thenAnswer(inv -> {
            refreshTokenSavedInsideTransaction.add(insideTransaction);
            return inv.getArgument(0);
        });
    }

    // ---- register ----

    @Test
    void registerHashesPasswordAndNormalizesEmail() {
        User created = authService.register("minh", "  Minh@Gmail.COM ", "secret123");

        assertThat(created.id()).isNotNull();
        assertThat(created.email()).isEqualTo("minh@gmail.com");
        assertThat(created.passwordHash()).isEqualTo("hashed:secret123");
        assertThat(created.createdAt()).isEqualTo(NOW);
    }

    @Test
    void registerRejectsDuplicateEmail() {
        when(userRepository.existsByEmail("uet@gmail.com")).thenReturn(true);

        assertThatThrownBy(() -> authService.register("other", "uet@gmail.com", "secret123"))
                .isInstanceOf(ConflictException.class);
        verify(userRepository, never()).save(any());
    }

    @Test
    void registerRejectsDuplicateUsername() {
        when(userRepository.existsByUsername("uet")).thenReturn(true);

        assertThatThrownBy(() -> authService.register("uet", "new@gmail.com", "secret123"))
                .isInstanceOf(ConflictException.class);
    }

    @ParameterizedTest(name = "{1} UTF-8 bytes ({index})")
    @MethodSource("oversizedPasswords")
    void registerRejectsPasswordExceeding72Utf8Bytes(String password, int byteCount) {
        assertThat(password.getBytes(StandardCharsets.UTF_8)).hasSize(byteCount);

        assertThatThrownBy(() -> authService.register("minh", "minh@example.com", password))
                .isInstanceOf(InvalidInputException.class)
                .hasMessage("Password must be at most 72 UTF-8 bytes")
                .hasMessageNotContaining(password);
        verifyNoInteractions(userRepository, passwordHasher, refreshTokenRepository, tokenIssuer);
    }

    @ParameterizedTest(name = "72 UTF-8 bytes ({index})")
    @MethodSource("passwordsAtUtf8Limit")
    void registerPassesPasswordAt72Utf8BytesToHasher(String password) {
        assertThat(password.getBytes(StandardCharsets.UTF_8)).hasSize(72);

        User created = authService.register("minh", "minh@example.com", password);

        verify(passwordHasher).hash(password);
        verify(userRepository).save(created);
        assertThat(created.passwordHash()).isEqualTo("hashed:" + password);
    }

    // ---- login ----

    @Test
    void loginReturnsTokensAndStoresOnlyHashOfRefreshToken() {
        when(userRepository.findByEmail("uet@gmail.com")).thenReturn(Optional.of(USER));

        AuthTokens tokens = authService.login("UET@gmail.com", "secret");

        assertThat(tokens.accessToken()).isEqualTo("access-for-uet");
        ArgumentCaptor<RefreshToken> saved = ArgumentCaptor.forClass(RefreshToken.class);
        verify(refreshTokenRepository).save(saved.capture());
        assertThat(saved.getValue().tokenHash())
                .isNotEqualTo(tokens.refreshToken())
                .isEqualTo(AuthService.hash(tokens.refreshToken()));
        assertThat(saved.getValue().userId()).isEqualTo(USER.id());
        assertThat(saved.getValue().familyId()).isEqualTo(saved.getValue().id());
        assertThat(saved.getValue().expiresAt()).isEqualTo(NOW.plus(Duration.ofDays(7)));
        assertThat(saved.getValue().revoked()).isFalse();
    }

    @Test
    void loginRejectsWrongPassword() {
        when(userRepository.findByEmail("uet@gmail.com")).thenReturn(Optional.of(USER));

        assertThatThrownBy(() -> authService.login("uet@gmail.com", "wrong"))
                .isInstanceOf(UnauthorizedException.class);
        verify(refreshTokenRepository, never()).save(any());
    }

    @Test
    void loginRejectsUnknownEmail() {
        when(userRepository.findByEmail(any())).thenReturn(Optional.empty());

        assertThatThrownBy(() -> authService.login("nobody@gmail.com", "secret"))
                .isInstanceOf(UnauthorizedException.class);
    }

    @ParameterizedTest(name = "{1} UTF-8 bytes ({index})")
    @MethodSource("oversizedPasswords")
    void loginRejectsPasswordExceeding72Utf8Bytes(String password, int byteCount) {
        when(userRepository.findByEmail(USER.email())).thenReturn(Optional.of(USER));
        assertThat(password.getBytes(StandardCharsets.UTF_8)).hasSize(byteCount);

        assertThatThrownBy(() -> authService.login(USER.email(), password))
                .isInstanceOf(InvalidInputException.class)
                .hasMessage("Password must be at most 72 UTF-8 bytes")
                .hasMessageNotContaining(password);
        verifyNoInteractions(userRepository, passwordHasher, refreshTokenRepository, tokenIssuer);
    }

    @ParameterizedTest(name = "72 UTF-8 bytes ({index})")
    @MethodSource("passwordsAtUtf8Limit")
    void loginPassesPasswordAt72Utf8BytesToHasher(String password) {
        User user = USER.withPasswordHash("hashed:" + password);
        when(userRepository.findByEmail(user.email())).thenReturn(Optional.of(user));
        assertThat(password.getBytes(StandardCharsets.UTF_8)).hasSize(72);

        AuthTokens tokens = authService.login(user.email(), password);

        verify(passwordHasher).matches(password, user.passwordHash());
        verify(tokenIssuer).issueAccessToken(user);
        verify(refreshTokenRepository).save(any());
        assertThat(tokens.accessToken()).isEqualTo("access-for-" + user.username());
    }

    // ---- refresh ----

    @Test
    void refreshRevokesOldTokenAndIssuesNewOne() {
        RefreshToken stored = storedToken("old-token", NOW.plusSeconds(60), false);
        when(userRepository.findById(USER.id())).thenReturn(Optional.of(USER));
        when(refreshTokenRepository.revokeIfActive(stored.id())).thenReturn(true);

        AuthTokens tokens = authService.refresh("old-token");

        assertThat(tokens.refreshToken()).isNotEqualTo("old-token");
        ArgumentCaptor<RefreshToken> saved = ArgumentCaptor.forClass(RefreshToken.class);
        verify(refreshTokenRepository).revokeIfActive(stored.id());
        verify(refreshTokenRepository).save(saved.capture());
        assertThat(saved.getValue().id()).isNotEqualTo(stored.id());
        assertThat(saved.getValue().familyId()).isEqualTo(stored.familyId());
        assertThat(saved.getValue().tokenHash()).isEqualTo(AuthService.hash(tokens.refreshToken()));
        assertThat(saved.getValue().revoked()).isFalse();
    }

    @Test
    void refreshRevokesAndSavesInsideOneTransaction() {
        RefreshToken stored = storedToken("old-token", NOW.plusSeconds(60), false);
        when(userRepository.findById(USER.id())).thenReturn(Optional.of(USER));
        when(refreshTokenRepository.revokeIfActive(stored.id())).thenAnswer(call -> {
            assertThat(insideTransaction).isTrue();
            return true;
        });

        authService.refresh("old-token");

        assertThat(transactionsStarted).isEqualTo(1);
        assertThat(refreshTokenSavedInsideTransaction).containsExactly(true);
    }

    @Test
    void loginDoesNotNeedTransaction() {
        when(userRepository.findByEmail("uet@gmail.com")).thenReturn(Optional.of(USER));

        authService.login("uet@gmail.com", "secret");

        assertThat(transactionsStarted).isZero(); // chỉ ghi một lần
    }

    @Test
    void refreshRevokesFamilyBeforeRejectingRevokedToken() {
        RefreshToken stored = storedToken("old-token", NOW.plusSeconds(60), true);

        assertThatThrownBy(() -> authService.refresh("old-token"))
                .isInstanceOf(UnauthorizedException.class);
        verify(refreshTokenRepository).revokeAllByFamilyId(stored.familyId());
        verify(refreshTokenRepository, never()).save(any());
    }

    @Test
    void refreshRevokesFamilyWithoutIssuingTokensWhenConditionalUpdateLoses() {
        RefreshToken stored = storedToken("old-token", NOW.plusSeconds(60), false);
        when(refreshTokenRepository.revokeIfActive(stored.id())).thenReturn(false);

        assertThatThrownBy(() -> authService.refresh("old-token"))
                .isInstanceOf(UnauthorizedException.class);
        verify(refreshTokenRepository).revokeAllByFamilyId(stored.familyId());
        verify(refreshTokenRepository, never()).save(any());
        verifyNoInteractions(tokenIssuer);
    }

    @Test
    void refreshRejectsExpiredToken() {
        storedToken("old-token", NOW.minusSeconds(1), false);

        assertThatThrownBy(() -> authService.refresh("old-token"))
                .isInstanceOf(UnauthorizedException.class);
        verify(refreshTokenRepository, never()).revokeAllByFamilyId(any());
    }

    @Test
    void refreshRejectsUnknownToken() {
        when(refreshTokenRepository.findByTokenHashForFamilyUpdate(any())).thenReturn(Optional.empty());

        assertThatThrownBy(() -> authService.refresh("made-up"))
                .isInstanceOf(UnauthorizedException.class);
    }

    // ---- logout ----

    @Test
    void logoutRevokesOwnTokenFamily() {
        RefreshToken stored = storedToken("my-token", NOW.plusSeconds(60), false);

        authService.logout(USER.id(), "my-token");

        verify(refreshTokenRepository).revokeAllByFamilyId(stored.familyId());
    }

    @Test
    void logoutIgnoresTokenOfAnotherUser() {
        storedToken("my-token", NOW.plusSeconds(60), false);

        authService.logout(UUID.randomUUID(), "my-token");

        verify(refreshTokenRepository, never()).revokeAllByFamilyId(any());
    }

    @Test
    void logoutWithUnknownTokenDoesNothing() {
        when(refreshTokenRepository.findByTokenHashForFamilyUpdate(any())).thenReturn(Optional.empty());

        authService.logout(USER.id(), "made-up");

        verify(refreshTokenRepository, never()).revokeAllByFamilyId(any());
    }

    private static Stream<Arguments> oversizedPasswords() {
        return Stream.of(
                Arguments.of("a".repeat(73), 73),
                Arguments.of("\u1EC7".repeat(24) + "a", 73),
                Arguments.of("\u1EC7".repeat(25), 75),
                Arguments.of("\uD83D\uDE00".repeat(19), 76));
    }

    private static Stream<String> passwordsAtUtf8Limit() {
        return Stream.of("a".repeat(72), "\u1EC7".repeat(24), "\uD83D\uDE00".repeat(18),
                " " + "e\u0323\u0302".repeat(14) + "a");
    }

    private RefreshToken storedToken(String rawToken, Instant expiresAt, boolean revoked) {
        RefreshToken token = new RefreshToken(UUID.randomUUID(), USER.id(), UUID.randomUUID(), AuthService.hash(rawToken),
                expiresAt, revoked);
        when(refreshTokenRepository.findByTokenHashForFamilyUpdate(AuthService.hash(rawToken))).thenReturn(Optional.of(token));
        return token;
    }
}
