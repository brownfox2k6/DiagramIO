package com.diagramio.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import com.diagramio.DiagramioApplication;
import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.DriverManager;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.web.context.WebServerApplicationContext;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers(disabledWithoutDocker = true)
@ExtendWith(OutputCaptureExtension.class)
class RefreshTokenFamilyMigrationTest {
    @Container
    static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15-alpine")
            .withPassword(UUID.randomUUID().toString());

    @Test
    void upgradedTokensKeepTheirStatusAndCanRotateWithinTheirBackfilledFamily(CapturedOutput output) throws Exception {
        var config = Flyway.configure().dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        config.target("5").load().migrate();
        String legacyToken = UUID.randomUUID().toString();
        String legacyHash = HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(legacyToken.getBytes(StandardCharsets.UTF_8)));
        try (var connection = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(),
                postgres.getPassword()); var sql = connection.createStatement();
                var seed = connection.prepareStatement("""
                    INSERT INTO refresh_tokens (user_id, token_hash, expires_at, revoked)
                    VALUES ('11111111-1111-1111-1111-111111111111', ?, now() + interval '1 day', false),
                           ('11111111-1111-1111-1111-111111111111', repeat('b', 64), now() - interval '1 day', true)
                    """)) {
            seed.setString(1, legacyHash);
            seed.executeUpdate();
            config.target("latest").load().migrate();
            try (var tokens = sql.executeQuery("""
                    SELECT family_id = id AS backfilled, revoked, expires_at > now() AS unexpired
                    FROM refresh_tokens ORDER BY revoked
                    """)) {
                assertThat(tokens.next()).isTrue();
                assertThat(tokens.getBoolean("backfilled")).isTrue();
                assertThat(tokens.getBoolean("revoked")).isFalse();
                assertThat(tokens.getBoolean("unexpired")).isTrue();
                assertThat(tokens.next()).isTrue();
                assertThat(tokens.getBoolean("backfilled")).isTrue();
                assertThat(tokens.getBoolean("revoked")).isTrue();
                assertThat(tokens.getBoolean("unexpired")).isFalse();
                assertThat(tokens.next()).isFalse();
            }
            try (var schema = sql.executeQuery("""
                    SELECT is_nullable, to_regclass('public.idx_refresh_tokens_family') IS NOT NULL AS indexed
                    FROM information_schema.columns
                    WHERE table_schema = 'public' AND table_name = 'refresh_tokens' AND column_name = 'family_id'
                    """)) {
                assertThat(schema.next()).isTrue();
                assertThat(schema.getString("is_nullable")).isEqualTo("NO");
                assertThat(schema.getBoolean("indexed")).isTrue();
            }
        }

        byte[] signingKey = new byte[32];
        new SecureRandom().nextBytes(signingKey);
        String jwtSecret = HexFormat.of().formatHex(signingKey);
        try (var app = new SpringApplicationBuilder(DiagramioApplication.class).run(
                "--spring.profiles.active=prod",
                "--jwt.secret=" + jwtSecret,
                "--server.address=127.0.0.1",
                "--server.port=0",
                "--spring.datasource.url=" + postgres.getJdbcUrl(),
                "--spring.datasource.username=" + postgres.getUsername(),
                "--spring.datasource.password=" + postgres.getPassword(),
                "--spring.jpa.hibernate.ddl-auto=validate")) {
            assertThat(output.getAll().contains(jwtSecret) || output.getAll().contains(postgres.getPassword()))
                    .as("production startup logs do not disclose credentials").isFalse();
            int port = ((WebServerApplicationContext) app).getWebServer().getPort();
            var client = new TestRestTemplate();
            String url = "http://127.0.0.1:" + port + "/api/v1/auth/refresh-token";
            var rotated = client.postForEntity(url, Map.of("refreshToken", legacyToken), JsonNode.class);
            assertThat(rotated.getStatusCode().value()).isEqualTo(200);
            assertThat(rotated.getBody()).isNotNull();
            String successor = rotated.getBody().path("refreshToken").asText();
            assertThat(successor).isNotBlank().isNotEqualTo(legacyToken);
            assertThat(client.postForEntity(url, Map.of("refreshToken", legacyToken), JsonNode.class)
                    .getStatusCode().value()).isEqualTo(401);
            assertThat(client.postForEntity(url, Map.of("refreshToken", successor), JsonNode.class)
                    .getStatusCode().value()).isEqualTo(401);
        }
    }
}
