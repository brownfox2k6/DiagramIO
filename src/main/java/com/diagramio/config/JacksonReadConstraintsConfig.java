package com.diagramio.config;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration(proxyBeanMethods = false)
class JacksonReadConstraintsConfig implements WebMvcConfigurer {

    private static final int MAX_NESTING_DEPTH = 200;

    private final ObjectProvider<RequestBodyLimitProperties> propertiesProvider;

    JacksonReadConstraintsConfig(ObjectProvider<RequestBodyLimitProperties> propertiesProvider) {
        this.propertiesProvider = propertiesProvider;
    }

    @Override
    public void extendMessageConverters(List<HttpMessageConverter<?>> converters) {
        RequestBodyLimitProperties properties = propertiesProvider.getIfAvailable();
        if (properties == null) {
            return;
        }

        // Boot can share its converters with REST clients. Put the reader only in MVC's list.
        for (int index = 0; index < converters.size(); index++) {
            if (converters.get(index) instanceof MappingJackson2HttpMessageConverter converter) {
                converters.add(index, new MvcJsonReader(converter, properties.maxRequestBodyBytes()));
                index++;
            }
        }
    }

    private static final class MvcJsonReader extends MappingJackson2HttpMessageConverter {

        private MvcJsonReader(MappingJackson2HttpMessageConverter source, int maxRequestBodyBytes) {
            super(copyWithReadConstraints(source.getObjectMapper(), maxRequestBodyBytes));
            setSupportedMediaTypes(source.getSupportedMediaTypes());
        }

        @Override
        public boolean canWrite(Class<?> clazz, MediaType mediaType) {
            return false;
        }
    }

    private static ObjectMapper copyWithReadConstraints(ObjectMapper source, int maxRequestBodyBytes) {
        ObjectMapper mapper = source.copy();
        JsonFactory factory = mapper.getFactory();
        StreamReadConstraints current = factory.streamReadConstraints();
        factory.setStreamReadConstraints(current.rebuild()
                .maxNestingDepth(Math.min(current.getMaxNestingDepth(), MAX_NESTING_DEPTH))
                .maxStringLength(Math.min(current.getMaxStringLength(), maxRequestBodyBytes))
                .build());
        return mapper;
    }
}
