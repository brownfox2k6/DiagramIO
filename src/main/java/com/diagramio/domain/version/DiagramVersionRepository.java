package com.diagramio.domain.version;

import com.diagramio.domain.diagram.Diagram;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Chỉ thêm và đọc: không có update/delete để giữ snapshot bất biến. */
public interface DiagramVersionRepository {

    /**
     * Khóa dòng sơ đồ đến hết transaction hiện tại. Các yêu cầu lưu/khôi phục phiên bản
     * của cùng một sơ đồ vì vậy xếp hàng lần lượt thay vì tranh nhau số thứ tự rồi bị 409.
     */
    void lockDiagram(UUID diagramId);

    /** Thêm snapshot mới; ném ConflictException nếu versionNumber đã tồn tại cho sơ đồ. */
    DiagramVersion save(DiagramVersion version);

    /** Các snapshot của sơ đồ, mới nhất trước. */
    List<DiagramVersion> findByDiagramId(UUID diagramId);

    List<DiagramVersionSummary> findSummariesByDiagramId(UUID diagramId);

    DiagramVersionSummaryPage findLegacyPageByDiagramId(UUID diagramId, int page, int size);

    DiagramVersionSummaryPage findSummaryPageByDiagramId(UUID diagramId, int page, int size);

    long countByDiagramId(UUID diagramId);

    Optional<DiagramVersion> findByIdAndDiagramId(UUID id, UUID diagramId);

    Optional<DiagramVersionSummary> findSummaryByIdAndDiagramId(UUID id, UUID diagramId);

    /** Chép trực tiếp cột data từ diagrams sang snapshot mới trong PostgreSQL và trả lại bản ghi đã lưu. */
    DiagramVersion copySnapshotFromDiagram(
            UUID versionId, UUID diagramId, int versionNumber, String note, UUID createdBy, Instant createdAt);

    /** Chép trực tiếp cột data từ diagrams sang snapshot sao lưu trong PostgreSQL mà không kéo JSONB về JVM. */
    DiagramVersionSummary copyBackupFromDiagram(
            UUID versionId, UUID diagramId, int versionNumber, String note, UUID createdBy, Instant createdAt);

    /** Chép trực tiếp data từ snapshot mục tiêu sang bảng diagrams trong PostgreSQL và tăng version lên 1. */
    Diagram restoreDiagramFromVersion(UUID diagramId, UUID versionId, UUID updatedBy, Instant updatedAt);

    /** Số thứ tự snapshot lớn nhất của sơ đồ, 0 nếu chưa có. */
    int maxVersionNumber(UUID diagramId);
}
