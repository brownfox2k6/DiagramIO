package com.diagramio.domain.auth;

import java.util.Optional;
import java.util.UUID;

/** Cổng truy cập dữ liệu refresh token; tầng infrastructure cài đặt bằng JPA. */
public interface RefreshTokenRepository {

    Optional<RefreshToken> findByTokenHash(String tokenHash);

    /** Khóa dòng gốc của phiên, sau đó đọc trạng thái token. Gọi trong một transaction. */
    Optional<RefreshToken> findByTokenHashForFamilyUpdate(String tokenHash);

    boolean revokeIfActive(UUID id);

    int revokeAllByFamilyId(UUID familyId);

    RefreshToken save(RefreshToken refreshToken);
}
