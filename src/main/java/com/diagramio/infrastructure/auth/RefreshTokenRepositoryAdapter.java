package com.diagramio.infrastructure.auth;

import com.diagramio.domain.auth.RefreshToken;
import com.diagramio.domain.auth.RefreshTokenRepository;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Repository;

/** Cài đặt RefreshTokenRepository của domain bằng Spring Data JPA. */
@Repository
public class RefreshTokenRepositoryAdapter implements RefreshTokenRepository {

    private final RefreshTokenJpaRepository jpaRepository;

    public RefreshTokenRepositoryAdapter(RefreshTokenJpaRepository jpaRepository) {
        this.jpaRepository = jpaRepository;
    }

    @Override
    public Optional<RefreshToken> findByTokenHash(String tokenHash) {
        return jpaRepository.findByTokenHash(tokenHash).map(RefreshTokenEntity::toDomain);
    }

    @Override
    public Optional<RefreshToken> findByTokenHashForFamilyUpdate(String tokenHash) {
        // Đọc bằng statement mới sau khi lấy khóa để thấy trạng thái mà transaction trước vừa commit.
        return jpaRepository.lockFamilyByTokenHash(tokenHash).flatMap(id -> findByTokenHash(tokenHash));
    }

    @Override
    public boolean revokeIfActive(UUID id) {
        return jpaRepository.revokeIfActive(id) == 1;
    }

    @Override
    public int revokeAllByFamilyId(UUID familyId) {
        return jpaRepository.revokeAllByFamilyId(familyId);
    }

    @Override
    public RefreshToken save(RefreshToken refreshToken) {
        return jpaRepository.save(RefreshTokenEntity.fromDomain(refreshToken)).toDomain();
    }
}
