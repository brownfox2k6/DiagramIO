package com.diagramio.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.diagramio.domain.FeatureFlags;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.boot.autoconfigure.web.ServerProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.web.server.Compression;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;

class FeatureConfigTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withInitializer(FeatureConfigTest::removeProcessPropertySources)
            .withUserConfiguration(FeatureConfig.class, ServerPropertiesConfiguration.class);

    @Test
    void defaults_disableAllPhase2FlagsToMatchBaselineC0() {
        contextRunner
                .withInitializer(new ConfigDataApplicationContextInitializer())
                .run(context -> {
                    assertThat(context).hasSingleBean(FeatureFlags.class);
                    assertThat(context).hasSingleBean(FeatureProperties.class);
                    FeatureFlags flags = context.getBean(FeatureFlags.class);
                    assertThat(flags).isEqualTo(FeatureFlags.allDisabled());

                    Compression compression = context.getBean(ServerProperties.class).getCompression();
                    assertThat(compression.getEnabled()).isFalse();
                    assertThat(compression.getMinResponseSize().toBytes()).isEqualTo(2048);
                    assertThat(compression.getMimeTypes())
                            .containsExactlyInAnyOrder("application/json", "application/problem+json");
                });
    }

    @ParameterizedTest(name = "{0} resolves to gzip={1}")
    @MethodSource("gzipEnvOverrideCases")
    void gzipEnvOverrides_keepFeatureFlagAndServerCompressionInSync(Map<String, Object> variables,
                                                                    boolean expectedEnabled) {
        withGzipEnvironment(variables).run(context -> {
            FeatureFlags flags = context.getBean(FeatureFlags.class);
            Compression compression = context.getBean(ServerProperties.class).getCompression();
            assertThat(flags.gzip()).isEqualTo(expectedEnabled);
            assertThat(compression.getEnabled()).isEqualTo(expectedEnabled);
            assertThat(countEnabledFlags(flags)).isEqualTo(expectedEnabled ? 1 : 0);
        });
    }

    @Test
    void gzipMinResponseSize_canBeConfiguredInBytes() {
        withGzipEnvironment(Map.of("GZIP_MIN_RESPONSE_SIZE", "4096B")).run(context -> {
            Compression compression = context.getBean(ServerProperties.class).getCompression();
            assertThat(compression.getMinResponseSize().toBytes()).isEqualTo(4096);
        });
    }

    private ApplicationContextRunner withGzipEnvironment(Map<String, Object> variables) {
        return contextRunner.withInitializer(context -> {
            context.getEnvironment().getPropertySources().addFirst(new SystemEnvironmentPropertySource(
                    StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, variables));
            new ConfigDataApplicationContextInitializer().initialize(context);
        });
    }

    private static Stream<Arguments> gzipEnvOverrideCases() {
        return Stream.of(
                Arguments.of(Map.of("FEATURE_GZIP", "true"), true),
                Arguments.of(Map.of("FEATURE_GZIP", "false"), false),
                Arguments.of(Map.of("DIAGRAMIO_FEATURES_GZIP", "true"), true),
                Arguments.of(Map.of("FEATURE_GZIP", "true", "DIAGRAMIO_FEATURES_GZIP", "false"), false),
                Arguments.of(Map.of("FEATURE_GZIP", "false", "DIAGRAMIO_FEATURES_GZIP", "true"), true)
        );
    }

    @ParameterizedTest(name = "{0} enables only its flag")
    @MethodSource("envOverrideCases")
    void envVarOverrides_enableEachFlagIndependently(String envVarName, Function<FeatureFlags, Boolean> getter) {
        contextRunner
                .withInitializer(context -> {
                    context.getEnvironment().getPropertySources().addFirst(
                            new SystemEnvironmentPropertySource("testEnv", Map.of(envVarName, "true")));
                    new ConfigDataApplicationContextInitializer().initialize(context);
                })
                .run(context -> {
                    FeatureFlags flags = context.getBean(FeatureFlags.class);
                    assertThat(getter.apply(flags)).isTrue();
                    assertThat(countEnabledFlags(flags)).isEqualTo(1);
                });
    }

    @ParameterizedTest(name = "{0}=false disables a previously enabled flag")
    @MethodSource("envOverrideCases")
    void envVarOverrides_disableFlagWhenPreviouslyEnabled(
            String envVarName, Function<FeatureFlags, Boolean> getter) {
        if (envVarName.startsWith("DIAGRAMIO_FEATURES_")) {
            contextRunner
                    .withPropertyValues(
                            "diagramio.features.list-projection=true",
                            "diagramio.features.read-cache=true",
                            "diagramio.features.share-token-cache=true",
                            "diagramio.features.etag=true",
                            "diagramio.features.gzip=true",
                            "diagramio.features.rate-limiting=true",
                            "diagramio.features.bcrypt-bulkhead=true",
                            "diagramio.features.write-optimization=true")
                    .withInitializer(context -> context.getEnvironment().getPropertySources().addFirst(
                            new SystemEnvironmentPropertySource("testEnv", Map.of(envVarName, "false"))))
                    .run(context -> {
                        FeatureFlags flags = context.getBean(FeatureFlags.class);
                        assertThat(getter.apply(flags)).isFalse();
                        assertThat(countEnabledFlags(flags)).isEqualTo(7);
                    });
        } else {
            contextRunner
                    .withInitializer(context -> {
                        context.getEnvironment().getPropertySources().addLast(
                                new SystemEnvironmentPropertySource("baseEnv", Map.of(
                                        "FEATURE_LIST_PROJECTION", "true",
                                        "FEATURE_READ_CACHE", "true",
                                        "FEATURE_SHARE_TOKEN_CACHE", "true",
                                        "FEATURE_ETAG", "true",
                                        "FEATURE_GZIP", "true",
                                        "FEATURE_RATE_LIMITING", "true",
                                        "FEATURE_BCRYPT_BULKHEAD", "true",
                                        "FEATURE_WRITE_OPTIMIZATION", "true")));
                        context.getEnvironment().getPropertySources().addFirst(
                                new SystemEnvironmentPropertySource("testEnv", Map.of(envVarName, "false")));
                        new ConfigDataApplicationContextInitializer().initialize(context);
                    })
                    .run(context -> {
                        FeatureFlags flags = context.getBean(FeatureFlags.class);
                        assertThat(getter.apply(flags)).isFalse();
                        assertThat(countEnabledFlags(flags)).isEqualTo(7);
                    });
        }
    }

    private static Stream<Arguments> envOverrideCases() {
        return Stream.of(
                Arguments.of("DIAGRAMIO_FEATURES_LIST_PROJECTION", (Function<FeatureFlags, Boolean>) FeatureFlags::listProjection),
                Arguments.of("DIAGRAMIO_FEATURES_READ_CACHE", (Function<FeatureFlags, Boolean>) FeatureFlags::readCache),
                Arguments.of("DIAGRAMIO_FEATURES_SHARE_TOKEN_CACHE", (Function<FeatureFlags, Boolean>) FeatureFlags::shareTokenCache),
                Arguments.of("DIAGRAMIO_FEATURES_ETAG", (Function<FeatureFlags, Boolean>) FeatureFlags::etag),
                Arguments.of("DIAGRAMIO_FEATURES_GZIP", (Function<FeatureFlags, Boolean>) FeatureFlags::gzip),
                Arguments.of("DIAGRAMIO_FEATURES_RATE_LIMITING", (Function<FeatureFlags, Boolean>) FeatureFlags::rateLimiting),
                Arguments.of("DIAGRAMIO_FEATURES_BCRYPT_BULKHEAD", (Function<FeatureFlags, Boolean>) FeatureFlags::bcryptBulkhead),
                Arguments.of("DIAGRAMIO_FEATURES_WRITE_OPTIMIZATION", (Function<FeatureFlags, Boolean>) FeatureFlags::writeOptimization),
                Arguments.of("FEATURE_LIST_PROJECTION", (Function<FeatureFlags, Boolean>) FeatureFlags::listProjection),
                Arguments.of("FEATURE_READ_CACHE", (Function<FeatureFlags, Boolean>) FeatureFlags::readCache),
                Arguments.of("FEATURE_SHARE_TOKEN_CACHE", (Function<FeatureFlags, Boolean>) FeatureFlags::shareTokenCache),
                Arguments.of("FEATURE_ETAG", (Function<FeatureFlags, Boolean>) FeatureFlags::etag),
                Arguments.of("FEATURE_GZIP", (Function<FeatureFlags, Boolean>) FeatureFlags::gzip),
                Arguments.of("FEATURE_RATE_LIMITING", (Function<FeatureFlags, Boolean>) FeatureFlags::rateLimiting),
                Arguments.of("FEATURE_BCRYPT_BULKHEAD", (Function<FeatureFlags, Boolean>) FeatureFlags::bcryptBulkhead),
                Arguments.of("FEATURE_WRITE_OPTIMIZATION", (Function<FeatureFlags, Boolean>) FeatureFlags::writeOptimization)
        );
    }

    private static int countEnabledFlags(FeatureFlags flags) {
        int count = 0;
        if (flags.listProjection()) count++;
        if (flags.readCache()) count++;
        if (flags.shareTokenCache()) count++;
        if (flags.etag()) count++;
        if (flags.gzip()) count++;
        if (flags.rateLimiting()) count++;
        if (flags.bcryptBulkhead()) count++;
        if (flags.writeOptimization()) count++;
        return count;
    }

    private static void removeProcessPropertySources(ConfigurableApplicationContext context) {
        context.getEnvironment().getPropertySources().remove("systemProperties");
        context.getEnvironment().getPropertySources().remove("systemEnvironment");
    }

    @TestConfiguration(proxyBeanMethods = false)
    @EnableConfigurationProperties(ServerProperties.class)
    static class ServerPropertiesConfiguration {
    }
}
