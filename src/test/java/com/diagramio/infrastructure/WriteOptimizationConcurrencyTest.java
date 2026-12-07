package com.diagramio.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import com.diagramio.domain.access.Caller;
import com.diagramio.domain.diagram.Diagram;
import com.diagramio.domain.diagram.DiagramData;
import com.diagramio.domain.diagram.DiagramRepository;
import com.diagramio.domain.diagram.DiagramService;
import com.diagramio.domain.diagram.DiagramType;
import com.diagramio.domain.exception.OptimisticLockConflictException;
import com.diagramio.domain.version.DiagramVersion;
import com.diagramio.domain.version.DiagramVersionService;
import com.diagramio.domain.version.DiagramVersionSummary;
import com.diagramio.domain.version.RestoreResult;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Kiểm chứng tranh chấp đồng thời trên PostgreSQL thật khi bật {@code writeOptimization=true}.
 */
@SpringBootTest(properties = "diagramio.features.write-optimization=true")
@Testcontainers(disabledWithoutDocker = true)
class WriteOptimizationConcurrencyTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15-alpine");

    private static final UUID SEED_USER = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final Caller OWNER = Caller.user(SEED_USER);
    private static final DiagramData DATA_A = DiagramData.fromStorage("{\"nodes\": [{\"id\": \"A\"}], \"edges\": []}");
    private static final DiagramData DATA_B = DiagramData.fromStorage("{\"nodes\": [{\"id\": \"B\"}], \"edges\": []}");

    @Autowired
    private DiagramService diagramService;

    @Autowired
    private DiagramVersionService versionService;

    @Autowired
    private DiagramRepository diagramRepository;

    @Test
    void concurrentSavesQueueUpAndAllGetLinearNumbers() throws Exception {
        UUID diagramId = newDiagram(DATA_A).getId();

        List<DiagramVersion> saved = runConcurrently(20,
                i -> () -> versionService.createVersion(diagramId, "save " + i, null, OWNER));

        List<Integer> numbers = saved.stream().map(DiagramVersion::versionNumber).sorted().toList();
        assertThat(numbers).isEqualTo(IntStream.rangeClosed(1, 20).boxed().toList());
        assertThat(saved).allSatisfy(v -> assertThat(v.data().json()).contains("\"A\""));
    }

    @Test
    void concurrentRestoresQueueUpAndEachBacksUpThePreviousState() throws Exception {
        Diagram diagram = newDiagram(DATA_A);
        DiagramVersion snapshotA = versionService.createVersion(diagram.getId(), "A", null, OWNER);
        diagram.setData(DATA_B);
        int versionBefore = diagramRepository.save(diagram).getVersion();

        List<RestoreResult> results = runConcurrently(10,
                i -> () -> versionService.restore(diagram.getId(), snapshotA.id(), OWNER));

        List<DiagramVersionSummary> backups = results.stream().map(RestoreResult::backup)
                .sorted((a, b) -> Integer.compare(a.versionNumber(), b.versionNumber()))
                .toList();
        assertThat(versionService.getVersion(diagram.getId(), backups.get(0).id(), OWNER).data().json())
                .contains("\"B\"");
        assertThat(backups.subList(1, backups.size())).allSatisfy(b ->
                assertThat(versionService.getVersion(diagram.getId(), b.id(), OWNER).data().json()).contains("\"A\""));
        assertThat(backups).extracting(DiagramVersionSummary::versionNumber)
                .isEqualTo(IntStream.rangeClosed(2, 11).boxed().toList());

        Diagram restored = diagramRepository.findById(diagram.getId()).orElseThrow();
        assertThat(restored.getVersion()).isEqualTo(versionBefore + 10);
        assertThat(restored.getData().json()).contains("\"A\"");
    }

    @Test
    void concurrentUpdatesAllowOnlyOneWinnerPerVersion() throws Exception {
        Diagram diagram = newDiagram(DATA_A);
        int initialVersion = diagram.getVersion();

        List<String> outcomes = runConcurrently(10, i -> () -> {
            try {
                DiagramData payload = DiagramData.of(
                        "{\"nodes\": [{\"id\": \"U" + i + "\"}], \"edges\": []}");
                diagramService.updateDiagram(
                        diagram.getId(), "title-" + i, DiagramType.ERD, payload, false, OWNER, initialVersion);
                return "OK";
            } catch (OptimisticLockConflictException conflict) {
                return "CONFLICT";
            }
        });

        assertThat(outcomes).filteredOn("OK"::equals).hasSize(1);
        assertThat(outcomes).filteredOn("CONFLICT"::equals).hasSize(9);
        assertThat(diagramRepository.findById(diagram.getId()))
                .hasValueSatisfying(updated -> assertThat(updated.getVersion()).isEqualTo(initialVersion + 1));
    }

    private Diagram newDiagram(DiagramData data) {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        return diagramRepository.save(new Diagram(
                null, "race-opt", DiagramType.ERD, data, 1, false, SEED_USER, SEED_USER, now, now));
    }

    private static <T> List<T> runConcurrently(int n, java.util.function.IntFunction<Callable<T>> task)
            throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(n);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<T>> futures = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                Callable<T> work = task.apply(i);
                futures.add(pool.submit(() -> {
                    start.await();
                    return work.call();
                }));
            }
            start.countDown();
            List<T> results = new ArrayList<>();
            for (Future<T> future : futures) {
                results.add(future.get(60, TimeUnit.SECONDS));
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }
}
