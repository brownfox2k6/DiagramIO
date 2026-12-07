package com.diagramio.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;

import com.diagramio.domain.auth.PasswordHasher;
import com.diagramio.domain.exception.ServiceBusyException;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "diagramio.features.bcrypt-bulkhead=true", "BCRYPT_MAX_CONCURRENT=1", "BCRYPT_MAX_WAIT_MS=100"
})
class BCryptBulkheadE2eTest extends E2eTestBase {
    private static final int EXCESS_VERIFICATIONS = 36;
    private static final Duration MAX_WAIT_WITH_SCHEDULING_MARGIN = Duration.ofMillis(500);

    @MockitoSpyBean
    private BCryptPasswordEncoder encoder;

    @Autowired
    private PasswordHasher passwordHasher;

    @Test
    void saturatedPasswordVerificationReturnsUniform503AndRecoversAfterRelease() throws Exception {
        Actor owner = registerAndLogin();
        String loginPath = API + "/auth/login";
        var credentials = obj("email", owner.email(), "password", PASSWORD);
        var unknownAccount = obj("email", uniq() + "@e2e.test", "password", PASSWORD);
        var wrongPassword = obj("email", owner.email(), "password", "WrongPassw0rd!123");
        double rejectedBefore = metric("diagramio_bcrypt_shedded_total");
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        doAnswer(invocation -> {
            entered.countDown();
            assertThat(release.await(15, TimeUnit.SECONDS)).isTrue();
            return invocation.callRealMethod();
        }).when(encoder).matches(eq(PASSWORD), anyString());

        try (var requests = Executors.newVirtualThreadPerTaskExecutor()) {
            var firstLogin = requests.submit(() -> post(loginPath).json(credentials).send());
            try {
                assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
                assertBusy(post(loginPath).json(wrongPassword).send(), loginPath);
                assertBusy(post(loginPath).json(unknownAccount).send(), loginPath);
                String registerPath = API + "/auth/register";
                String username = "bulk" + uniq();
                assertBusy(post(registerPath)
                        .json(obj("username", username, "email", username + "@e2e.test", "password", PASSWORD))
                        .send(), registerPath);
                String passwordPath = API + "/users/me/password";
                assertBusy(patch(passwordPath).as(owner)
                        .json(obj("currentPassword", PASSWORD, "newPassword", "NewPassw0rd!123"))
                        .send(), passwordPath);

                assertThat(metric("diagramio_bcrypt_active")).isEqualTo(1.0);
                assertThat(metric("diagramio_bcrypt_shedded_total")).isEqualTo(rejectedBefore + 4);
                assertThat(firstLogin.isDone()).isFalse();
            } finally {
                release.countDown();
            }
            assertStatus(firstLogin.get(5, TimeUnit.SECONDS), 200);
            assertStatus(post(loginPath).json(credentials).send(), 200);
            var unknown = post(loginPath).json(unknownAccount).send();
            var wrong = post(loginPath).json(wrongPassword).send();
            assertError(unknown, 401);
            assertError(wrong, 401);
            assertThat(unknown.json().path("message")).isEqualTo(wrong.json().path("message"));
            assertThat(metric("diagramio_bcrypt_active")).isZero();
        }
    }

    @Test
    void realConcurrentBcryptVerificationsShedQuicklyWhileDiagramsRemainAvailable() throws Exception {
        Actor owner = registerAndLogin();
        var diagram = createDiagram(owner, "UML");
        String hash = passwordHasher.hash(PASSWORD);
        assertThat(hash).startsWith("$2a$10$");
        double rejectedBefore = metric("diagramio_bcrypt_shedded_total");
        var ready = new CountDownLatch(EXCESS_VERIFICATIONS + 1);
        var start = new CountDownLatch(1);
        try (var requests = Executors.newFixedThreadPool(EXCESS_VERIFICATIONS + 1)) {
            List<Future<Optional<Duration>>> verifications = IntStream.range(0, EXCESS_VERIFICATIONS)
                    .mapToObj(index -> requests.submit(() -> {
                        ready.countDown();
                        start.await();
                        return verifyPassword(hash);
                    }))
                    .toList();
            var diagramRequest = requests.submit(() -> {
                ready.countDown();
                start.await();
                assertDiagramReadAndWrite(owner, diagram);
                return null;
            });
            try {
                assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            } finally {
                start.countDown();
            }

            diagramRequest.get(3, TimeUnit.SECONDS);
            int rejected = 0;
            for (var verification : verifications) {
                var elapsed = verification.get(3, TimeUnit.SECONDS);
                if (elapsed.isPresent()) {
                    assertThat(elapsed.get()).isLessThan(MAX_WAIT_WITH_SCHEDULING_MARGIN);
                    rejected++;
                }
            }
            assertThat(rejected).isBetween(1, EXCESS_VERIFICATIONS - 1);
            assertThat(metric("diagramio_bcrypt_shedded_total")).isEqualTo(rejectedBefore + rejected);
            assertThat(metric("diagramio_bcrypt_active")).isZero();
        }
    }

    private Optional<Duration> verifyPassword(String hash) {
        long start = System.nanoTime();
        try {
            assertThat(passwordHasher.matches(PASSWORD, hash)).isTrue();
            return Optional.empty();
        } catch (ServiceBusyException exception) {
            return Optional.of(Duration.ofNanos(System.nanoTime() - start));
        }
    }

    private void assertDiagramReadAndWrite(Actor owner, JsonNode diagram) {
        String id = diagram.path("id").asText();
        var data = dataWith("while-password-verification-is-busy");
        var updated = updateDiagram(owner, id, "During verification", "UML",
                diagram.path("version").asInt(), data, false);
        assertStatus(updated, 200);
        assertThat(getDiagram(owner, id).path("data")).isEqualTo(data);
    }

    private void assertBusy(Res response, String path) {
        assertError(response, 503);
        assertThat(response.header(HttpHeaders.RETRY_AFTER)).isEqualTo("1");
        assertThat(response.json().path("path").asText()).isEqualTo(path);
    }

    private double metric(String name) {
        Res response = get("/actuator/prometheus").header("Accept", "text/plain").send();
        assertStatus(response, 200);
        return response.body().lines()
                .filter(line -> line.startsWith(name + "{"))
                .mapToDouble(line -> Double.parseDouble(line.substring(line.lastIndexOf(' ') + 1)))
                .findFirst().orElseThrow(() -> new AssertionError("Missing Prometheus metric: " + name));
    }
}
