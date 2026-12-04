package com.diagramio.config;

import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class CorsPropertiesTest {

    @ParameterizedTest
    @ValueSource(strings = {"*", "https://*.example.com"})
    void rejectsWildcardOrigins(String origin) {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new CorsProperties(List.of(origin)))
                .withMessageContaining("does not support wildcards");
    }
}
