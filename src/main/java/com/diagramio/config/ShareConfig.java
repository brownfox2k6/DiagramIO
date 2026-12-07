package com.diagramio.config;

import com.diagramio.domain.FeatureFlags;
import com.diagramio.domain.cache.DiagramCache;
import com.diagramio.domain.cache.ShareTokenCache;
import com.diagramio.domain.diagram.DiagramRepository;
import com.diagramio.domain.share.ShareService;
import com.diagramio.domain.share.DiagramShareRepository;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Đăng ký các Bean cho Domain Services.
 * Tuân thủ Clean Architecture: Domain không dùng @Service hay annotation của Spring,
 * việc khởi tạo service được thực hiện tập trung tại tầng Config.
 */
@Configuration
public class ShareConfig {

    @Bean
    public ShareService shareService(DiagramShareRepository shareRepository, DiagramRepository diagramRepository,
                                     FeatureFlags featureFlags, DiagramCache diagramCache,
                                     ShareTokenCache shareTokenCache, CacheProperties cacheProperties) {
        return new ShareService(shareRepository, diagramRepository, featureFlags,
                diagramCache, cacheProperties.diagramTtl(),
                shareTokenCache, cacheProperties.shareTokenTtl());
    }
}
