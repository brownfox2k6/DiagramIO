package com.diagramio.api.validation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.diagramio.domain.auth.PasswordPolicy;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import jakarta.validation.constraints.NotBlank;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class MaxUtf8BytesValidatorTest {

    private static MaxUtf8BytesValidator byteValidator;
    private static ValidatorFactory validatorFactory;
    private static Validator validator;

    @BeforeAll
    static void setUpValidators() {
        byteValidator = new MaxUtf8BytesValidator();
        byteValidator.initialize(Password.class.getRecordComponents()[0].getAnnotation(MaxUtf8Bytes.class));
        validatorFactory = Validation.buildDefaultValidatorFactory();
        validator = validatorFactory.getValidator();
    }

    @AfterAll
    static void closeValidatorFactory() {
        validatorFactory.close();
    }

    @Test
    void acceptsNullForByteLimit() {
        assertThat(byteValidator.isValid(null, null)).isTrue();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("passwordByteLimits")
    void checksUtf8ByteLimit(String description, String value, int byteLength, boolean valid) {
        assertThat(value.getBytes(StandardCharsets.UTF_8)).hasSize(byteLength);
        assertThat(byteValidator.isValid(value, null)).isEqualTo(valid);
    }

    static Stream<Arguments> passwordByteLimits() {
        return Stream.of(
                arguments("empty", "", 0, true),
                arguments("short blank", "   ", 3, true),
                arguments("ASCII below limit", "a".repeat(71), 71, true),
                arguments("ASCII at limit", "a".repeat(72), 72, true),
                arguments("ASCII over limit", "a".repeat(73), 73, false),
                arguments("Vietnamese at limit", "\u1EC7".repeat(24), 72, true),
                arguments("Vietnamese plus ASCII over limit", "\u1EC7".repeat(24) + "a", 73, false),
                arguments("Vietnamese over limit", "\u1EC7".repeat(25), 75, false),
                arguments("emoji at limit", "\uD83D\uDE00".repeat(18), 72, true),
                arguments("emoji plus ASCII over limit", "\uD83D\uDE00".repeat(18) + "a", 73, false),
                arguments("emoji over limit", "\uD83D\uDE00".repeat(19), 76, false),
                arguments("blank over limit", " ".repeat(73), 73, false));
    }

    @Test
    void recordAcceptsPasswordAt72Bytes() {
        assertThat(validator.validate(new Password("\u1EC7".repeat(24)))).isEmpty();
    }

    @Test
    void recordReportsInterpolatedMessageForPasswordOver72Bytes() {
        String password = "\u1EC7".repeat(24) + "a";
        assertByteLimitViolation(validator.validate(new Password(password)), "must be at most 72 UTF-8 bytes", password);
    }

    @ParameterizedTest
    @ValueSource(strings = {"abcd", "\uD83D\uDE00"})
    void recordAcceptsPasswordAtCustomLimit(String password) {
        assertThat(password.getBytes(StandardCharsets.UTF_8)).hasSize(4);
        assertThat(validator.validate(new ShortLimitPassword(password))).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"abcde", "\uD83D\uDE00a"})
    void recordReportsInterpolatedMessageForPasswordOverCustomLimit(String password) {
        assertThat(password.getBytes(StandardCharsets.UTF_8)).hasSize(5);
        assertByteLimitViolation(validator.validate(new ShortLimitPassword(password)),
                "must be at most 4 UTF-8 bytes", password);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   "})
    void notBlankRejectsMissingOrBlankPassword(String password) {
        assertThat(validator.validate(new RequiredPassword(password))).singleElement().satisfies(violation -> {
            assertThat(violation.getPropertyPath().toString()).isEqualTo("password");
            assertThat(violation.getConstraintDescriptor().getAnnotation().annotationType()).isEqualTo(NotBlank.class);
        });
    }

    @Test
    void acceptsShortNonBlankPassword() {
        assertThat(validator.validate(new RequiredPassword("a"))).isEmpty();
    }

    private static void assertByteLimitViolation(Set<? extends ConstraintViolation<?>> violations,
                                                 String message, String password) {
        assertThat(violations).singleElement().satisfies(violation -> {
            assertThat(violation.getPropertyPath().toString()).isEqualTo("password");
            assertThat(violation.getMessage()).isEqualTo(message).doesNotContain(password);
        });
    }

    private record Password(@MaxUtf8Bytes(PasswordPolicy.MAX_UTF8_BYTES) String password) {
    }

    private record ShortLimitPassword(@MaxUtf8Bytes(4) String password) {
    }

    private record RequiredPassword(@NotBlank @MaxUtf8Bytes(PasswordPolicy.MAX_UTF8_BYTES) String password) {
    }
}
