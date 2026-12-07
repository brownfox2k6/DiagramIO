package com.diagramio.domain.diagram;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.diagramio.domain.exception.InvalidInputException;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class DiagramDataTest {

    @Test
    void ofAcceptsObjectWithNodesAndEdgesArrays() {
        String json = "{\"nodes\": [{\"id\": \"n1\"}], \"edges\": [], \"meta\": {\"zoom\": 1}}";

        assertThat(DiagramData.of(json).json()).isEqualTo(json);
    }

    @Test
    void ofRejectsWrongStructure() {
        for (String json : new String[] {"{\"foo\": 1}", "{\"nodes\": \"abc\", \"edges\": []}",
                "{\"nodes\": []}", "\"{\\\"nodes\\\": []}\"", "[]", "not json", "", "   ", null}) {
            assertThatThrownBy(() -> DiagramData.of(json))
                    .as(String.valueOf(json))
                    .isInstanceOf(InvalidInputException.class)
                    .hasMessageStartingWith("data must be");
        }
    }

    @Test
    void ofRejectsMoreThanTwoMegabytes() {
        String padding = "x".repeat(DiagramData.MAX_BYTES);
        String json = "{\"nodes\": [], \"edges\": [], \"pad\": \"" + padding + "\"}";

        assertThatThrownBy(() -> DiagramData.of(json))
                .isInstanceOf(InvalidInputException.class)
                .hasMessage("data must not exceed 2 MB");
    }

    @Test
    void emptyIsValidAndMatchesSpecDefault() {
        assertThat(DiagramData.of(DiagramData.EMPTY.json())).isEqualTo(DiagramData.EMPTY);
        assertThat(DiagramData.EMPTY.json()).isEqualTo("{\"nodes\": [], \"edges\": []}");
    }

    @Test
    void fromStorageSkipsValidationButRejectsNull() {
        assertThat(DiagramData.fromStorage("{}").json()).isEqualTo("{}");
        assertThatThrownBy(() -> DiagramData.fromStorage(null)).isInstanceOf(NullPointerException.class);
    }

    @Test
    void equalityFollowsJsonText() {
        assertThat(DiagramData.fromStorage("{\"nodes\": [], \"edges\": []}")).isEqualTo(DiagramData.EMPTY);
        assertThat(DiagramData.fromStorage("{\"nodes\":[],\"edges\":[]}")).isNotEqualTo(DiagramData.EMPTY);
    }

    @Test
    void ofPreservesValidJsonWithUnicode() {
        String json = "{\"nodes\":[{\"label\":\"Tiếng Việt 🙂\"}],\"edges\":[]}";

        assertThat(DiagramData.of(json).json()).isEqualTo(json);
    }

    @ParameterizedTest
    @ValueSource(strings = {"x", "é"})
    void ofAcceptsExactlyTwoMebibytes(String paddingUnit) {
        String json = jsonWithByteSize(DiagramData.MAX_BYTES, paddingUnit);

        assertThat(json.getBytes(StandardCharsets.UTF_8)).hasSize(2_097_152);
        assertThat(DiagramData.of(json).json()).isEqualTo(json);
    }

    @ParameterizedTest
    @ValueSource(strings = {"x", "é"})
    void ofRejectsExactlyOneByteOverTwoMebibytes(String paddingUnit) {
        String json = jsonWithByteSize(DiagramData.MAX_BYTES + 1, paddingUnit);

        assertThat(json.getBytes(StandardCharsets.UTF_8)).hasSize(2_097_153);
        assertThatThrownBy(() -> DiagramData.of(json))
                .isInstanceOf(InvalidInputException.class)
                .hasMessage("data must not exceed 2 MB");
    }

    @Test
    void ofAcceptsDepth200IncludingTheRootObject() {
        String json = jsonWithDepth(200);

        assertThat(DiagramData.of(json).json()).isEqualTo(json);
    }

    @ParameterizedTest
    @ValueSource(ints = {201, 1000})
    void ofRejectsExcessiveDepthEvenBelowTheByteLimit(int depth) {
        String json = jsonWithDepth(depth);

        assertThat(json.getBytes(StandardCharsets.UTF_8).length).isLessThan(DiagramData.MAX_BYTES);
        assertThatThrownBy(() -> DiagramData.of(json))
                .isInstanceOf(InvalidInputException.class)
                .hasMessage("data must be valid JSON");
    }

    @Test
    void fromStoragePreservesDataAboveTheNewDepthLimit() {
        String json = jsonWithDepth(201);

        assertThat(DiagramData.fromStorage(json).json()).isEqualTo(json);
    }

    private static String jsonWithByteSize(int targetBytes, String paddingUnit) {
        String template = "{\"nodes\":[],\"edges\":[],\"pad\":\"%s\"}";
        int paddingBytes = targetBytes - template.formatted("").getBytes(StandardCharsets.UTF_8).length;
        int unitBytes = paddingUnit.getBytes(StandardCharsets.UTF_8).length;
        String padding = paddingUnit.repeat(paddingBytes / unitBytes) + "x".repeat(paddingBytes % unitBytes);
        return template.formatted(padding);
    }

    private static String jsonWithDepth(int depth) {
        return "{\"nodes\":[],\"edges\":[],\"meta\":" + "[".repeat(depth - 1) + "0" + "]".repeat(depth - 1) + "}";
    }
}
