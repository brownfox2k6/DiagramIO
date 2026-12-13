package com.diagramio.config;

import com.diagramio.domain.FeatureFlags;
import org.springframework.boot.autoconfigure.web.ServerProperties;
import org.springframework.boot.web.server.Compression;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;

@Configuration(proxyBeanMethods = false)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
class GzipResponseConfig {

    @Bean
    FilterRegistrationBean<GzipResponseLengthFilter> gzipResponseLengthFilter(
            FeatureFlags featureFlags, ServerProperties serverProperties) {
        Compression compression = serverProperties.getCompression();
        boolean enabled = featureFlags.gzip() && compression.getEnabled();
        int threshold = enabled ? Math.toIntExact(compression.getMinResponseSize().toBytes()) : 0;
        FilterRegistrationBean<GzipResponseLengthFilter> registration = new FilterRegistrationBean<>(
                new GzipResponseLengthFilter(threshold, compression.getMimeTypes()));
        registration.setEnabled(threshold > 0);
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 1);
        return registration;
    }
}
