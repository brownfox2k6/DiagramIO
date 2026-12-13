package com.diagramio.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import com.diagramio.domain.export.ExportQueuePort;
import com.diagramio.domain.export.ExportWorker;
import com.diagramio.infrastructure.export.GraphDiagramRenderer;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.ByteArrayInputStream;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

class DiagramExportE2eTest extends E2eTestBase {

    @Autowired
    private ExportQueuePort queue;

    @Autowired
    private JdbcTemplate jdbc;

    @ParameterizedTest
    @ValueSource(strings = {"JSON", "SVG", "PNG"})
    void ownerCanDownloadSnapshotInRequestedFormat(String format) throws Exception {
        Actor owner = registerAndLogin();
        String diagramId = createDiagramId(owner);
        JsonNode snapshot = JSON.readTree("""
                {"nodes":[{"id":"root","data":{"name":"Snapshot"}}],"edges":[]}
                """);
        setData(owner, diagramId, snapshot);

        String location = submit(owner, diagramId, format);
        assertStatus(get(location + "/download").as(owner).send(), 409);
        setData(owner, diagramId, obj("nodes", JSON.createArrayNode(), "edges", JSON.createArrayNode()));

        new ExportWorker(queue, new GraphDiagramRenderer(JSON)).processNext();
        Res status = get(location).as(owner).send();
        assertStatus(status, 200);
        assertThat(status.json().path("status").asText()).isEqualTo("COMPLETED");
        assertThat(status.json().path("downloadUrl").asText()).isEqualTo(location + "/download");

        HttpResponse<byte[]> download = get(location + "/download").as(owner)
                .header("Origin", "http://localhost:3000").sendBytes();
        assertThat(download.statusCode()).isEqualTo(200);
        assertThat(download.headers().firstValue("Cache-Control")).contains("no-store");
        assertThat(download.headers().firstValue("Content-Disposition").orElseThrow()).startsWith("attachment;");
        assertThat(download.headers().firstValue("Access-Control-Expose-Headers").orElseThrow())
                .containsIgnoringCase("Content-Disposition");
        switch (format) {
            case "JSON" -> {
                assertThat(download.headers().firstValue("Content-Type").orElseThrow()).startsWith("application/json");
                assertThat(JSON.readTree(download.body())).isEqualTo(snapshot);
            }
            case "SVG" -> {
                assertThat(download.headers().firstValue("Content-Type")).contains("image/svg+xml");
                assertThat(new String(download.body(), java.nio.charset.StandardCharsets.UTF_8))
                        .contains("<svg", "Snapshot");
            }
            case "PNG" -> {
                assertThat(download.headers().firstValue("Content-Type")).contains("image/png");
                assertThat(ImageIO.read(new ByteArrayInputStream(download.body()))).isNotNull();
            }
            default -> throw new AssertionError(format);
        }
    }

    @Test
    void revokedShareAndUnrelatedCallerCannotCreateInspectOrDownload() {
        Actor owner = registerAndLogin();
        Actor otherUser = registerAndLogin();
        String diagramId = createDiagramId(owner);
        JsonNode share = createShare(owner, diagramId, "view");
        Actor viewer = Actor.shareOnly(share.path("shareToken").asText());
        String path = API + "/diagrams/" + diagramId + "/exports";
        String location = submit(viewer, diagramId, "JSON");
        new ExportWorker(queue, new GraphDiagramRenderer(JSON)).processNext();
        assertStatus(get(location).as(viewer).send(), 200);
        assertStatus(get(location + "/download").as(viewer).send(), 200);
        assertStatus(delete(API + "/diagrams/" + diagramId + "/shares/" + share.path("id").asText())
                .as(owner).send(), 204);

        assertStatus(post(path).as(viewer).json(obj("format", "JSON")).send(), 401);
        assertStatus(get(location).as(viewer).send(), 401);
        assertStatus(get(location + "/download").as(viewer).send(), 401);
        assertStatus(post(path).as(otherUser).json(obj("format", "JSON")).send(), 403);
        assertStatus(get(location).as(otherUser).send(), 403);
        assertStatus(get(location + "/download").as(otherUser).send(), 403);

        String otherDiagram = createDiagramId(owner);
        assertStatus(get(location.replace(diagramId, otherDiagram)).as(owner).send(), 404);
        assertStatus(post(API + "/diagrams/" + UUID.randomUUID() + "/exports")
                .as(owner).json(obj("format", "JSON")).send(), 404);
        assertStatus(post(path).as(owner).json(obj("format", "PDF")).send(), 400);
        assertStatus(post(path).as(owner).json(obj("format", 0)).send(), 400);
    }

    @Test
    void publishingDiagramDoesNotExposeEarlierPrivateSnapshot() {
        Actor owner = registerAndLogin();
        String diagramId = createDiagramId(owner);
        String privateLocation = submit(owner, diagramId, "JSON");
        new ExportWorker(queue, new GraphDiagramRenderer(JSON)).processNext();

        setPublic(owner, diagramId, true);
        assertStatus(get(privateLocation).send(), 401);
        assertStatus(get(privateLocation + "/download").send(), 401);
        assertStatus(get(privateLocation + "/download").as(owner).send(), 200);

        String publicLocation = submit(null, diagramId, "JSON");
        new ExportWorker(queue, new GraphDiagramRenderer(JSON)).processNext();
        assertStatus(get(publicLocation + "/download").send(), 200);
    }

    @Test
    void retryCanRecoverOrExposeFailedAfterAttemptsAreExhausted() throws Exception {
        Actor owner = registerAndLogin();
        String diagramId = createDiagramId(owner);
        GraphDiagramRenderer renderer = new GraphDiagramRenderer(JSON);
        ExportWorker failing = new ExportWorker(queue, (format, snapshot) -> {
            throw new IllegalArgumentException("cannot render");
        });

        String recovered = submit(owner, diagramId, "PNG");
        failing.processNext();
        assertThat(get(recovered).as(owner).send().json().path("status").asText()).isEqualTo("PENDING");
        awaitStatus(owner, recovered, "COMPLETED", new ExportWorker(queue, renderer));

        String failed = submit(owner, diagramId, "SVG");
        awaitStatus(owner, failed, "FAILED", failing);
        assertStatus(get(failed + "/download").as(owner).send(), 409);
    }

    @Test
    void competingWorkersCannotPublishFromAnExpiredLease() throws Exception {
        Actor owner = registerAndLogin();
        String diagramId = createDiagramId(owner);
        String location = submit(owner, diagramId, "JSON");

        ExportQueuePort.Claim first;
        try (var workers = Executors.newFixedThreadPool(2)) {
            var start = new CountDownLatch(1);
            var left = workers.submit(() -> {
                start.await();
                return queue.claim();
            });
            var right = workers.submit(() -> {
                start.await();
                return queue.claim();
            });
            start.countDown();
            var a = left.get();
            var b = right.get();
            assertThat(a.isPresent()).isNotEqualTo(b.isPresent());
            first = a.orElseGet(b::orElseThrow);
        }

        assertThat(get(location).as(owner).send().json().path("status").asText()).isEqualTo("PROCESSING");
        jdbc.update("UPDATE diagram_export_jobs SET available_at = statement_timestamp() WHERE id = ?", first.id());
        var replacement = queue.claim().orElseThrow();
        assertThat(replacement.id()).isEqualTo(first.id());
        assertThat(replacement.attempt()).isEqualTo(first.attempt() + 1);
        queue.complete(first, "{}".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertStatus(get(location + "/download").as(owner).send(), 409);
        queue.complete(replacement, new GraphDiagramRenderer(JSON).render(replacement.format(), replacement.snapshot()));
        assertStatus(get(location + "/download").as(owner).send(), 200);

        jdbc.update("UPDATE diagram_export_jobs SET expires_at = statement_timestamp() WHERE id = ?", first.id());
        assertStatus(get(location).as(owner).send(), 404);
        queue.removeExpired();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM diagram_export_jobs WHERE id = ?", Long.class, first.id()))
                .isZero();
    }

    @Test
    void openApiDescribesAcceptedJobAndDownloadMedia() {
        Res response = get("/v3/api-docs").send();
        assertStatus(response, 200);
        var paths = response.json().path("paths");
        String path = API + "/diagrams/{id}/exports";
        var create = paths.path(path).path("post").path("responses");
        assertThat(create.path("202").path("headers").has("Location")).isTrue();
        assertThat(create.has("413")).isTrue();
        assertThat(paths.path(path + "/{jobId}").has("get")).isTrue();

        var download = paths.path(path + "/{jobId}/download").path("get").path("responses").path("200");
        assertThat(download.path("headers").has("Content-Disposition")).isTrue();
        assertThat(download.path("content").has("application/json")).isTrue();
        assertThat(download.path("content").has("image/svg+xml")).isTrue();
        assertThat(download.path("content").has("image/png")).isTrue();
    }

    private String submit(Actor caller, String id, String format) {
        Res accepted = post(API + "/diagrams/" + id + "/exports")
                .as(caller).json(obj("format", format)).send();
        assertStatus(accepted, 202);
        assertUuid(accepted.json().path("jobId"));
        assertThat(accepted.json().path("status").asText()).isEqualTo("PENDING");
        String location = accepted.header("Location");
        assertThat(location).isEqualTo(accepted.json().path("statusUrl").asText());
        return location;
    }

    private void awaitStatus(Actor caller, String path, String expected, ExportWorker worker) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos();
        String status;
        do {
            worker.processNext();
            Res response = get(path).as(caller).send();
            assertStatus(response, 200);
            status = response.json().path("status").asText();
            if (expected.equals(status)) {
                return;
            }
            Thread.sleep(100);
        } while (System.nanoTime() < deadline);
        assertThat(status).isEqualTo(expected);
    }
}
