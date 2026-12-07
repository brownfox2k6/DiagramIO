package com.diagramio.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.boot.Banner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;

@ExtendWith(OutputCaptureExtension.class)
class StartupSecretValidatorTest {
    private static final String VALID_SECRET = "é".repeat(16);
    private static final String DATABASE_PASSWORD = "production-test-database-credential";

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidProductionSettings")
    void productionRejectsInvalidSettingsWithoutExposingValues(
            String description, String variable, String value, String expectedMessage, CapturedOutput output) {
        Map<String, Object> vars = productionVariables();
        if (value == null) {
            vars.remove(variable);
        } else {
            vars.put(variable, value);
        }

        Throwable error = catchThrowable(() -> {
            try (var ignored = start(vars)) {
                // Close the context if startup unexpectedly succeeds.
            }
        });

        assertThat(error).isNotNull().hasStackTraceContaining(expectedMessage);
        assertThat(output.getAll().contains(VALID_SECRET) || output.getAll().contains(DATABASE_PASSWORD))
                .as("configured credentials are absent from startup logs").isFalse();
        if (value != null && !value.isBlank()) {
            assertThat(output.getAll().contains(value)).as("rejected value is absent from startup logs").isFalse();
        }
    }

    @Test
    void productionStartsWithASecretOfExactly32Utf8Bytes() {
        try (var context = start(productionVariables())) {
            assertThat(context.isActive()).isTrue();
            assertThat(context.getEnvironment().getProperty("jwt.secret")).isEqualTo(VALID_SECRET);
            assertThat(context.getEnvironment().getProperty("spring.datasource.username")).isEqualTo("diagramio");
            assertThat(context.getEnvironment().getProperty("spring.datasource.password")).isEqualTo(DATABASE_PASSWORD);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "default", "dev", "test"})
    void localProfilesRetainTheDevelopmentDefaults(String profile) {
        Map<String, Object> vars = profile.isEmpty() ? Map.of() : Map.of("SPRING_PROFILES_ACTIVE", profile);
        try (var context = start(vars)) {
            assertThat(context.isActive()).isTrue();
            assertThat(context.getEnvironment().getProperty("jwt.secret"))
                    .isEqualTo("dev-only-secret-please-change-it-32chars");
            assertThat(context.getEnvironment().getProperty("spring.datasource.password")).isEqualTo("secretpassword");
        }
    }

    @Test
    void addingDevToProdDoesNotRestoreDevelopmentCredentials() {
        Map<String, Object> vars = productionVariables();
        vars.put("SPRING_PROFILES_ACTIVE", "prod,dev");
        vars.remove("SPRING_DATASOURCE_USERNAME");
        Throwable error = catchThrowable(() -> {
            try (var ignored = start(vars)) {
                // Close the context if startup unexpectedly succeeds.
            }
        });
        assertThat(error).isNotNull().hasStackTraceContaining("SPRING_DATASOURCE_USERNAME must be configured");
    }

    static Stream<Arguments> invalidProductionSettings() throws IOException {
        var published = new Properties();
        try (var reader = Files.newBufferedReader(Path.of(".env.example"))) {
            published.load(reader);
        }
        var dev = yamlProperties(new ClassPathResource("application-dev.yml"));
        var compose = yamlProperties(new FileSystemResource("docker-compose.yml"));
        return Stream.of(
                Arguments.of("missing signing key", "JWT_SECRET", null, "JWT_SECRET must be configured"),
                Arguments.of("blank signing key", "JWT_SECRET", "  ", "JWT_SECRET must be configured"),
                Arguments.of("short signing key", "JWT_SECRET", "short-test-value", "at least 32 UTF-8 bytes"),
                Arguments.of("31-byte signing key", "JWT_SECRET", "é".repeat(15) + "x", "at least 32 UTF-8 bytes"),
                Arguments.of("development signing key", "JWT_SECRET", "dev-only-secret-please-change-it-32chars",
                        "JWT_SECRET must not use a sample value"),
                Arguments.of("template signing key", "JWT_SECRET", "replace_with_a_long_random_secret",
                        "JWT_SECRET must not use a sample value"),
                Arguments.of("unresolved signing key", "JWT_SECRET", "${missing-test-variable}-test-secret",
                        "JWT_SECRET could not be resolved"),
                Arguments.of("sample database password", "SPRING_DATASOURCE_PASSWORD", "secretpassword",
                        "SPRING_DATASOURCE_PASSWORD must not use a sample value"),
                Arguments.of("blank database password", "SPRING_DATASOURCE_PASSWORD", " ",
                        "SPRING_DATASOURCE_PASSWORD must be configured"),
                Arguments.of("missing database password", "SPRING_DATASOURCE_PASSWORD", null,
                        "SPRING_DATASOURCE_PASSWORD must be configured"),
                Arguments.of("missing database user", "SPRING_DATASOURCE_USERNAME", null,
                        "SPRING_DATASOURCE_USERNAME must be configured"),
                Arguments.of("sample Hikari password", "SPRING_DATASOURCE_HIKARI_PASSWORD", "secretpassword",
                        "SPRING_DATASOURCE_HIKARI_PASSWORD must not use a sample value"),
                Arguments.of("blank Hikari password", "SPRING_DATASOURCE_HIKARI_PASSWORD", " ",
                        "SPRING_DATASOURCE_HIKARI_PASSWORD must be configured"),
                Arguments.of("blank Hikari user", "SPRING_DATASOURCE_HIKARI_USERNAME", " ",
                        "SPRING_DATASOURCE_HIKARI_USERNAME must be configured"),
                Arguments.of("shipped local JWT", "JWT_SECRET", fallback(dev, "jwt.secret"),
                        "JWT_SECRET must not use a sample value"),
                Arguments.of("shipped local password", "SPRING_DATASOURCE_PASSWORD",
                        dev.getProperty("spring.datasource.password"),
                        "SPRING_DATASOURCE_PASSWORD must not use a sample value"),
                Arguments.of("shipped Compose JWT", "JWT_SECRET", fallback(compose, "services.app.environment.JWT_SECRET"),
                        "JWT_SECRET must not use a sample value"),
                Arguments.of("shipped Compose password", "SPRING_DATASOURCE_PASSWORD",
                        fallback(compose, "services.postgres.environment.POSTGRES_PASSWORD"),
                        "SPRING_DATASOURCE_PASSWORD must not use a sample value"),
                Arguments.of("shipped env template JWT", "JWT_SECRET", published.getProperty("JWT_SECRET"),
                        "JWT_SECRET must not use a sample value"),
                Arguments.of("shipped env template password", "SPRING_DATASOURCE_PASSWORD",
                        published.getProperty("POSTGRES_PASSWORD"),
                        "SPRING_DATASOURCE_PASSWORD must not use a sample value"));
    }

    private static Properties yamlProperties(Resource resource) {
        var yaml = new YamlPropertiesFactoryBean();
        yaml.setResources(resource);
        return yaml.getObject();
    }

    private static String fallback(Properties properties, String key) {
        var match = Pattern.compile("^\\$\\{[^:]+:-?([^}]+)}$").matcher(properties.getProperty(key));
        assertThat(match.matches()).as("sample fallback for %s", key).isTrue();
        return match.group(1);
    }

    private static Map<String, Object> productionVariables() {
        return new HashMap<>(Map.of(
                "SPRING_PROFILES_ACTIVE", "prod",
                "JWT_SECRET", VALID_SECRET,
                "SPRING_DATASOURCE_USERNAME", "diagramio",
                "SPRING_DATASOURCE_PASSWORD", DATABASE_PASSWORD));
    }

    private static ConfigurableApplicationContext start(Map<String, Object> vars) {
        var environment = new StandardEnvironment();
        environment.getPropertySources().replace(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                new SystemEnvironmentPropertySource(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, vars));
        environment.getPropertySources().remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
        var app = new SpringApplication(StartupConfiguration.class);
        app.setEnvironment(environment);
        app.setWebApplicationType(WebApplicationType.NONE);
        app.setBannerMode(Banner.Mode.OFF);
        app.setLogStartupInfo(false);
        return app.run();
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class StartupConfiguration {
    }
}
