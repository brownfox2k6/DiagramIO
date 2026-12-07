package com.diagramio.infrastructure.diagram;

import com.diagramio.domain.diagram.DiagramMetadata;
import com.diagramio.domain.diagram.DiagramWriteMetadata;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

public interface DiagramJpaRepository extends JpaRepository<DiagramEntity, UUID> {

    @Query("""
            select new com.diagramio.domain.diagram.DiagramMetadata(d.id, d.ownerId, d.isPublic)
            from DiagramEntity d
            where d.id = :id
            """)
    Optional<DiagramMetadata> findMetadataById(@Param("id") UUID id);

    @Query("""
            select new com.diagramio.domain.diagram.DiagramWriteMetadata(
                d.id, d.ownerId, d.isPublic, d.version, d.createdAt)
            from DiagramEntity d
            where d.id = :id
            """)
    Optional<DiagramWriteMetadata> findWriteMetadataById(@Param("id") UUID id);

    @Transactional
    @Modifying
    @Query("delete from DiagramEntity d where d.id = :id and d.ownerId = :ownerId")
    void deleteByIdAndOwnerId(@Param("id") UUID id, @Param("ownerId") UUID ownerId);

    Page<DiagramEntity> findByOwnerId(UUID ownerId, Pageable pageable);

    Page<DiagramEntity> findByOwnerIdAndDiagramType(
            UUID ownerId, String diagramType, Pageable pageable);

    @Query("""
            select d from DiagramEntity d
            where d.ownerId = :ownerId
              and lower(d.title) like lower(concat('%', :title, '%')) escape '\\'
            """)
    Page<DiagramEntity> findByOwnerIdAndTitleContainingIgnoreCase(
            @Param("ownerId") UUID ownerId, @Param("title") String title, Pageable pageable);

    @Query("""
            select d from DiagramEntity d
            where d.ownerId = :ownerId
              and d.diagramType = :diagramType
              and lower(d.title) like lower(concat('%', :title, '%')) escape '\\'
            """)
    Page<DiagramEntity> findByOwnerIdAndDiagramTypeAndTitleContainingIgnoreCase(
            @Param("ownerId") UUID ownerId, @Param("diagramType") String diagramType, @Param("title") String title,
            Pageable pageable);

    Page<DiagramEntity> findByIsPublicTrue(Pageable pageable);

    @Query("""
            select d.id as id, d.title as title, d.diagramType as diagramType,
                   d.version as version, d.isPublic as isPublic, d.ownerId as ownerId,
                   d.updatedBy as updatedBy, d.createdAt as createdAt, d.updatedAt as updatedAt
            from DiagramEntity d
            where d.ownerId = :ownerId
            order by d.updatedAt desc, d.id desc
            """)
    List<DiagramSummaryProjection> findSummaryPageByOwnerId(
            @Param("ownerId") UUID ownerId,
            Pageable pageable);

    @Query("select count(d) from DiagramEntity d where d.ownerId = :ownerId")
    long countSummariesByOwnerId(@Param("ownerId") UUID ownerId);

    @Query("""
            select d.id as id, d.title as title, d.diagramType as diagramType,
                   d.version as version, d.isPublic as isPublic, d.ownerId as ownerId,
                   d.updatedBy as updatedBy, d.createdAt as createdAt, d.updatedAt as updatedAt
            from DiagramEntity d
            where d.ownerId = :ownerId
              and d.diagramType = :diagramType
            order by d.updatedAt desc, d.id desc
            """)
    List<DiagramSummaryProjection> findSummaryPageByOwnerIdAndDiagramType(
            @Param("ownerId") UUID ownerId,
            @Param("diagramType") String diagramType,
            Pageable pageable);

    @Query("select count(d) from DiagramEntity d where d.ownerId = :ownerId and d.diagramType = :diagramType")
    long countSummariesByOwnerIdAndDiagramType(
            @Param("ownerId") UUID ownerId,
            @Param("diagramType") String diagramType);

    @Query("""
            select d.id as id, d.title as title, d.diagramType as diagramType,
                   d.version as version, d.isPublic as isPublic, d.ownerId as ownerId,
                   d.updatedBy as updatedBy, d.createdAt as createdAt, d.updatedAt as updatedAt
            from DiagramEntity d
            where d.ownerId = :ownerId
              and lower(d.title) like lower(concat('%', :title, '%')) escape '\\'
            order by d.updatedAt desc, d.id desc
            """)
    List<DiagramSummaryProjection> findSummaryPageByOwnerIdAndTitle(
            @Param("ownerId") UUID ownerId,
            @Param("title") String title,
            Pageable pageable);

    @Query("""
            select count(d)
            from DiagramEntity d
            where d.ownerId = :ownerId
              and lower(d.title) like lower(concat('%', :title, '%')) escape '\\'
            """)
    long countSummariesByOwnerIdAndTitle(
            @Param("ownerId") UUID ownerId,
            @Param("title") String title);

    @Query("""
            select d.id as id, d.title as title, d.diagramType as diagramType,
                   d.version as version, d.isPublic as isPublic, d.ownerId as ownerId,
                   d.updatedBy as updatedBy, d.createdAt as createdAt, d.updatedAt as updatedAt
            from DiagramEntity d
            where d.ownerId = :ownerId
              and d.diagramType = :diagramType
              and lower(d.title) like lower(concat('%', :title, '%')) escape '\\'
            order by d.updatedAt desc, d.id desc
            """)
    List<DiagramSummaryProjection> findSummaryPageByOwnerIdAndDiagramTypeAndTitle(
            @Param("ownerId") UUID ownerId,
            @Param("diagramType") String diagramType,
            @Param("title") String title,
            Pageable pageable);

    @Query("""
            select count(d)
            from DiagramEntity d
            where d.ownerId = :ownerId
              and d.diagramType = :diagramType
              and lower(d.title) like lower(concat('%', :title, '%')) escape '\\'
            """)
    long countSummariesByOwnerIdAndDiagramTypeAndTitle(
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
