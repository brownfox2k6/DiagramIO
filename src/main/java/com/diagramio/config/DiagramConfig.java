package com.diagramio.config;

import com.diagramio.domain.FeatureFlags;
import com.diagramio.domain.cache.DiagramCache;
import com.diagramio.domain.cache.ShareTokenCache;
import com.diagramio.domain.diagram.DiagramRepository;
import com.diagramio.domain.diagram.DiagramService;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class DiagramConfig {

    @Bean
    public DiagramService diagramService(DiagramRepository diagramRepository, FeatureFlags featureFlags,
                                         DiagramCache diagramCache, ShareTokenCache shareTokenCache,
                                         CacheProperties cacheProperties) {
        return new DiagramService(diagramRepository, featureFlags, diagramCache,
                cacheProperties.diagramTtl(), shareTokenCache);
    }
}
