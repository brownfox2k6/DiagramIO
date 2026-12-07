package com.diagramio.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

class GatewayConfigTest {

    @Test
    void nginxConfigEnforcesRoutingOffloadingAndGatekeeperRules() throws Exception {
        Path nginxConf = Path.of("nginx/nginx.conf");
        assertThat(nginxConf).exists();
        String rawConf = Files.readString(nginxConf);
        String conf = rawConf.lines()
                .map(line -> line.replaceFirst("#.*$", ""))
                .reduce("", (a, b) -> a + "\n" + b);

        // Routing & Active Redundancy
        assertThat(conf).contains("upstream diagramio_backend");
        assertThat(conf).contains("least_conn;");
        assertThat(conf).contains("max_fails=2 fail_timeout=5s");
        assertThat(conf).contains("keepalive 32;");
        assertThat(conf).contains("proxy_next_upstream error timeout http_502 http_503;");
        assertThat(conf).doesNotContain("non_idempotent");

        // Offloading & Trusted Forwarding Headers
        assertThat(conf).contains("gzip on;");
        assertThat(conf).contains("gzip_proxied any;");
        assertThat(conf).contains("gzip_min_length 2048;");
        assertThat(conf).contains("application/json");
        assertThat(conf).contains("application/problem+json");
        assertThat(conf).contains("proxy_set_header Host $http_host;");
        assertThat(conf).contains("proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;");
        assertThat(conf).contains("proxy_set_header X-Forwarded-Proto $scheme;");
        assertThat(conf).contains("proxy_set_header X-Forwarded-Host $http_host;");
        assertThat(conf).contains("proxy_set_header X-Forwarded-Port $forwarded_port;");

        // Gatekeeper
        assertThat(conf).contains("server_tokens off;");
        assertThat(conf).contains("client_max_body_size 3m;");
        assertThat(conf).contains("location = /actuator/prometheus");
        assertThat(conf).contains("return 403;");
        assertThat(conf).contains("error_page 403 =403 /_gateway_error_403;");
        assertThat(conf).contains("error_page 413 =413 /_gateway_error_413;");
        assertThat(conf).contains("default_type application/json;");
    }

    @Test
    @SuppressWarnings("unchecked")
    void composeConfigIsolatesInternalServicesAndExposesOnlyGateway() throws Exception {
        Yaml yaml = new Yaml();
        Map<String, Object> root = yaml.load(Files.readString(Path.of("docker-compose.yml")));
        Map<String, Object> services = (Map<String, Object>) root.get("services");
        assertThat(services).containsKeys("postgres", "redis", "app", "gateway");

        for (String internalService : new String[] {"postgres", "redis", "app"}) {
            Map<String, Object> svc = (Map<String, Object>) services.get(internalService);
            assertThat(svc.containsKey("ports"))
                    .as("Internal service %s must not publish host ports in standard compose", internalService)
                    .isFalse();
        }

        Map<String, Object> gateway = (Map<String, Object>) services.get("gateway");
        assertThat(gateway.get("ports")).as("Gateway must publish APP_PORT").isNotNull();

        Map<String, Object> devRoot = yaml.load(Files.readString(Path.of("docker-compose.dev.yml")));
        Map<String, Object> devServices = (Map<String, Object>) devRoot.get("services");
        assertThat(devServices).containsKeys("postgres", "redis");
        assertThat(((Map<String, Object>) devServices.get("postgres")).get("ports")).isNotNull();
        assertThat(((Map<String, Object>) devServices.get("redis")).get("ports")).isNotNull();
    }
}
