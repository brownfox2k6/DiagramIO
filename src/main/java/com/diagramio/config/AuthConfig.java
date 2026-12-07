package com.diagramio.config;

import com.diagramio.domain.FeatureFlags;
import com.diagramio.domain.TransactionRunner;
import com.diagramio.domain.auth.AuthService;
import com.diagramio.domain.auth.PasswordHasher;
import com.diagramio.domain.auth.RefreshTokenRepository;
import com.diagramio.domain.auth.TokenIssuer;
import com.diagramio.domain.user.UserRepository;
import com.diagramio.domain.user.UserService;
import com.diagramio.infrastructure.security.BCryptPasswordHasher;
import com.diagramio.infrastructure.security.BulkheadPasswordHasher;
import com.diagramio.infrastructure.security.JwtProperties;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

/** Lắp ghép phần xác thực và tài khoản người dùng. */
@Configuration
@EnableConfigurationProperties(JwtProperties.class)
public class AuthConfig {

    @Bean
    public BCryptPasswordEncoder bcryptPasswordEncoder() {
        return new BCryptPasswordEncoder(10);
    }

    @Bean
    public PasswordHasher passwordHasher(BCryptPasswordEncoder encoder,
                                         FeatureFlags featureFlags,
                                         MeterRegistry meterRegistry,
                                         @Value("${diagramio.security.bcrypt.max-concurrent}") int maxConcurrent,
                                         @Value("${diagramio.security.bcrypt.max-wait-ms}") long maxWaitMs) {
        PasswordHasher hasher = new BCryptPasswordHasher(encoder);
        if (featureFlags.bcryptBulkhead()) {
            return new BulkheadPasswordHasher(hasher, maxConcurrent, maxWaitMs, meterRegistry);
        }
        return hasher;
    }

    @Bean
    public Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    public AuthService authService(UserRepository userRepository,
                                   RefreshTokenRepository refreshTokenRepository,
                                   PasswordHasher passwordHasher,
                                   TokenIssuer tokenIssuer,
                                   TransactionRunner transactionRunner,
                                   JwtProperties jwtProperties,
                                   Clock clock,
                                   FeatureFlags featureFlags,
                                   BCryptPasswordEncoder encoder) {
        Optional<String> unknownAccountHash = featureFlags.bcryptBulkhead()
                ? Optional.of(encoder.encode(UUID.randomUUID().toString()))
                : Optional.empty();
        return new AuthService(userRepository, refreshTokenRepository, passwordHasher, tokenIssuer,
                transactionRunner, Duration.ofDays(jwtProperties.refreshTokenDays()), clock, unknownAccountHash);
    }

    @Bean
    public UserService userService(UserRepository userRepository, PasswordHasher passwordHasher) {
        return new UserService(userRepository, passwordHasher);
    }
}
