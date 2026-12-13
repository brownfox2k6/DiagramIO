package com.diagramio.infrastructure.export;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.diagramio.domain.diagram.DiagramData;
import com.diagramio.domain.export.ExportFormat;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayInputStream;
import javax.imageio.ImageIO;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.jupiter.api.Test;

class GraphDiagramRendererTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final GraphDiagramRenderer renderer = new GraphDiagramRenderer(mapper);
    private final DiagramData data = DiagramData.of("""
            {
              "nodes":[
                {"id":"one","position":{"x":-100,"y":-60},"data":{"name":"<script>&"}},
                {"id":"two","position":{"x":100000,"y":100000},"data":{"tableName":"Customers"}}
              ],
              "edges":[{"source":"one","target":"two"}]
            }
            """);

    @Test
    void jsonPreservesDiagramData() throws Exception {
        assertThat(mapper.readTree(renderer.render(ExportFormat.JSON, data))).isEqualTo(mapper.readTree(data.json()));
    }

    @Test
    void jsonPreservesNumericPrecision() {
        String exact = "0.123456789012345678901234567890";
        String source = "{\"nodes\":[{\"value\":" + exact + "}],\"edges\":[]}";
        String exported = new String(renderer.render(ExportFormat.JSON, DiagramData.of(source)),
                java.nio.charset.StandardCharsets.UTF_8);
        assertThat(exported).contains(exact);
    }

    @Test
    void jsonRejectsOversizedOutputDuringEncoding() {
        String deepAndWide = "{\"nodes\":[{\"value\":"
                + "{\"a\":".repeat(170)
                + "{\"b\":[" + "{\"z\":1},".repeat(10_000) + "{\"z\":1}]}"
                + "}".repeat(170) + "}],\"edges\":[]}";
        DiagramData compact = DiagramData.of(deepAndWide);
        assertThatThrownBy(() -> renderer.render(ExportFormat.JSON, compact))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("size limit");
    }

    @Test
    void svgContainsNodesAndEdgesWithEscapedUserText() throws Exception {
        var factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        var xml = factory.newDocumentBuilder()
                .parse(new ByteArrayInputStream(renderer.render(ExportFormat.SVG, data)));
        assertThat(xml.getDocumentElement().getNamespaceURI()).isEqualTo("http://www.w3.org/2000/svg");
        assertThat(xml.getElementsByTagName("rect").getLength()).isEqualTo(2);
        assertThat(xml.getElementsByTagName("line").getLength()).isEqualTo(1);
        assertThat(xml.getElementsByTagName("script").getLength()).isZero();
        assertThat(xml.getElementsByTagName("text").item(0).getTextContent()).isEqualTo("<script>&");
    }

    @Test
    void pngRemainsBoundedForWidelySpacedNodes() throws Exception {
        var image = ImageIO.read(new ByteArrayInputStream(renderer.render(ExportFormat.PNG, data)));
        assertThat(image.getWidth()).isBetween(1, 2048);
        assertThat(image.getHeight()).isBetween(1, 2048);
    }
}
