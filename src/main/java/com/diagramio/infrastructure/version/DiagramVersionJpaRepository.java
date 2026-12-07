package com.diagramio.infrastructure.version;

import com.diagramio.domain.version.DiagramVersionSummary;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface DiagramVersionJpaRepository extends JpaRepository<DiagramVersionEntity, UUID> {

    List<DiagramVersionEntity> findByDiagramIdOrderByVersionNumberDesc(UUID diagramId);

    Page<DiagramVersionEntity> findByDiagramIdOrderByVersionNumberDesc(UUID diagramId, Pageable pageable);

    @Query(value = """
            select new com.diagramio.domain.version.DiagramVersionSummary(
                v.id, v.diagramId, v.versionNumber, v.note, v.createdBy, v.createdAt)
            from DiagramVersionEntity v
            where v.diagramId = :diagramId
            order by v.versionNumber desc
            """,
            countQuery = "select count(v) from DiagramVersionEntity v where v.diagramId = :diagramId")
    Page<DiagramVersionSummary> findSummaryPage(@Param("diagramId") UUID diagramId, Pageable pageable);

    long countByDiagramId(UUID diagramId);


    Optional<DiagramVersionEntity> findByIdAndDiagramId(UUID id, UUID diagramId);

    @Query("""
            select new com.diagramio.domain.version.DiagramVersionSummary(
                v.id, v.diagramId, v.versionNumber, v.note, v.createdBy, v.createdAt)
            from DiagramVersionEntity v
            where v.id = :id and v.diagramId = :diagramId
            """)
    Optional<DiagramVersionSummary> findSummaryByIdAndDiagramId(
            @Param("id") UUID id, @Param("diagramId") UUID diagramId);

    @Query("select coalesce(max(v.versionNumber), 0) from DiagramVersionEntity v where v.diagramId = :diagramId")
    int maxVersionNumber(@Param("diagramId") UUID diagramId);

    /** SELECT ... FOR UPDATE: chờ đến khi giao dịch đang giữ dòng sơ đồ commit hoặc rollback. */
    @Query(value = "select id from diagrams where id = :diagramId for update", nativeQuery = true)
    List<UUID> lockDiagramRow(@Param("diagramId") UUID diagramId);
}
