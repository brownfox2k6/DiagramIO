package com.diagramio.infrastructure.cache;

import com.diagramio.domain.cache.ShareTokenCache;
import com.diagramio.domain.share.DiagramShare;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

/** Cài đặt dự phòng (No-op) cho ShareTokenCache khi cờ shareTokenCache tắt (baseline C0). */
public class NoOpShareTokenCache implements ShareTokenCache {

    @Override
    public Optional<DiagramShare> get(String shareToken) {
        return Optional.empty();
    }

    @Override
    public void put(DiagramShare share, Duration ttl) {
        // Không ghi cache khi feature flag tắt
    }

    @Override
    public void evict(String shareToken) {
        // Không xóa cache khi feature flag tắt
    }

    @Override
    public void evictByDiagramId(UUID diagramId) {
        // Không xóa cache khi feature flag tắt
    }
}
