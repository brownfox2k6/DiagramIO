package com.diagramio.issue30;

import com.diagramio.api.diagram.dto.DiagramResponse;
import com.diagramio.api.share.dto.SharedDiagramResponse;
import com.diagramio.api.version.dto.DiagramVersionResponse;
import com.diagramio.api.version.dto.DiagramVersionSummaryResponse;
import com.diagramio.api.version.dto.RestoreVersionResponse;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpOutputMessage;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;

final class RawJsonFixtures {
    static final int MIB = 1024 * 1024;
    static final String EMPTY = "{\"nodes\":[],\"edges\":[]}";
    static final String ESCAPED = "Trạng thái 😀 \\\"x\\\" \\\\ \\n \\t \\r \\b \\f \\u0001 \\uD83D\\uDE00";
    static final String PREFIX = "{\"nodes\":[{\"label\":\"";
    static final String SUFFIX = "\"}],\"edges\":[]}";
    private static final UUID DIAGRAM_ID = new UUID(0, 1);
    private static final UUID OWNER_ID = new UUID(0, 2);
    private static final UUID SNAPSHOT_ID = new UUID(0, 3);
    private static final Instant TIME = Instant.parse("2026-12-01T10:00:00Z");

    private RawJsonFixtures() {}

    enum Content {
        ASCII("Customer account state"),
        VIETNAMESE("Sơ đồ tài khoản và trạng thái người dùng đã được cập nhật"),
        MIXED("Customer account state / " + ESCAPED);

        private final String label;

        Content(String label) {
            this.label = label;
        }
    }

    record Payload(String group, int sizeBytes, String json) {}

    static DiagramResponse diagram(String data) {
        return new DiagramResponse(DIAGRAM_ID, "Mô hình \"A\"", "UML", data, 4,
                false, OWNER_ID, null, TIME, TIME);
    }

    static List<Object> responses(String data) {
        return List.of(
                diagram(data),
                new SharedDiagramResponse(DIAGRAM_ID, "Mô hình \"A\"", "UML", data, "edit", 4, false, TIME, TIME),
                new DiagramVersionResponse(SNAPSHOT_ID, DIAGRAM_ID, 3, "Ghi chú\nbackup", data, OWNER_ID, TIME),
                new RestoreVersionResponse(DIAGRAM_ID, "Mô hình \"A\"", "UML", data, 4, TIME,
                        new DiagramVersionSummaryResponse(SNAPSHOT_ID, 3, "Ghi chú\nbackup", OWNER_ID, TIME)));
    }

    static List<Payload> payloads() {
        List<Payload> payloads = new ArrayList<>();
        payloads.add(new Payload("small", byteLength(EMPTY), EMPTY));
        for (Content content : Content.values()) {
            for (int bytes : new int[]{MIB / 2, MIB, 2 * MIB}) {
                payloads.add(new Payload(content.name().toLowerCase(Locale.ROOT), bytes, diagramJson(content, bytes)));
            }
        }
        return payloads;
    }

    static List<Payload> chunkedPayloads() {
        var payloads = payloads();
        for (int bytes : new int[]{MIB / 2, MIB, 2 * MIB}) {
            payloads.add(new Payload("seed_like", bytes, seedLikeJson(bytes)));
        }
        return payloads;
    }

    private static String seedLikeJson(int targetBytes) {
        String prefix = "{\"nodes\":[";
        String between = "{\"id\":\"padding\",\"type\":\"umlClass\",\"data\":{\"notes\":\"";
        String edgesPrefix = "\"}}],\"edges\":[";
        String suffix = "]}";
        StringBuilder nodes = new StringBuilder(prefix);
        StringBuilder edges = new StringBuilder();
        int remaining = targetBytes - byteLength(prefix + between + edgesPrefix + suffix);
        for (int i = 1; ; i++) {
            // One localized label in every 32 regular nodes, independent of payload size.
            String label = i % 32 == 0 ? "Quản lý trạng thái 😀" : "Service component";
            String node = "{\"id\":\"uml-node-" + i + "\",\"type\":\"umlClass\",\"position\":{\"x\":260,\"y\":220},"
                    + "\"data\":{\"name\":\"ServiceComponent" + i + "\",\"label\":\"" + label + "\","
                    + "\"package\":\"com.diagramio.workflow\",\"stereotype\":\"<<service>>\","
                    + "\"attributes\":[{\"visibility\":\"-\",\"name\":\"id\",\"type\":\"UUID\"},"
                    + "{\"visibility\":\"-\",\"name\":\"status\",\"type\":\"WorkflowState\"}],"
                    + "\"methods\":[{\"visibility\":\"+\",\"name\":\"validateInvariant\","
                    + "\"params\":[\"Context ctx\"],\"returns\":\"boolean\"}],"
                    + "\"notes\":\"Workflow component generated for UML Phase 2.\"}},";
            String edge = i == 1 ? "" : (i == 2 ? "" : ",") + "{\"id\":\"uml-edge-" + (i - 1)
                    + "\",\"source\":\"uml-node-" + (i - 1) + "\",\"target\":\"uml-node-" + i
                    + "\",\"type\":\"association\",\"label\":\"uses\",\"multiplicity\":{\"source\":\"1\",\"target\":\"0..*\"}}";
            int bytes = byteLength(node) + byteLength(edge);
            if (bytes > remaining) {
                return nodes.append(between).append("x".repeat(remaining)).append(edgesPrefix)
                        .append(edges).append(suffix).toString();
            }
            nodes.append(node);
            edges.append(edge);
            remaining -= bytes;
        }
    }

    static int nonAsciiUtf8Bytes(String text) {
        return text.codePoints().filter(codePoint -> codePoint > 0x7f)
                .map(codePoint -> codePoint <= 0x7ff ? 2 : codePoint <= 0xffff ? 3 : 4)
                .sum();
    }

    private static String diagramJson(Content content, int targetBytes) {
        String prefix = "{\"nodes\":[";
        String paddingNode = "{\"type\":\"umlClass\",\"label\":\"";
        String suffix = "\"}],\"edges\":[]}";
        StringBuilder json = new StringBuilder(prefix);
        int remaining = targetBytes - byteLength(prefix + paddingNode + suffix);
        for (int i = 0; ; i++) {
            String node = "{\"id\":\"class-" + i + "\",\"type\":\"umlClass\",\"label\":\"" + content.label
                    + "\",\"position\":{\"x\":120,\"y\":90},\"data\":{\"attributes\":[\"id: UUID\"],"
                    + "\"methods\":[\"findById(id: UUID): Account\"]}},";
            int bytes = byteLength(node);
            if (bytes > remaining) {
                return json.append(paddingNode).append("x".repeat(remaining)).append(suffix).toString();
            }
            json.append(node);
            remaining -= bytes;
        }
    }

    static int byteLength(String value) {
        return value.getBytes(StandardCharsets.UTF_8).length;
    }

    static byte[] writeBytes(MappingJackson2HttpMessageConverter converter, Object dto) throws IOException {
        var sink = new ByteArrayOutputStream();
        converter.write(dto, MediaType.APPLICATION_JSON, new Message(sink));
        return sink.toByteArray();
    }

    static final class Message implements HttpOutputMessage {
        private final HttpHeaders headers = new HttpHeaders();
        private final OutputStream sink;

        Message(OutputStream sink) {
            this.sink = sink;
        }

        @Override
        public HttpHeaders getHeaders() {
            return headers;
        }

        @Override
        public OutputStream getBody() {
            return sink;
        }
    }
}
