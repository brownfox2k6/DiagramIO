package com.diagramio.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import com.zaxxer.hikari.HikariDataSource;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.web.ServerProperties;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.web.server.Shutdown;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "HIKARI_MAX_POOL_SIZE=12",
                "HIKARI_CONNECTION_TIMEOUT_MS=4000",
                "HIKARI_MAX_LIFETIME_MS=1200000",
                "HIKARI_IDLE_TIMEOUT_MS=300000",
                "SHUTDOWN_TIMEOUT=20s"
        })
class HikariPoolConfigE2eTest extends E2eTestBase {

    @Autowired
    private HikariDataSource dataSource;

    @Autowired
    private ServerProperties serverProperties;

    @Value("${spring.lifecycle.timeout-per-shutdown-phase}")
    private Duration shutdownTimeout;

    @Test
    void gracefulShutdownAndHikariPoolAreConfigurableViaEnvironmentVariables() {
        assertThat(serverProperties.getShutdown()).isEqualTo(Shutdown.GRACEFUL);
        assertThat(shutdownTimeout).isEqualTo(Duration.ofSeconds(20));

        assertThat(dataSource.getMaximumPoolSize()).isEqualTo(12);
        assertThat(dataSource.getConnectionTimeout()).isEqualTo(4000L);
        assertThat(dataSource.getMaxLifetime()).isEqualTo(1200000L);
        assertThat(dataSource.getIdleTimeout()).isEqualTo(300000L);
    }
}
