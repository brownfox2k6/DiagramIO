package com.diagramio.infrastructure.auth;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

public interface RefreshTokenJpaRepository extends JpaRepository<RefreshTokenEntity, UUID> {

    Optional<RefreshTokenEntity> findByTokenHash(String tokenHash);

    @Query(value = """
            SELECT root.id
            FROM refresh_tokens presented
            JOIN refresh_tokens root ON root.id = presented.family_id
            WHERE presented.token_hash = :tokenHash
            FOR UPDATE OF root
            """, nativeQuery = true)
    Optional<UUID> lockFamilyByTokenHash(String tokenHash);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE RefreshTokenEntity t SET t.revoked = true WHERE t.id = :id AND t.revoked = false")
    int revokeIfActive(UUID id);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE RefreshTokenEntity t SET t.revoked = true WHERE t.familyId = :familyId AND t.revoked = false")
    int revokeAllByFamilyId(UUID familyId);
}
