package com.diagramio.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.diagramio.api.diagram.dto.UpdateDiagramRequest;
import com.diagramio.domain.diagram.DiagramData;
import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.exc.StreamConstraintsException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.http.converter.StringHttpMessageConverter;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.mock.http.MockHttpInputMessage;

class JacksonReadConstraintsConfigTest {

    private static final int DEFAULT_HTTP_LIMIT = 3 * 1024 * 1024;

    @Test
    void appliesTheDefaultHttpLimitAndDepthToMvcReads() {
        MappingJackson2HttpMessageConverter reader = readerFor(new ObjectMapper(), DEFAULT_HTTP_LIMIT);
        StreamReadConstraints constraints = reader.getObjectMapper().getFactory().streamReadConstraints();

        assertThat(constraints.getMaxNestingDepth()).isEqualTo(200);
        assertThat(constraints.getMaxStringLength()).isEqualTo(DEFAULT_HTTP_LIMIT);
    }

    @Test
    void usesConfiguredHttpLimitAndKeepsExistingStricterJacksonLimit() {
        ObjectMapper source = new ObjectMapper();
        source.getFactory().setStreamReadConstraints(StreamReadConstraints.builder().maxStringLength(1024).build());

        assertThat(readerFor(source, 512).getObjectMapper().getFactory().streamReadConstraints().getMaxStringLength())
                .isEqualTo(512);
        assertThat(readerFor(source, 2048).getObjectMapper().getFactory().streamReadConstraints().getMaxStringLength())
                .isEqualTo(1024);
    }

    @Test
    void parsesAnOrdinaryUpdateWithJsonNodeData() throws IOException {
        MappingJackson2HttpMessageConverter reader = readerFor(new ObjectMapper(), DEFAULT_HTTP_LIMIT);
        UpdateDiagramRequest request = readUpdate(reader, "{\"nodes\":[],\"edges\":[]}");

        assertThat(request.title()).isEqualTo("Diagram");
        assertThat(request.diagramType()).isEqualTo("UML");
        assertThat(request.version()).isEqualTo(1);
        assertThat(request.data().isObject()).isTrue();
        assertThat(request.data().path("nodes").isArray()).isTrue();
        assertThat(request.data().path("edges").isArray()).isTrue();
    }

    @Test
    void acceptsDepth200IncludingTheRootObject() throws IOException {
        MappingJackson2HttpMessageConverter reader = readerFor(new ObjectMapper(), DEFAULT_HTTP_LIMIT);

        JsonNode root = (JsonNode) reader.read(JsonNode.class, jsonInput(jsonWithDepth(200)));

        assertThat(root.path("data").isArray()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(ints = {201, 1000})
    void rejectsDeepJsonAsUnreadable(int depth) {
        MappingJackson2HttpMessageConverter reader = readerFor(new ObjectMapper(), DEFAULT_HTTP_LIMIT);

        assertThatThrownBy(() -> reader.read(JsonNode.class, jsonInput(jsonWithDepth(depth))))
                .isInstanceOf(HttpMessageNotReadableException.class)
                .hasRootCauseInstanceOf(StreamConstraintsException.class);
    }

    @Test
    void preservesAndEnforcesStricterSourceNestingLimit() throws IOException {
        ObjectMapper source = new ObjectMapper();
        JsonFactory sourceFactory = source.getFactory();
        StreamReadConstraints sourceConstraints = StreamReadConstraints.builder().maxNestingDepth(128).build();
        sourceFactory.setStreamReadConstraints(sourceConstraints);

        MappingJackson2HttpMessageConverter reader = readerFor(source, DEFAULT_HTTP_LIMIT);
        JsonFactory mvcFactory = reader.getObjectMapper().getFactory();
        assertThat(mvcFactory.streamReadConstraints().getMaxNestingDepth()).isEqualTo(128);

        JsonNode root = (JsonNode) reader.read(JsonNode.class, jsonInput(jsonWithDepth(128)));
        assertThat(root.path("data").isArray()).isTrue();
        assertThatThrownBy(() -> reader.read(JsonNode.class, jsonInput(jsonWithDepth(129))))
                .isInstanceOf(HttpMessageNotReadableException.class)
                .hasRootCauseInstanceOf(StreamConstraintsException.class);

        assertThat(reader.getObjectMapper()).isNotSameAs(source);
        assertThat(mvcFactory).isNotSameAs(sourceFactory);
        assertThat(source.getFactory()).isSameAs(sourceFactory);
        assertThat(sourceFactory.streamReadConstraints()).isSameAs(sourceConstraints);
    }

    @Test
    void rejectsAStringFarAboveTheConfiguredLimit() {
        MappingJackson2HttpMessageConverter reader = readerFor(new ObjectMapper(), 256);
        String json = "{\"label\":\"" + "x".repeat(100_000) + "\"}";

        assertThatThrownBy(() -> reader.read(JsonNode.class, jsonInput(json)))
                .isInstanceOf(HttpMessageNotReadableException.class)
                .hasRootCauseInstanceOf(StreamConstraintsException.class);
    }

    @ParameterizedTest
    @ValueSource(ints = {DiagramData.MAX_BYTES - 1, DiagramData.MAX_BYTES + 1})
    void parsesDataOnBothSidesOfTheDomainLimit(int dataBytes) throws IOException {
        MappingJackson2HttpMessageConverter reader = readerFor(new ObjectMapper(), DEFAULT_HTTP_LIMIT);
        String dataTemplate = "{\"nodes\":[{\"label\":\"%s\"}],\"edges\":[]}";
        int labelLength = dataBytes - dataTemplate.formatted("").length();
        UpdateDiagramRequest request = readUpdate(reader, dataTemplate.formatted("x".repeat(labelLength)));

        assertThat(request.data().path("nodes").path(0).path("label").asText()).hasSize(labelLength);
        assertThat(request.data().toString().getBytes(StandardCharsets.UTF_8)).hasSize(dataBytes);
    }

    @Test
    void copiesTheMapperAndFactoryAndPreservesOtherReadConstraints() {
        ObjectMapper source = new ObjectMapper().registerModule(new JavaTimeModule());
        JsonFactory factory = source.getFactory();
        StreamReadConstraints original = StreamReadConstraints.builder()
                .maxNestingDepth(400)
                .maxStringLength(4096)
                .maxDocumentLength(10_000)
                .maxTokenCount(500)
                .maxNumberLength(100)
                .maxNameLength(128)
                .build();
        factory.setStreamReadConstraints(original);

        ObjectMapper mvcMapper = readerFor(source, 2048).getObjectMapper();
        StreamReadConstraints mvc = mvcMapper.getFactory().streamReadConstraints();

        assertThat(mvcMapper).isNotSameAs(source);
        assertThat(mvcMapper.getFactory()).isNotSameAs(factory);
        assertThat(source.getFactory()).isSameAs(factory);
        assertThat(factory.streamReadConstraints()).isSameAs(original);
        assertThat(mvcMapper.getRegisteredModuleIds()).containsExactlyElementsOf(source.getRegisteredModuleIds());
        assertThat(mvc.getMaxNestingDepth()).isEqualTo(200);
        assertThat(mvc.getMaxStringLength()).isEqualTo(2048);
        assertThat(mvc.getMaxDocumentLength()).isEqualTo(original.getMaxDocumentLength());
        assertThat(mvc.getMaxTokenCount()).isEqualTo(original.getMaxTokenCount());
        assertThat(mvc.getMaxNumberLength()).isEqualTo(original.getMaxNumberLength());
        assertThat(mvc.getMaxNameLength()).isEqualTo(original.getMaxNameLength());
    }

    @Test
    void addsOnlyAnMvcReaderAndLeavesExistingConvertersInOrder() {
        ObjectMapper source = new ObjectMapper();
        MappingJackson2HttpMessageConverter json = new MappingJackson2HttpMessageConverter(source);
        StringHttpMessageConverter text = new StringHttpMessageConverter();
        List<HttpMessageConverter<?>> converters = new ArrayList<>(List.of(text, json));

        config(new RequestBodyLimitProperties(DEFAULT_HTTP_LIMIT)).extendMessageConverters(converters);

        assertThat(converters).hasSize(3);
        assertThat(converters.get(0)).isSameAs(text);
        assertThat(converters.get(2)).isSameAs(json);
        MappingJackson2HttpMessageConverter reader = (MappingJackson2HttpMessageConverter) converters.get(1);
        assertThat(reader.getSupportedMediaTypes()).containsExactlyElementsOf(json.getSupportedMediaTypes());
        assertThat(reader.canRead(UpdateDiagramRequest.class, MediaType.APPLICATION_JSON)).isTrue();
        assertThat(reader.canWrite(JsonNode.class, MediaType.APPLICATION_JSON)).isFalse();
        assertThat(reader.canWrite(JsonNode.class, JsonNode.class, MediaType.APPLICATION_JSON)).isFalse();
        assertThat(json.canWrite(JsonNode.class, MediaType.APPLICATION_JSON)).isTrue();
        assertThat(json.getObjectMapper()).isSameAs(source);
    }

    @Test
    void leavesConvertersUnchangedWhenPropertiesBeanIsAbsent() {
        MappingJackson2HttpMessageConverter json = new MappingJackson2HttpMessageConverter();
        List<HttpMessageConverter<?>> converters = new ArrayList<>(List.of(json));

        config(null).extendMessageConverters(converters);

        assertThat(converters).containsExactly(json);
    }

    private static JacksonReadConstraintsConfig config(RequestBodyLimitProperties properties) {
        DefaultListableBeanFactory beans = new DefaultListableBeanFactory();
        if (properties != null) {
            beans.registerSingleton("requestBodyLimitProperties", properties);
        }
        return new JacksonReadConstraintsConfig(beans.getBeanProvider(RequestBodyLimitProperties.class));
    }

    private static MappingJackson2HttpMessageConverter readerFor(ObjectMapper source, int httpLimit) {
        List<HttpMessageConverter<?>> converters = new ArrayList<>(
                List.of(new MappingJackson2HttpMessageConverter(source)));
        config(new RequestBodyLimitProperties(httpLimit)).extendMessageConverters(converters);
        return (MappingJackson2HttpMessageConverter) converters.getFirst();
    }

    private static UpdateDiagramRequest readUpdate(MappingJackson2HttpMessageConverter reader, String data)
            throws IOException {
        String json = "{\"title\":\"Diagram\",\"diagramType\":\"UML\",\"version\":1,\"data\":" + data + "}";
        return (UpdateDiagramRequest) reader.read(UpdateDiagramRequest.class, jsonInput(json));
    }

    private static MockHttpInputMessage jsonInput(String json) {
        MockHttpInputMessage input = new MockHttpInputMessage(json.getBytes(StandardCharsets.UTF_8));
        input.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        return input;
    }

    private static String jsonWithDepth(int depth) {
        return "{\"data\":" + "[".repeat(depth - 1) + "0" + "]".repeat(depth - 1) + "}";
    }
}
