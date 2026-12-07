package com.diagramio.config;

import java.nio.charset.StandardCharsets;
import java.util.Set;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;

/** Kiểm tra bí mật production sau khi nạp cấu hình và trước khi khởi tạo bean. */
public final class StartupSecretValidator implements ApplicationContextInitializer<ConfigurableApplicationContext> {
    private static final int MIN_JWT_SECRET_BYTES = 32;
    private static final Set<String> SAMPLE_JWT_SECRETS = Set.of(
            "dev-only-secret-please-change-it-32chars", "replace_with_a_long_random_secret");

    @Override
    public void initialize(ConfigurableApplicationContext context) {
        Environment env = context.getEnvironment();
        if (!env.acceptsProfiles(Profiles.of("prod"))) {
            return;
        }

        String jwtSecret = requireValue(resolve(env, "jwt.secret", "JWT_SECRET"), "JWT_SECRET");
        if (SAMPLE_JWT_SECRETS.contains(jwtSecret.strip())) {
            throw new IllegalStateException("JWT_SECRET must not use a sample value in prod");
        }
        if (jwtSecret.getBytes(StandardCharsets.UTF_8).length < MIN_JWT_SECRET_BYTES) {
            throw new IllegalStateException("JWT_SECRET must be at least 32 UTF-8 bytes in prod");
        }

        validateDatabaseCredentials(env, "spring.datasource", "SPRING_DATASOURCE", true);
        validateDatabaseCredentials(env, "spring.datasource.hikari", "SPRING_DATASOURCE_HIKARI", false);
    }

    private static void validateDatabaseCredentials(Environment env, String prefix, String variable, boolean required) {
        String passwordVariable = variable + "_PASSWORD";
        String password = resolve(env, prefix + ".password", passwordVariable);
        if (required || password != null) {
            if ("secretpassword".equals(requireValue(password, passwordVariable).strip())) {
                throw new IllegalStateException(passwordVariable + " must not use a sample value in prod");
            }
        }

        String usernameVariable = variable + "_USERNAME";
        String username = resolve(env, prefix + ".username", usernameVariable);
        if (required || username != null) {
            requireValue(username, usernameVariable);
        }
    }

    private static String resolve(Environment env, String property, String variable) {
        try {
            return env.getProperty(property);
        } catch (IllegalArgumentException ex) {
            // Lỗi phân giải placeholder có thể chứa nội dung của giá trị cấu hình.
            throw new IllegalStateException(variable + " could not be resolved in prod");
        }
    }

    private static String requireValue(String value, String variable) {
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(variable + " must be configured in prod");
        }
        return value;
    }
}
