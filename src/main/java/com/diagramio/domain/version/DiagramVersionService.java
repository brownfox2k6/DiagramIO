package com.diagramio.domain.version;

import static com.diagramio.domain.diagram.DiagramService.MAX_PAGE_SIZE;

import com.diagramio.domain.FeatureFlags;
import com.diagramio.domain.TransactionRunner;
import com.diagramio.domain.access.Caller;
import com.diagramio.domain.access.DiagramAccess;
import com.diagramio.domain.access.Permission;
import com.diagramio.domain.cache.DiagramCache;
import com.diagramio.domain.diagram.Diagram;
import com.diagramio.domain.diagram.DiagramRepository;
import com.diagramio.domain.diagram.DiagramWriteMetadata;
import com.diagramio.domain.exception.InvalidInputException;
import com.diagramio.domain.exception.NotFoundException;
import com.diagramio.domain.exception.OptimisticLockConflictException;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Lưu phiên bản (snapshot) và khôi phục sơ đồ về một phiên bản cũ.
 * Lưu/khôi phục khóa dòng sơ đồ trước khi đọc, nên các yêu cầu đồng thời được xếp hàng
 * và xử lý lần lượt: số thứ tự phiên bản tăng tuyến tính, snapshot luôn chụp trạng thái mới nhất.
 */
public class DiagramVersionService {

    public static final int MAX_NOTE_LENGTH = 255;

    private final DiagramRepository diagramRepository;
    private final DiagramAccess access;
    private final DiagramVersionRepository versionRepository;
    private final TransactionRunner transactionRunner;
    private final Clock clock;
    private final FeatureFlags featureFlags;
    private final DiagramCache diagramCache;

    public DiagramVersionService(DiagramRepository diagramRepository,
                                 DiagramVersionRepository versionRepository,
                                 TransactionRunner transactionRunner,
                                 Clock clock,
                                 FeatureFlags featureFlags) {
        this(diagramRepository, versionRepository, transactionRunner, clock, featureFlags, DiagramCache.NO_OP);
    }

    public DiagramVersionService(DiagramRepository diagramRepository,
                                 DiagramVersionRepository versionRepository,
                                 TransactionRunner transactionRunner,
                                 Clock clock,
                                 FeatureFlags featureFlags,
                                 DiagramCache diagramCache) {
        this.diagramRepository = diagramRepository;
        this.access = new DiagramAccess(diagramRepository, featureFlags);
        this.versionRepository = versionRepository;
        this.transactionRunner = transactionRunner;
        this.clock = clock;
        this.featureFlags = featureFlags;
        this.diagramCache = Objects.requireNonNull(diagramCache, "diagramCache must not be null");
    }

    public List<DiagramVersionSummary> listVersions(UUID diagramId, Caller caller) {
        access.requireAccess(diagramId, caller, Permission.VIEW_HISTORY);
        if (featureFlags.listProjection()) {
            return versionRepository.findSummariesByDiagramId(diagramId);
        }
        return versionRepository.findByDiagramId(diagramId).stream()
                .map(DiagramVersionSummary::from)
                .toList();
    }

    public DiagramVersionSummaryPage listVersionPage(UUID diagramId, Caller caller, Integer page, Integer size) {
        access.requireAccess(diagramId, caller, Permission.VIEW_HISTORY);
        if (page == null || size == null || page < 0 || size < 1 || size > MAX_PAGE_SIZE) {
            throw new InvalidInputException("page and size are required together; page must be non-negative "
                    + "and size must be between 1 and " + MAX_PAGE_SIZE);
        }
        // Snapshot numbers start at 1 and are unique per diagram, so this offset is past the end.
        if ((long) page * size > Integer.MAX_VALUE) {
            return new DiagramVersionSummaryPage(List.of(), versionRepository.countByDiagramId(diagramId));
        }
        if (featureFlags.listProjection()) {
            return versionRepository.findSummaryPageByDiagramId(diagramId, page, size);
        }
        return versionRepository.findLegacyPageByDiagramId(diagramId, page, size);
    }

    public DiagramVersion getVersion(UUID diagramId, UUID versionId, Caller caller) {
        access.requireAccess(diagramId, caller, Permission.VIEW_HISTORY);
        return findVersion(diagramId, versionId);
    }

    /**
     * expectedVersion (không bắt buộc) là version sơ đồ mà client đang thấy, ví dụ version vừa nhận
     * sau khi PUT. Nếu người khác đã sửa chen vào giữa hai lần gọi thì trả 409 thay vì chụp nhầm
     * nội dung của họ. Kiểm tra sau khi khóa dòng nên không ai chen được giữa lúc so và lúc chụp.
     */
    public DiagramVersion createVersion(UUID diagramId, String note, Integer expectedVersion, Caller caller) {
        if (note != null && note.length() > MAX_NOTE_LENGTH) {
            throw new InvalidInputException("note must not exceed " + MAX_NOTE_LENGTH + " characters");
        }
        return transactionRunner.inTransaction(() -> {
            versionRepository.lockDiagram(diagramId);
            if (featureFlags.writeOptimization()) {
                DiagramWriteMetadata diagram = access.requireWriteMetadata(diagramId, caller, Permission.EDIT);
                checkExpectedVersion(diagramId, expectedVersion, diagram.version());
                return versionRepository.copySnapshotFromDiagram(
                        UUID.randomUUID(), diagramId, nextVersionNumber(diagramId),
                        note, caller.userId(), nowMicros());
            }
            Diagram diagram = access.require(diagramId, caller, Permission.EDIT);
            checkExpectedVersion(diagramId, expectedVersion, diagram.getVersion());
            return snapshot(diagram, note, caller);
        });
    }

    /**
     * Sao lưu trạng thái hiện tại thành một snapshot, rồi chép dữ liệu của phiên bản được chọn
     * vào sơ đồ. Cả hai bước nằm trong cùng một transaction. Version của sơ đồ được tầng
     * persistence (@Version) kiểm tra và tăng lên 1, giống luồng cập nhật sơ đồ.
     */
    public RestoreResult restore(UUID diagramId, UUID versionId, Caller caller) {
        RestoreResult result = transactionRunner.inTransaction(() -> {
            versionRepository.lockDiagram(diagramId);
            if (featureFlags.writeOptimization()) {
                access.requireWriteMetadata(diagramId, caller, Permission.EDIT);
                DiagramVersionSummary target = versionRepository.findSummaryByIdAndDiagramId(versionId, diagramId)
                        .orElseThrow(() -> new NotFoundException("Version not found: " + versionId));
                Instant now = nowMicros();
                DiagramVersionSummary backup = versionRepository.copyBackupFromDiagram(
                        UUID.randomUUID(), diagramId, nextVersionNumber(diagramId),
                        backupNote(target.versionNumber()), caller.userId(), now);
                Diagram restored = versionRepository.restoreDiagramFromVersion(
                        diagramId, versionId, caller.userId(), now);
                return new RestoreResult(restored, backup);
            }
            Diagram diagram = access.require(diagramId, caller, Permission.EDIT);
            DiagramVersion target = findVersion(diagramId, versionId);

            DiagramVersion backup = snapshot(diagram, backupNote(target.versionNumber()), caller);

            diagram.replaceContent(target.data(), caller.userId(), Instant.now(clock));
            Diagram restored = diagramRepository.save(diagram);
            return new RestoreResult(restored, DiagramVersionSummary.from(backup));
        });
        if (featureFlags.readCache()) {
            diagramCache.evict(diagramId);
        }
        return result;
    }

    private DiagramVersion snapshot(Diagram diagram, String note, Caller caller) {
        DiagramVersion version = new DiagramVersion(UUID.randomUUID(), diagram.getId(),
                nextVersionNumber(diagram.getId()), diagram.getData(), note, caller.userId(), Instant.now(clock));
        return versionRepository.save(version);
    }

    private void checkExpectedVersion(UUID diagramId, Integer expectedVersion, Integer currentVersion) {
        if (expectedVersion != null && !expectedVersion.equals(currentVersion)) {
            throw new OptimisticLockConflictException(diagramId, expectedVersion, currentVersion);
        }
    }

    private int nextVersionNumber(UUID diagramId) {
        return versionRepository.maxVersionNumber(diagramId) + 1;
    }

    private Instant nowMicros() {
        return Instant.now(clock).truncatedTo(ChronoUnit.MICROS);
    }

    private static String backupNote(int versionNumber) {
        return "Auto backup before restoring version " + versionNumber;
    }

    private DiagramVersion findVersion(UUID diagramId, UUID versionId) {
        return versionRepository.findByIdAndDiagramId(versionId, diagramId)
                .orElseThrow(() -> new NotFoundException("Version not found: " + versionId));
    }

}
