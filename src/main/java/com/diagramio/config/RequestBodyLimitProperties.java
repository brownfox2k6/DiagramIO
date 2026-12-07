package com.diagramio.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "diagramio.security")
public record RequestBodyLimitProperties(int maxRequestBodyBytes) {

    public RequestBodyLimitProperties {
        if (maxRequestBodyBytes <= 0) {
            throw new IllegalArgumentException("diagramio.security.max-request-body-bytes must be positive");
        }
    }
}
