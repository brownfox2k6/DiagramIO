package com.diagramio.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.availability.AvailabilityChangeEvent;
import org.springframework.boot.availability.ReadinessState;
import org.springframework.context.ApplicationContext;
import org.springframework.core.env.Environment;

class ObservabilityE2eTest extends E2eTestBase {

    @Autowired
    private ApplicationContext applicationContext;

    @Autowired
    private Environment environment;

    @Test
    void actuatorHealthAndProbesArePublicWithoutDetails() {
        for (String endpoint : new String[] {
                "/actuator/health",
                "/actuator/health/liveness",
                "/actuator/health/readiness"
        }) {
            Res response = get(endpoint).send();
            assertStatus(response, 200);

            JsonNode body = response.json();
            assertThat(body.path("status").asText()).isEqualTo("UP");
            assertThat(body.has("application")).isFalse();
            assertThat(body.has("components")).isFalse();
            assertThat(body.has("details")).isFalse();
            assertThat(response.body()).doesNotContainIgnoringCase(
                    "password", "jwt_secret", "jdbc:postgresql", "diagram_app");
        }
    }

    @Test
    void readinessCanGoDownWhileLivenessRemainsUp() {
        try {
            AvailabilityChangeEvent.publish(applicationContext, ReadinessState.REFUSING_TRAFFIC);

            Res readiness = get("/actuator/health/readiness").send();
            assertStatus(readiness, 503);
            assertThat(readiness.json().path("status").asText()).isEqualTo("OUT_OF_SERVICE");

            Res liveness = get("/actuator/health/liveness").send();
            assertStatus(liveness, 200);
            assertThat(liveness.json().path("status").asText()).isEqualTo("UP");
        } finally {
            AvailabilityChangeEvent.publish(applicationContext, ReadinessState.ACCEPTING_TRAFFIC);
        }

        Res restoredReadiness = get("/actuator/health/readiness").send();
        assertStatus(restoredReadiness, 200);
        assertThat(restoredReadiness.json().path("status").asText()).isEqualTo("UP");
    }

    @Test
    void prometheusExposesHttpHikariAndJvmMetrics() throws InterruptedException {
        assertStatus(get(API + "/health").send(), 200);
        assertStatus(get(API + "/health").send(), 200);

        Res beforeGc = scrapePrometheus();
        assertStatus(beforeGc, 200);
        long gcPauseCountBefore = gcPauseCount(beforeGc.body());
        System.gc();

        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        Res response;
        do {
            response = scrapePrometheus();
            if (gcPauseCount(response.body()) > gcPauseCountBefore) {
                break;
            }
            Thread.sleep(100);
        } while (System.nanoTime() < deadline);

        assertStatus(response, 200);
        List<String> samples = response.body().lines().toList();
        assertThat(response.body())
                .contains("http_server_requests_seconds_bucket")
                .contains("hikaricp_connections_active")
                .contains("hikaricp_connections_idle")
                .contains("hikaricp_connections_pending")
                .contains("hikaricp_connections_acquire_seconds")
                .contains("jvm_memory_used_bytes")
                .contains("jvm_gc_pause_seconds")
                .contains("process_cpu_usage")
                .contains("system_cpu_usage");
        assertThat(gcPauseCount(response.body())).isGreaterThan(gcPauseCountBefore);
        assertThat(samples).anyMatch(line -> line.startsWith("http_server_requests_seconds_bucket{")
                && line.contains("uri=\"/api/v1/health\"")
                && line.contains("method=\"GET\"")
                && line.contains("status=\"200\"")
                && line.contains("application=\"diagramio\""));
        assertThat(environment.getProperty("management.metrics.distribution.percentiles.http.server.requests"))
                .isEqualTo("0.5, 0.95, 0.99");
    }

    @Test
    void managementEndpointsRemainBlockedForAnonymousAndAuthenticatedCallers() {
        Actor authenticated = registerAndLogin();
        String[] blockedEndpoints = {
                "/actuator/env",
                "/actuator/beans",
                "/actuator/configprops",
                "/actuator/heapdump",
                "/actuator/threaddump",
                "/actuator/shutdown",
                "/actuator/info"
        };
        for (String endpoint : blockedEndpoints) {
            Res response = get(endpoint).send();
            assertStatusIn(response, 401, 403, 404);
            assertThat(response.body()).doesNotContainIgnoringCase(
                    "dev-only-secret", "secretpassword", "jdbc:postgresql");

            Res authenticatedResponse = get(endpoint).bearer(authenticated.accessToken()).send();
            assertStatusIn(authenticatedResponse, 401, 403, 404);
            assertThat(authenticatedResponse.body()).doesNotContainIgnoringCase(
                    "dev-only-secret", "secretpassword", "jdbc:postgresql");
        }

        for (String endpoint : new String[] {"/actuator/health", "/actuator/prometheus"}) {
            for (String httpMethod : new String[] {"POST", "PUT", "PATCH", "DELETE"}) {
                Res anonymousResponse = method(httpMethod, endpoint).send();
                assertStatusIn(anonymousResponse, 401, 403, 404, 405);

                Res authenticatedResponse = method(httpMethod, endpoint)
                        .bearer(authenticated.accessToken())
                        .send();
                assertStatusIn(authenticatedResponse, 401, 403, 404, 405);
            }
        }
    }

    @Test
    void phaseOneHealthResponseRemainsUnchanged() {
        Res response = get(API + "/health").send();

        assertStatus(response, 200);
        assertThat(response.json()).isEqualTo(parse("{\"status\":\"UP\",\"database\":\"UP\"}"));
    }

    private Res scrapePrometheus() {
        return get("/actuator/prometheus")
                .header("Accept", "text/plain; version=0.0.4; charset=utf-8")
                .send();
    }

    private static long gcPauseCount(String metrics) {
        return metrics.lines()
                .filter(line -> line.startsWith("jvm_gc_pause_seconds_count{"))
                .mapToLong(line -> (long) Double.parseDouble(line.substring(line.lastIndexOf(' ') + 1)))
                .sum();
    }
}
