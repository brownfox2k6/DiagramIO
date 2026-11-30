package com.diagramio.infrastructure.diagram;

import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface DiagramJpaRepository extends JpaRepository<DiagramEntity, UUID> {

    Page<DiagramEntity> findByOwnerId(UUID ownerId, Pageable pageable);

    Page<DiagramEntity> findByOwnerIdAndDiagramType(
            UUID ownerId, String diagramType, Pageable pageable);

    Page<DiagramEntity> findByOwnerIdAndTitleContainingIgnoreCase(
            UUID ownerId, String title, Pageable pageable);

    Page<DiagramEntity> findByOwnerIdAndDiagramTypeAndTitleContainingIgnoreCase(
            UUID ownerId, String diagramType, String title,
            Pageable pageable);

    Page<DiagramEntity> findByIsPublicTrue(Pageable pageable);

    @Query("""
            select d.id as id, d.title as title, d.diagramType as diagramType,
                   d.version as version, d.isPublic as isPublic, d.ownerId as ownerId,
                   d.updatedBy as updatedBy, d.createdAt as createdAt, d.updatedAt as updatedAt
            from DiagramEntity d
            where d.ownerId = :ownerId
              and (:diagramType is null or d.diagramType = :diagramType)
              and (:title = '' or lower(d.title) like lower(concat('%', :title, '%')) escape '!')
            order by d.updatedAt desc, d.id desc
            """)
    List<DiagramSummaryProjection> findSummaryPageByOwnerId(
            @Param("ownerId") UUID ownerId,
            @Param("diagramType") String diagramType,
            @Param("title") String title,
            Pageable pageable);

    @Query("""
            select count(d)
            from DiagramEntity d
            where d.ownerId = :ownerId
              and (:diagramType is null or d.diagramType = :diagramType)
              and (:title = '' or lower(d.title) like lower(concat('%', :title, '%')) escape '!')
            """)
    long countSummariesByOwnerId(
            @Param("ownerId") UUID ownerId,
            @Param("diagramType") String diagramType,
            @Param("title") String title);

    @Query("""
            select d.id as id, d.title as title, d.diagramType as diagramType,
                   d.version as version, d.isPublic as isPublic, d.ownerId as ownerId,
                   d.updatedBy as updatedBy, d.createdAt as createdAt, d.updatedAt as updatedAt
            from DiagramEntity d
            where d.isPublic = true
            order by d.updatedAt desc, d.id desc
            """)
    List<DiagramSummaryProjection> findPublicSummaryPage(Pageable pageable);

    @Query("select count(d) from DiagramEntity d where d.isPublic = true")
    long countPublicSummaries();
}
