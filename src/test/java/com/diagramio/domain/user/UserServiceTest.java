package com.diagramio.domain.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.diagramio.domain.auth.PasswordHasher;
import com.diagramio.domain.exception.InvalidInputException;
import com.diagramio.domain.exception.NotFoundException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;

class UserServiceTest {

    private static final User USER = new User(UUID.randomUUID(), "uet", "uet@gmail.com", "hashed:old-pass",
            Instant.parse("2026-01-01T00:00:00Z"));

    private UserRepository userRepository;
    private PasswordHasher passwordHasher;
    private UserService userService;

    @BeforeEach
    void setUp() {
        userRepository = mock(UserRepository.class);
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
        userService = new UserService(userRepository, passwordHasher);
    }

    @Test
    void getByIdReturnsUser() {
        when(userRepository.findById(USER.id())).thenReturn(Optional.of(USER));

        assertThat(userService.getById(USER.id())).isEqualTo(USER);
    }

    @Test
    void getByIdThrowsWhenMissing() {
        when(userRepository.findById(any())).thenReturn(Optional.empty());

        assertThatThrownBy(() -> userService.getById(UUID.randomUUID()))
                .isInstanceOf(NotFoundException.class);
    }

    @Test
    void changePasswordStoresNewHash() {
        when(userRepository.findById(USER.id())).thenReturn(Optional.of(USER));

        userService.changePassword(USER.id(), "old-pass", "new-pass");

        ArgumentCaptor<User> saved = ArgumentCaptor.forClass(User.class);
        verify(userRepository).save(saved.capture());
        assertThat(saved.getValue().passwordHash()).isEqualTo("hashed:new-pass");
        assertThat(saved.getValue().id()).isEqualTo(USER.id());
        assertThat(saved.getValue().createdAt()).isEqualTo(USER.createdAt());
    }

    @Test
    void changePasswordRejectsWrongCurrentPassword() {
        when(userRepository.findById(USER.id())).thenReturn(Optional.of(USER));

        assertThatThrownBy(() -> userService.changePassword(USER.id(), "wrong", "new-pass"))
                .isInstanceOf(InvalidInputException.class);
        verify(userRepository, never()).save(any());
    }

    @ParameterizedTest(name = "{1} UTF-8 bytes ({index})")
    @MethodSource("oversizedPasswords")
    void changePasswordRejectsCurrentPasswordExceeding72Utf8Bytes(String password, int byteCount) {
        when(userRepository.findById(USER.id())).thenReturn(Optional.of(USER));
        assertThat(password.getBytes(StandardCharsets.UTF_8)).hasSize(byteCount);

        assertThatThrownBy(() -> userService.changePassword(USER.id(), password, "new-pass"))
                .isInstanceOf(InvalidInputException.class)
                .hasMessage("Password must be at most 72 UTF-8 bytes")
                .hasMessageNotContaining(password);
        verifyNoInteractions(userRepository, passwordHasher);
    }

    @ParameterizedTest(name = "{1} UTF-8 bytes ({index})")
    @MethodSource("oversizedPasswords")
    void changePasswordRejectsNewPasswordExceeding72Utf8Bytes(String password, int byteCount) {
        when(userRepository.findById(USER.id())).thenReturn(Optional.of(USER));
        assertThat(password.getBytes(StandardCharsets.UTF_8)).hasSize(byteCount);

        assertThatThrownBy(() -> userService.changePassword(USER.id(), "old-pass", password))
                .isInstanceOf(InvalidInputException.class)
                .hasMessage("Password must be at most 72 UTF-8 bytes")
                .hasMessageNotContaining(password);
        verifyNoInteractions(userRepository, passwordHasher);
    }

    @Test
    void changePasswordRejectsBothPasswordsExceeding72Utf8Bytes() {
        String currentPassword = "a".repeat(73);
        String newPassword = "\u1EC7".repeat(24) + "a";
        when(userRepository.findById(USER.id())).thenReturn(Optional.of(USER));
        assertThat(currentPassword.getBytes(StandardCharsets.UTF_8)).hasSize(73);
        assertThat(newPassword.getBytes(StandardCharsets.UTF_8)).hasSize(73);

        assertThatThrownBy(() -> userService.changePassword(USER.id(), currentPassword, newPassword))
                .isInstanceOf(InvalidInputException.class)
                .hasMessage("Password must be at most 72 UTF-8 bytes")
                .hasMessageNotContaining(currentPassword)
                .hasMessageNotContaining(newPassword);
        verifyNoInteractions(userRepository, passwordHasher);
    }

    @ParameterizedTest(name = "72 UTF-8 bytes each ({index})")
    @MethodSource("passwordsAtUtf8Limit")
    void changePasswordPassesBothPasswordsAt72Utf8BytesToHasher(String currentPassword, String newPassword) {
        User user = USER.withPasswordHash("hashed:" + currentPassword);
        when(userRepository.findById(user.id())).thenReturn(Optional.of(user));
        assertThat(currentPassword.getBytes(StandardCharsets.UTF_8)).hasSize(72);
        assertThat(newPassword.getBytes(StandardCharsets.UTF_8)).hasSize(72);

        userService.changePassword(user.id(), currentPassword, newPassword);

        verify(passwordHasher).matches(currentPassword, user.passwordHash());
        verify(passwordHasher).hash(newPassword);
        verify(userRepository).save(user.withPasswordHash("hashed:" + newPassword));
    }

    private static Stream<Arguments> oversizedPasswords() {
        return Stream.of(
                Arguments.of("a".repeat(73), 73),
                Arguments.of("\u1EC7".repeat(24) + "a", 73),
                Arguments.of("\u1EC7".repeat(25), 75),
                Arguments.of("\uD83D\uDE00".repeat(19), 76));
    }

    private static Stream<Arguments> passwordsAtUtf8Limit() {
        String ascii = "a".repeat(72);
        String vietnamese = "\u1EC7".repeat(24);
        String emoji = "\uD83D\uDE00".repeat(18);
        String decomposed = "e\u0323\u0302".repeat(14);
        return Stream.of(Arguments.of(ascii, vietnamese), Arguments.of(vietnamese, emoji), Arguments.of(emoji, ascii),
                Arguments.of(" " + decomposed + "a", "a" + decomposed + " "));
    }
}
