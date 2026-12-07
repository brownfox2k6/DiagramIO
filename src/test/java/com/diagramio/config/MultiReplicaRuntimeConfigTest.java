package com.diagramio.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.actuate.autoconfigure.security.servlet.ManagementWebSecurityAutoConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration;
import org.springframework.boot.autoconfigure.data.redis.RedisRepositoriesAutoConfiguration;
import org.springframework.boot.autoconfigure.flyway.FlywayAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.autoconfigure.orm.jpa.HibernateJpaAutoConfiguration;
import org.springframework.boot.autoconfigure.security.servlet.SecurityAutoConfiguration;
import org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration;
import org.springframework.boot.autoconfigure.web.ServerProperties;
import org.springframework.boot.web.server.Shutdown;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

class MultiReplicaRuntimeConfigTest {

    @Test
    void applicationYamlDefinesGracefulShutdownAndHikariPoolDefaults() {
        YamlPropertiesFactoryBean yaml = new YamlPropertiesFactoryBean();
        yaml.setResources(new ClassPathResource("application.yml"));
        Properties props = yaml.getObject();

        assertThat(props).isNotNull();
        assertThat(props.getProperty("server.shutdown")).isEqualTo("graceful");
        assertThat(props.getProperty("spring.lifecycle.timeout-per-shutdown-phase"))
                .isEqualTo("${SHUTDOWN_TIMEOUT:30s}");
        assertThat(props.getProperty("spring.datasource.hikari.maximum-pool-size"))
                .isEqualTo("${HIKARI_MAX_POOL_SIZE:15}");
        assertThat(props.getProperty("spring.datasource.hikari.minimum-idle"))
                .isEqualTo("${HIKARI_MIN_IDLE:5}");
        assertThat(props.getProperty("spring.datasource.hikari.connection-timeout"))
                .isEqualTo("${HIKARI_CONNECTION_TIMEOUT_MS:5000}");
        assertThat(props.getProperty("spring.datasource.hikari.max-lifetime"))
                .isEqualTo("${HIKARI_MAX_LIFETIME_MS:1800000}");
        assertThat(props.getProperty("spring.datasource.hikari.idle-timeout"))
                .isEqualTo("${HIKARI_IDLE_TIMEOUT_MS:600000}");
    }

    @Test
    void gracefulShutdownAllowsInFlightRequestToFinishWith200BeforeContextCloses() throws Exception {
        SpringApplication app = new SpringApplication(GracefulShutdownApp.class);
        app.setDefaultProperties(Map.of(
                "server.port", "0",
                "spring.flyway.enabled", "false",
                "management.health.redis.enabled", "false",
                "management.endpoint.health.validate-group-membership", "false",
                "spring.main.banner-mode", "off"));

        ConfigurableApplicationContext context = app.run();
        try {
            ServerProperties serverProperties = context.getBean(ServerProperties.class);
            assertThat(serverProperties.getShutdown()).isEqualTo(Shutdown.GRACEFUL);

            int port = ((ServletWebServerApplicationContext) context).getWebServer().getPort();
            SlowEndpointController controller = context.getBean(SlowEndpointController.class);

            HttpClient client = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(5))
                    .build();
            HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/_test/slow"))
                    .timeout(Duration.ofSeconds(10))
                    .GET()
                    .build();

            CompletableFuture<HttpResponse<String>> responseFuture =
                    client.sendAsync(request, HttpResponse.BodyHandlers.ofString());

            assertThat(controller.entered.await(5, TimeUnit.SECONDS)).isTrue();

            CompletableFuture<Void> closeFuture = CompletableFuture.runAsync(context::close);
            Thread.sleep(150);
            assertThat(closeFuture.isDone()).isFalse();

            controller.release.countDown();

            HttpResponse<String> response = responseFuture.get(5, TimeUnit.SECONDS);
            assertThat(response.statusCode()).isEqualTo(200);
            assertThat(response.body()).isEqualTo("completed");

            closeFuture.get(5, TimeUnit.SECONDS);
        } finally {
            if (context.isActive()) {
                context.close();
            }
        }
    }

    @Configuration
    @EnableAutoConfiguration(exclude = {
            DataSourceAutoConfiguration.class,
            HibernateJpaAutoConfiguration.class,
            FlywayAutoConfiguration.class,
            RedisAutoConfiguration.class,
            RedisRepositoriesAutoConfiguration.class,
            SecurityAutoConfiguration.class,
            ManagementWebSecurityAutoConfiguration.class,
            UserDetailsServiceAutoConfiguration.class
    })
    static class GracefulShutdownApp {
        @Bean
        SlowEndpointController slowEndpointController() {
            return new SlowEndpointController();
        }
    }

    @RestController
    static class SlowEndpointController {
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);

        @GetMapping("/_test/slow")
        String slow() throws InterruptedException {
            entered.countDown();
            if (!release.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Release latch timed out");
            }
            return "completed";
        }
    }
}
