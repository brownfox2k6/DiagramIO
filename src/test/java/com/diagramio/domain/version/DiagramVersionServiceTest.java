package com.diagramio.domain.version;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.diagramio.domain.FeatureFlags;
import com.diagramio.domain.TransactionRunner;
import com.diagramio.domain.access.Caller;
import com.diagramio.domain.access.ShareRole;
import com.diagramio.domain.cache.DiagramCache;
import com.diagramio.domain.diagram.Diagram;
import com.diagramio.domain.diagram.DiagramData;
import com.diagramio.domain.diagram.DiagramRepository;
import com.diagramio.domain.diagram.DiagramType;
import com.diagramio.domain.diagram.DiagramWriteMetadata;
import com.diagramio.domain.exception.ForbiddenException;
import com.diagramio.domain.exception.InvalidInputException;
import com.diagramio.domain.exception.NotFoundException;
import com.diagramio.domain.exception.OptimisticLockConflictException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

class DiagramVersionServiceTest {

    private static final Instant NOW = Instant.parse("2026-10-24T10:00:00Z");
    private static final DiagramData CURRENT_DATA = DiagramData.fromStorage("{\"nodes\": [{\"id\": \"current\"}], \"edges\": []}");
    private static final DiagramData OLD_DATA = DiagramData.fromStorage("{\"nodes\": [{\"id\": \"old\"}], \"edges\": []}");

    private final DiagramRepository diagramRepository = mock(DiagramRepository.class);
    private final DiagramVersionRepository versionRepository = mock(DiagramVersionRepository.class);
    private final TransactionRunner inlineTransaction = new TransactionRunner() {
        @Override
        public <T> T inTransaction(java.util.function.Supplier<T> work) {
            return work.get();
        }
    };
    private final DiagramVersionService service = new DiagramVersionService(diagramRepository, versionRepository,
            inlineTransaction, Clock.fixed(NOW, ZoneOffset.UTC), FeatureFlags.allDisabled());

    private final UUID ownerId = UUID.randomUUID();
    private final UUID diagramId = UUID.randomUUID();
    private Diagram diagram;

    @BeforeEach
    void setUp() {
        diagram = new Diagram(diagramId, "Shop ERD", DiagramType.ERD, CURRENT_DATA, 5, false, ownerId, ownerId,
                NOW.minusSeconds(3600), NOW.minusSeconds(60));
        when(diagramRepository.findById(diagramId)).thenReturn(Optional.of(diagram));
        when(versionRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(diagramRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
    }

    // ---------- createVersion ----------

    @Test
    void ownerCreatesSnapshotOfCurrentDataWithNextNumber() {
        when(versionRepository.maxVersionNumber(diagramId)).thenReturn(3);

        DiagramVersion created = service.createVersion(diagramId, "Bản thiết kế ERD Pha 1", null, Caller.user(ownerId));

        assertThat(created.diagramId()).isEqualTo(diagramId);
        assertThat(created.versionNumber()).isEqualTo(4);
        assertThat(created.data()).isEqualTo(CURRENT_DATA);
        assertThat(created.note()).isEqualTo("Bản thiết kế ERD Pha 1");
        assertThat(created.createdBy()).isEqualTo(ownerId);
        assertThat(created.createdAt()).isEqualTo(NOW);
        assertThat(created.id()).isNotNull();
    }

    @Test
    void createAndRestoreLockTheDiagramBeforeReadingIt() {
        UUID versionId = UUID.randomUUID();
        when(versionRepository.findByIdAndDiagramId(versionId, diagramId))
                .thenReturn(Optional.of(version(versionId, 1, OLD_DATA)));

        service.createVersion(diagramId, "x", null, Caller.user(ownerId));
        service.restore(diagramId, versionId, Caller.user(ownerId));

        InOrder order = inOrder(versionRepository, diagramRepository);
        order.verify(versionRepository).lockDiagram(diagramId);
        order.verify(diagramRepository).findById(diagramId);
        order.verify(versionRepository).lockDiagram(diagramId);
        order.verify(diagramRepository).findById(diagramId);
    }

    @Test
    void snapshotWithMatchingVersionSucceeds() {
        DiagramVersion created = service.createVersion(diagramId, "Bản của An", 5, Caller.user(ownerId));

        assertThat(created.data()).isEqualTo(CURRENT_DATA);
    }

    @Test
    void snapshotRejectsStaleVersionSoItNeverCapturesSomeoneElsesEdit() {
        // client vừa PUT xong và thấy version 4, nhưng người khác đã sửa chen vào (hiện là 5)
        assertThatThrownBy(() -> service.createVersion(diagramId, "Bản của An", 4, Caller.user(ownerId)))
                .isInstanceOf(OptimisticLockConflictException.class);
        verify(versionRepository, never()).save(any());
    }

    @Test
    void firstSnapshotGetsNumberOne() {
        when(versionRepository.maxVersionNumber(diagramId)).thenReturn(0);

        DiagramVersion created = service.createVersion(diagramId, null, null, Caller.user(ownerId));

        assertThat(created.versionNumber()).isEqualTo(1);
        assertThat(created.note()).isNull();
    }

    @Test
    void editShareCanCreateSnapshotWithoutUser() {
        DiagramVersion created = service.createVersion(diagramId, "edit link", null,
                Caller.shareToken(diagramId, ShareRole.EDIT));

        assertThat(created.createdBy()).isNull();
        verify(versionRepository).save(any());
    }

    @Test
    void viewShareCannotCreateSnapshot() {
        assertThatThrownBy(() -> service.createVersion(diagramId, "x", null, Caller.shareToken(diagramId, ShareRole.VIEW)))
                .isInstanceOf(ForbiddenException.class);
        verify(versionRepository, never()).save(any());
    }

    @Test
    void strangerCannotCreateSnapshotEvenOnPublicDiagram() {
        diagram.setPublic(true);

        assertThatThrownBy(() -> service.createVersion(diagramId, "x", null, Caller.user(UUID.randomUUID())))
                .isInstanceOf(ForbiddenException.class);
        verify(versionRepository, never()).save(any());
    }

    @Test
    void noteLongerThan255IsRejected() {
        String note = "a".repeat(256);

        assertThatThrownBy(() -> service.createVersion(diagramId, note, null, Caller.user(ownerId)))
                .isInstanceOf(InvalidInputException.class);
        verify(versionRepository, never()).save(any());
    }

    @Test
    void createOnMissingDiagramIs404() {
        UUID missing = UUID.randomUUID();
        when(diagramRepository.findById(missing)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.createVersion(missing, "x", null, Caller.user(ownerId)))
                .isInstanceOf(NotFoundException.class);
    }

    // ---------- list / get ----------

    @Test
    void viewerCanListVersions() {
        DiagramVersion v = version(UUID.randomUUID(), 1, OLD_DATA);
        when(versionRepository.findByDiagramId(diagramId)).thenReturn(List.of(v));

        assertThat(service.listVersions(diagramId, Caller.shareToken(diagramId, ShareRole.VIEW)))
                .containsExactly(DiagramVersionSummary.from(v));
    }

    @Test
    void strangerCannotListVersionsOfPublicDiagram() {
        diagram.setPublic(true);

        assertThatThrownBy(() -> service.listVersions(diagramId, Caller.user(UUID.randomUUID())))
                .isInstanceOf(ForbiddenException.class);
    }

    @Test
    void getVersionReturnsSnapshot() {
        UUID versionId = UUID.randomUUID();
        DiagramVersion v = version(versionId, 2, OLD_DATA);
        when(versionRepository.findByIdAndDiagramId(versionId, diagramId)).thenReturn(Optional.of(v));

        assertThat(service.getVersion(diagramId, versionId, Caller.user(ownerId))).isEqualTo(v);
    }

    @Test
    void versionOfAnotherDiagramIs404() {
        UUID versionId = UUID.randomUUID();
        when(versionRepository.findByIdAndDiagramId(versionId, diagramId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getVersion(diagramId, versionId, Caller.user(ownerId)))
                .isInstanceOf(NotFoundException.class);
    }

    // ---------- restore ----------

    @Test
    void restoreBacksUpCurrentStateThenCopiesSnapshotIntoDiagram() {
        UUID versionId = UUID.randomUUID();
        when(versionRepository.findByIdAndDiagramId(versionId, diagramId))
                .thenReturn(Optional.of(version(versionId, 2, OLD_DATA)));
        when(versionRepository.maxVersionNumber(diagramId)).thenReturn(7);

        RestoreResult result = service.restore(diagramId, versionId, Caller.user(ownerId));

        InOrder order = inOrder(versionRepository, diagramRepository);
        ArgumentCaptor<DiagramVersion> backup = ArgumentCaptor.forClass(DiagramVersion.class);
        order.verify(versionRepository).save(backup.capture());
        order.verify(diagramRepository).save(diagram);

        assertThat(backup.getValue().data()).isEqualTo(CURRENT_DATA);
        assertThat(backup.getValue().versionNumber()).isEqualTo(8);
        assertThat(backup.getValue().note()).isEqualTo("Auto backup before restoring version 2");

        assertThat(result.diagram().getData()).isEqualTo(OLD_DATA);
        // Gửi đúng version đã đọc; tầng persistence (@Version) đối chiếu và tăng lên 1
        assertThat(result.diagram().getVersion()).isEqualTo(5);
        assertThat(result.diagram().getUpdatedAt()).isEqualTo(NOW);
        assertThat(result.diagram().getUpdatedBy()).isEqualTo(ownerId);
        assertThat(result.backup()).isEqualTo(DiagramVersionSummary.from(backup.getValue()));
    }

    @Test
    void editShareCanRestore() {
        UUID versionId = UUID.randomUUID();
        when(versionRepository.findByIdAndDiagramId(versionId, diagramId))
                .thenReturn(Optional.of(version(versionId, 1, OLD_DATA)));

        RestoreResult result = service.restore(diagramId, versionId, Caller.shareToken(diagramId, ShareRole.EDIT));

        assertThat(result.diagram().getData()).isEqualTo(OLD_DATA);
        assertThat(result.diagram().getUpdatedBy()).isNull();
    }

    @Test
    void viewerCannotRestoreAndNothingIsWritten() {
        UUID versionId = UUID.randomUUID();

        assertThatThrownBy(() -> service.restore(diagramId, versionId, Caller.shareToken(diagramId, ShareRole.VIEW)))
                .isInstanceOf(ForbiddenException.class);
        verify(versionRepository, never()).save(any());
        verify(diagramRepository, never()).save(any());
        assertThat(diagram.getData()).isEqualTo(CURRENT_DATA);
    }

    @Test
    void restoringMissingVersionIs404AndNothingIsWritten() {
        UUID versionId = UUID.randomUUID();
        when(versionRepository.findByIdAndDiagramId(versionId, diagramId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.restore(diagramId, versionId, Caller.user(ownerId)))
                .isInstanceOf(NotFoundException.class);
        verify(versionRepository, never()).save(any());
        verify(diagramRepository, never()).save(any());
    }

    @Test
    void restore_evictsDiagramCacheAfterTransactionAndSkipsOnFailure() {
        DiagramCache diagramCache = mock(DiagramCache.class);
        TransactionRunner spyTx = mock(TransactionRunner.class);
        when(spyTx.inTransaction(any())).thenAnswer(inv -> {
            java.util.function.Supplier<?> supplier = inv.getArgument(0);
            return supplier.get();
        });
        FeatureFlags readCacheFlags = new FeatureFlags(false, true, false, false, false, false, false, false);
        DiagramVersionService cachedService = new DiagramVersionService(
                diagramRepository, versionRepository, spyTx,
                Clock.fixed(NOW, ZoneOffset.UTC), readCacheFlags, diagramCache);

        UUID missingVersionId = UUID.randomUUID();
        when(versionRepository.findByIdAndDiagramId(missingVersionId, diagramId)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> cachedService.restore(diagramId, missingVersionId, Caller.user(ownerId)))
                .isInstanceOf(NotFoundException.class);
        verify(diagramCache, never()).evict(any());
        clearInvocations(spyTx);

        UUID versionId = UUID.randomUUID();
        when(versionRepository.findByIdAndDiagramId(versionId, diagramId))
                .thenReturn(Optional.of(version(versionId, 1, OLD_DATA)));
        cachedService.restore(diagramId, versionId, Caller.user(ownerId));

        InOrder order = inOrder(spyTx, diagramCache);
        order.verify(spyTx).inTransaction(any());
        order.verify(diagramCache).evict(diagramId);
    }

    // ---------- writeOptimization ----------

    @Test
    void createVersion_withWriteOptimization_copiesInDbWithoutReadingDiagramData() {
        DiagramWriteMetadata metadata = DiagramWriteMetadata.from(diagram);
        when(diagramRepository.findWriteMetadataById(diagramId)).thenReturn(Optional.of(metadata));
        when(versionRepository.maxVersionNumber(diagramId)).thenReturn(4);
        when(versionRepository.copySnapshotFromDiagram(any(), eq(diagramId), eq(5), eq("v5"), eq(ownerId), eq(NOW)))
                .thenAnswer(inv -> new DiagramVersion(
                        inv.getArgument(0), diagramId, 5, CURRENT_DATA, "v5", ownerId, NOW));

        DiagramVersionService optService = new DiagramVersionService(
                diagramRepository, versionRepository, inlineTransaction,
                Clock.fixed(NOW, ZoneOffset.UTC),
                new FeatureFlags(false, false, false, false, false, false, false, true));

        DiagramVersion created = optService.createVersion(diagramId, "v5", 5, Caller.user(ownerId));

        assertThat(created.versionNumber()).isEqualTo(5);
        assertThat(created.data()).isEqualTo(CURRENT_DATA);
        InOrder order = inOrder(versionRepository, diagramRepository);
        order.verify(versionRepository).lockDiagram(diagramId);
        order.verify(diagramRepository).findWriteMetadataById(diagramId);
        order.verify(versionRepository).maxVersionNumber(diagramId);
        order.verify(versionRepository).copySnapshotFromDiagram(any(), eq(diagramId), eq(5), eq("v5"), eq(ownerId), eq(NOW));
        verify(diagramRepository, never()).findById(any());
        verify(versionRepository, never()).save(any());

        assertThatThrownBy(() -> optService.createVersion(diagramId, "stale", 4, Caller.user(ownerId)))
                .isInstanceOf(OptimisticLockConflictException.class);
    }

    @Test
    void restore_withWriteOptimization_copiesBackupAndRestoresInDbAndEvictsCacheAfterCommit() {
        UUID versionId = UUID.randomUUID();
        DiagramWriteMetadata metadata = DiagramWriteMetadata.from(diagram);
        DiagramVersionSummary target = new DiagramVersionSummary(
                versionId, diagramId, 2, "old", ownerId, NOW.minusSeconds(600));
        Diagram restoredDiagram = new Diagram(
                diagramId, "Shop ERD", DiagramType.ERD, OLD_DATA, 6, false, ownerId, ownerId,
                NOW.minusSeconds(3600), NOW);
        DiagramCache diagramCache = mock(DiagramCache.class);
        when(diagramRepository.findWriteMetadataById(diagramId)).thenReturn(Optional.of(metadata));
        when(versionRepository.findSummaryByIdAndDiagramId(versionId, diagramId)).thenReturn(Optional.of(target));
        when(versionRepository.maxVersionNumber(diagramId)).thenReturn(7);
        when(versionRepository.copyBackupFromDiagram(
                any(), eq(diagramId), eq(8), eq("Auto backup before restoring version 2"), eq(ownerId), eq(NOW)))
                .thenAnswer(inv -> new DiagramVersionSummary(
                        inv.getArgument(0), diagramId, 8, "Auto backup before restoring version 2", ownerId, NOW));
        when(versionRepository.restoreDiagramFromVersion(diagramId, versionId, ownerId, NOW))
                .thenReturn(restoredDiagram);

        DiagramVersionService optService = new DiagramVersionService(
                diagramRepository, versionRepository, inlineTransaction,
                Clock.fixed(NOW, ZoneOffset.UTC),
                new FeatureFlags(false, true, false, false, false, false, false, true),
                diagramCache);

        RestoreResult result = optService.restore(diagramId, versionId, Caller.user(ownerId));

        assertThat(result.diagram()).isEqualTo(restoredDiagram);
        assertThat(result.backup().versionNumber()).isEqualTo(8);
        assertThat(result.backup().note()).isEqualTo("Auto backup before restoring version 2");

        InOrder order = inOrder(versionRepository, diagramRepository, diagramCache);
        order.verify(versionRepository).lockDiagram(diagramId);
        order.verify(diagramRepository).findWriteMetadataById(diagramId);
        order.verify(versionRepository).findSummaryByIdAndDiagramId(versionId, diagramId);
        order.verify(versionRepository).maxVersionNumber(diagramId);
        order.verify(versionRepository).copyBackupFromDiagram(
                any(), eq(diagramId), eq(8), eq("Auto backup before restoring version 2"), eq(ownerId), eq(NOW));
        order.verify(versionRepository).restoreDiagramFromVersion(diagramId, versionId, ownerId, NOW);
        order.verify(diagramCache).evict(diagramId);

        verify(diagramRepository, never()).findById(any());
        verify(versionRepository, never()).findByIdAndDiagramId(any(), any());
        verify(versionRepository, never()).save(any());
        verify(diagramRepository, never()).save(any());

        UUID missingVersionId = UUID.randomUUID();
        when(versionRepository.findSummaryByIdAndDiagramId(missingVersionId, diagramId)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> optService.restore(diagramId, missingVersionId, Caller.user(ownerId)))
                .isInstanceOf(NotFoundException.class);
        verify(versionRepository, never()).copyBackupFromDiagram(
                any(), any(), anyInt(), eq("Auto backup before restoring version 0"), any(), any());
    }

    private DiagramVersion version(UUID id, int number, DiagramData data) {
        return new DiagramVersion(id, diagramId, number, data, "note " + number, ownerId, NOW.minusSeconds(600));
    }
}
