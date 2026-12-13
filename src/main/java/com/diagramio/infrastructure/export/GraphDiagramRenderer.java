package com.diagramio.infrastructure.export;

import com.diagramio.domain.diagram.DiagramData;
import com.diagramio.domain.export.DiagramRenderer;
import com.diagramio.domain.export.ExportFormat;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.imageio.ImageIO;
import javax.xml.stream.XMLOutputFactory;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamWriter;

public class GraphDiagramRenderer implements DiagramRenderer {

    private static final int BOX_WIDTH = 200;
    private static final int BOX_HEIGHT = 96;
    private static final int MARGIN = 20;
    private static final int MAX_IMAGE_SIDE = 2048;
    private static final int MAX_COORDINATE = 250_000;
    private static final int MAX_NODES = 10_000;
    private static final int MAX_EDGES = 20_000;
    private static final int ROW_HEIGHT = 14;
    private static final int MAX_LABEL_LENGTH = 25;
    private static final String INK = "#1f2937";
    private static final String BORDER = "#64748b";
    private static final String FILL = "#eff6ff";

    private final ObjectMapper mapper;

    public GraphDiagramRenderer(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public byte[] render(ExportFormat format, DiagramData diagram) {
        try {
            if (format == ExportFormat.JSON) {
                return prettyJson(diagram);
            }
            Graph graph = layout(mapper.readTree(diagram.json()));
            return format == ExportFormat.SVG ? svg(graph) : png(graph);
        } catch (IOException | XMLStreamException failure) {
            throw new IllegalArgumentException("Could not render diagram", failure);
        }
    }

    private byte[] prettyJson(DiagramData diagram) throws IOException {
        ByteArrayOutputStream output = new BoundedOutput();
        try (JsonParser input = mapper.createParser(diagram.json());
                JsonGenerator json = mapper.createGenerator(output).useDefaultPrettyPrinter()) {
            for (JsonToken token = input.nextToken(); token != null; token = input.nextToken()) {
                if (token.isNumeric()) {
                    json.writeNumber(input.getText());
                } else {
                    json.copyCurrentEvent(input);
                }
            }
        }
        return output.toByteArray();
    }

    private static final class BoundedOutput extends ByteArrayOutputStream {

        @Override
        public synchronized void write(int value) {
            requireCapacity(1);
            super.write(value);
        }

        @Override
        public synchronized void write(byte[] bytes, int offset, int length) {
            requireCapacity(length);
            super.write(bytes, offset, length);
        }

        private void requireCapacity(int bytes) {
            if (bytes > MAX_RESULT_BYTES - size()) {
                throw new IllegalArgumentException("Export result exceeds the size limit");
            }
        }
    }

    private record Box(int x, int y, List<String> labels) {
        int centerX() {
            return x + BOX_WIDTH / 2;
        }

        int centerY() {
            return y + BOX_HEIGHT / 2;
        }
    }

    private record Link(Box source, Box target) {}

    private record Graph(List<Box> boxes, List<Link> links, int x, int y, int width, int height) {
        double scale() {
            return Math.min(1.0, (double) MAX_IMAGE_SIDE / Math.max(width, height));
        }

        int pixelWidth() {
            return Math.max(1, (int) Math.ceil(width * scale()));
        }

        int pixelHeight() {
            return Math.max(1, (int) Math.ceil(height * scale()));
        }
    }

    private static Graph layout(JsonNode data) {
        JsonNode nodes = data.path("nodes");
        JsonNode edges = data.path("edges");
        if (nodes.size() > MAX_NODES || edges.size() > MAX_EDGES) {
            throw new IllegalArgumentException("Diagram exceeds the visual export limit");
        }
        List<Box> boxes = new ArrayList<>();
        Map<String, Box> byId = new LinkedHashMap<>();
        int minX = 0;
        int minY = 0;
        int maxX = BOX_WIDTH;
        int maxY = BOX_HEIGHT;
        for (JsonNode node : nodes) {
            JsonNode position = node.path("position");
            int index = boxes.size();
            int x = coordinate(position.path("x"), (index % 12) * (BOX_WIDTH + 40));
            int y = coordinate(position.path("y"), (index / 12) * (BOX_HEIGHT + 40));
            String id = node.path("id").asText("");
            Box box = new Box(x, y, labels(node.path("data"), id, index));
            boxes.add(box);
            if (!id.isBlank()) {
                byId.putIfAbsent(id, box);
            }
            minX = Math.min(minX, x);
            minY = Math.min(minY, y);
            maxX = Math.max(maxX, x + BOX_WIDTH);
            maxY = Math.max(maxY, y + BOX_HEIGHT);
        }

        List<Link> links = new ArrayList<>();
        for (JsonNode edge : edges) {
            Box source = byId.get(edge.path("source").asText(""));
            Box target = byId.get(edge.path("target").asText(""));
            if (source != null && target != null) {
                links.add(new Link(source, target));
            }
        }
        return new Graph(boxes, links, minX - MARGIN, minY - MARGIN,
                maxX - minX + MARGIN * 2, maxY - minY + MARGIN * 2);
    }

    private static int coordinate(JsonNode value, int fallback) {
        if (!value.isNumber() || !Double.isFinite(value.asDouble())) {
            return fallback;
        }
        return (int) Math.clamp(value.asDouble(), -MAX_COORDINATE, MAX_COORDINATE);
    }

    private static List<String> labels(JsonNode node, String id, int index) {
        String fallback = id.isBlank() ? "Node " + (index + 1) : id;
        String title = node.path("label").asText(node.path("name").asText(node.path("tableName").asText(fallback)));
        List<String> labels = new ArrayList<>();
        labels.add(shortLabel(title));
        for (String field : List.of("attributes", "columns", "methods")) {
            for (JsonNode item : node.path(field)) {
                if (labels.size() == 6) {
                    return labels;
                }
                String name = item.path("name").asText(item.asText(""));
                String type = item.path("type").asText("");
                if (!name.isBlank()) {
                    labels.add(shortLabel(type.isBlank() ? name : name + ": " + type));
                }
            }
        }
        return labels;
    }

    private static String shortLabel(String value) {
        StringBuilder text = new StringBuilder();
        value.codePoints().limit(MAX_LABEL_LENGTH).forEach(codePoint -> {
            if (codePoint >= 0x20 && (codePoint < 0xd800 || codePoint >= 0xe000)
                    && codePoint != 0xfffe && codePoint != 0xffff) {
                text.appendCodePoint(codePoint);
            }
        });
        return text.toString();
    }

    private static byte[] svg(Graph graph) throws XMLStreamException {
        ByteArrayOutputStream output = new BoundedOutput();
        XMLStreamWriter xml = XMLOutputFactory.newFactory()
                .createXMLStreamWriter(output, StandardCharsets.UTF_8.name());
        try {
            xml.writeStartDocument(StandardCharsets.UTF_8.name(), "1.0");
            xml.writeStartElement("svg");
            xml.writeDefaultNamespace("http://www.w3.org/2000/svg");
            writeInt(xml, "width", graph.pixelWidth());
            writeInt(xml, "height", graph.pixelHeight());
            xml.writeAttribute("viewBox", graph.x() + " " + graph.y() + " " + graph.width() + " " + graph.height());
            for (Link link : graph.links()) {
                xml.writeEmptyElement("line");
                writeInt(xml, "x1", link.source().centerX());
                writeInt(xml, "y1", link.source().centerY());
                writeInt(xml, "x2", link.target().centerX());
                writeInt(xml, "y2", link.target().centerY());
                xml.writeAttribute("stroke", BORDER);
            }
            for (Box box : graph.boxes()) {
                xml.writeEmptyElement("rect");
                writeInt(xml, "x", box.x());
                writeInt(xml, "y", box.y());
                writeInt(xml, "width", BOX_WIDTH);
                writeInt(xml, "height", BOX_HEIGHT);
                xml.writeAttribute("fill", FILL);
                xml.writeAttribute("stroke", BORDER);
                int baseline = box.y() + 16;
                for (String label : box.labels()) {
                    xml.writeStartElement("text");
                    writeInt(xml, "x", box.x() + 8);
                    writeInt(xml, "y", baseline);
                    xml.writeAttribute("font-family", "sans-serif");
                    xml.writeAttribute("font-size", "12");
                    xml.writeAttribute("fill", INK);
                    xml.writeCharacters(label);
                    xml.writeEndElement();
                    baseline += ROW_HEIGHT;
                }
            }
            xml.writeEndElement();
            xml.writeEndDocument();
        } finally {
            xml.close();
        }
        return output.toByteArray();
    }

    private static void writeInt(XMLStreamWriter xml, String name, int value) throws XMLStreamException {
        xml.writeAttribute(name, Integer.toString(value));
    }

    private static byte[] png(Graph graph) throws IOException {
        BufferedImage image = new BufferedImage(graph.pixelWidth(), graph.pixelHeight(), BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = image.createGraphics();
        try {
            graphics.setColor(Color.WHITE);
            graphics.fillRect(0, 0, image.getWidth(), image.getHeight());
            graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            graphics.scale(graph.scale(), graph.scale());
            graphics.translate(-graph.x(), -graph.y());
            graphics.setColor(Color.decode(BORDER));
            for (Link link : graph.links()) {
                graphics.drawLine(link.source().centerX(), link.source().centerY(),
                        link.target().centerX(), link.target().centerY());
            }
            graphics.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 12));
            for (Box box : graph.boxes()) {
                graphics.setColor(Color.decode(FILL));
                graphics.fillRect(box.x(), box.y(), BOX_WIDTH, BOX_HEIGHT);
                graphics.setColor(Color.decode(BORDER));
                graphics.drawRect(box.x(), box.y(), BOX_WIDTH, BOX_HEIGHT);
                graphics.setColor(Color.decode(INK));
                int baseline = box.y() + 16;
                for (String label : box.labels()) {
                    graphics.drawString(label, box.x() + 8, baseline);
                    baseline += ROW_HEIGHT;
                }
            }
        } finally {
            graphics.dispose();
        }
        ByteArrayOutputStream output = new BoundedOutput();
        if (!ImageIO.write(image, "png", output)) {
            throw new IOException("PNG encoder unavailable");
        }
        return output.toByteArray();
    }
}
