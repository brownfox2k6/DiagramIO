package com.diagramio.domain.diagram;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.diagramio.domain.access.Caller;
import com.diagramio.domain.access.ShareRole;
import com.diagramio.domain.cache.DiagramCache;
import com.diagramio.domain.cache.ShareTokenCache;
import com.diagramio.domain.diagram.DiagramData;
import com.diagramio.domain.FeatureFlags;
import com.diagramio.domain.diagram.DiagramType;
import com.diagramio.domain.exception.ForbiddenException;
import com.diagramio.domain.exception.InvalidInputException;
import com.diagramio.domain.exception.OptimisticLockConflictException;
import com.diagramio.domain.exception.UnauthorizedException;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class DiagramServiceTest {

    @Mock
    private DiagramRepository repository;

    private DiagramService service;

    @BeforeEach
    void setUp() {
        service = new DiagramService(repository);
    }

    @Test
    void createDiagramUsesDefaultDataAndPrivateVisibility() {
        when(repository.save(any(Diagram.class))).thenAnswer(invocation -> invocation.getArgument(0));
        Diagram diagram = new Diagram();
        diagram.setTitle("Orders");
        diagram.setDiagramType(DiagramType.ERD);
        diagram.setData(null);
        diagram.setPublic(true);

        Diagram created = service.createDiagram(diagram);

        assertEquals(DiagramData.EMPTY, created.getData());
        assertFalse(created.isPublic());
        assertEquals(1, created.getVersion());
        verify(repository).save(diagram);
    }

    @Test
    void updateDiagramSavesWithCheckedVersionWhenRequestVersionMatches() {
        UUID id = UUID.randomUUID();
        Diagram current = diagram(id, 3);
        when(repository.findById(id)).thenReturn(java.util.Optional.of(current));
        when(repository.save(any(Diagram.class))).thenAnswer(invocation -> invocation.getArgument(0));

        Diagram updated = service.updateDiagram(
                id, "Updated", DiagramType.UML, DiagramData.fromStorage("{\"nodes\": [], \"edges\": []}"), false,
                Caller.user(current.getOwnerId()), 3);

        // Domain giữ nguyên version đã đối chiếu; @Version ở tầng persistence tăng lên 4 khi ghi
        assertEquals(3, updated.getVersion());
        assertEquals("Updated", updated.getTitle());
        verify(repository).save(current);
    }

    @Test
    void updateDiagramRejectsStaleVersion() {
        UUID id = UUID.randomUUID();
        Diagram current = diagram(id, 3);
        when(repository.findById(id)).thenReturn(java.util.Optional.of(current));

        assertThrows(OptimisticLockConflictException.class, () -> service.updateDiagram(
                id, "Updated", DiagramType.UML, DiagramData.fromStorage("{\"nodes\": [], \"edges\": []}"), false,
                Caller.user(current.getOwnerId()), 2));

        verify(repository, never()).save(any(Diagram.class));
    }

    // ---- cấu trúc data ----

    // Luật cấu trúc data (nodes/edges, 2 MB) nằm trong DiagramData, xem DiagramDataTest.
    @Test
    void updateDiagramRequiresData() {
        UUID id = UUID.randomUUID();
        Diagram current = diagram(id, 1);
        when(repository.findById(id)).thenReturn(java.util.Optional.of(current));

        assertThrows(InvalidInputException.class, () -> service.updateDiagram(
                id, "Orders", DiagramType.ERD, null, false, Caller.user(current.getOwnerId()), 1));
        verify(repository, never()).save(any(Diagram.class));
    }

    // ---- phân trang ----

    @Test
    void pageSizeIsLimited() {
        UUID ownerId = UUID.randomUUID();
        assertThrows(InvalidInputException.class,
                () -> service.getDiagramsByOwner(ownerId, null, null, 0, DiagramService.MAX_PAGE_SIZE + 1));
        assertThrows(InvalidInputException.class, () -> service.getPublicDiagrams(0, 0));
        assertThrows(InvalidInputException.class, () -> service.getPublicDiagrams(-1, 20));
    }

    @Test
    void listProjectionFlagDisabledKeepsOwnerListAndCountPath() {
        UUID ownerId = UUID.randomUUID();
        Diagram diagram = diagram(UUID.randomUUID(), 2);
        when(repository.findByOwnerId(ownerId, DiagramType.UML, "Orders", 0, 10))
                .thenReturn(List.of(diagram));
        when(repository.countByOwnerId(ownerId, DiagramType.UML, "Orders")).thenReturn(1L);
        DiagramService baselineService = new DiagramService(repository, FeatureFlags.allDisabled());

        DiagramSummaryPage page = baselineService.getMyDiagramSummaryPage(
                ownerId, DiagramType.UML, " Orders ", 0, 10);

        assertEquals(1L, page.totalElements());
        assertEquals(diagram.getId(), page.items().getFirst().id());
        assertEquals(diagram.getTitle(), page.items().getFirst().title());
        verify(repository).findByOwnerId(ownerId, DiagramType.UML, "Orders", 0, 10);
        verify(repository).countByOwnerId(ownerId, DiagramType.UML, "Orders");
        verify(repository, never()).findSummaryPageByOwnerId(
                any(), any(), any(), any(int.class), any(int.class));
    }

    @Test
    void listProjectionFlagEnabledUsesOwnerProjectionOnce() {
        UUID ownerId = UUID.randomUUID();
        DiagramSummary summary = summary(UUID.randomUUID(), "Orders");
        when(repository.findSummaryPageByOwnerId(ownerId, null, "", 1, 5))
                .thenReturn(new DiagramSummaryPage(List.of(summary), 7));
        DiagramService projectedService = new DiagramService(
                repository, new FeatureFlags(true, false, false, false, false, false, false, false));

        DiagramSummaryPage page = projectedService.getMyDiagramSummaryPage(ownerId, null, null, 1, 5);

        assertEquals(7L, page.totalElements());
        assertEquals(List.of(summary), page.items());
        verify(repository).findSummaryPageByOwnerId(ownerId, null, "", 1, 5);
        verify(repository, never()).findByOwnerId(any(), any(), any(), any(int.class), any(int.class));
        verify(repository, never()).countByOwnerId(any(), any(), any());
    }

    @Test
    void listProjectionFlagDisabledKeepsPublicListAndCountPath() {
        Diagram diagram = diagram(UUID.randomUUID(), 2);
        when(repository.findPublicDiagrams(0, 10)).thenReturn(List.of(diagram));
        when(repository.countPublicDiagrams()).thenReturn(1L);
        DiagramService baselineService = new DiagramService(repository, FeatureFlags.allDisabled());

        DiagramSummaryPage page = baselineService.getPublicDiagramSummaryPage(0, 10);

        assertEquals(1L, page.totalElements());
        assertEquals(diagram.getId(), page.items().getFirst().id());
        verify(repository).findPublicDiagrams(0, 10);
        verify(repository).countPublicDiagrams();
        verify(repository, never()).findPublicSummaryPage(any(int.class), any(int.class));
    }

    @Test
    void listProjectionFlagEnabledUsesPublicProjectionOnce() {
        DiagramSummary summary = summary(UUID.randomUUID(), "Public");
        when(repository.findPublicSummaryPage(2, 5)).thenReturn(new DiagramSummaryPage(List.of(summary), 12));
        DiagramService projectedService = new DiagramService(
                repository, new FeatureFlags(true, false, false, false, false, false, false, false));

        DiagramSummaryPage page = projectedService.getPublicDiagramSummaryPage(2, 5);

        assertEquals(12L, page.totalElements());
        assertEquals(List.of(summary), page.items());
        verify(repository).findPublicSummaryPage(2, 5);
        verify(repository, never()).findPublicDiagrams(any(int.class), any(int.class));
        verify(repository, never()).countPublicDiagrams();
    }

    // ---- phân quyền sửa ----

    @Test
    void updateDiagramRejectsStranger() {
        UUID id = UUID.randomUUID();
        when(repository.findById(id)).thenReturn(java.util.Optional.of(diagram(id, 1)));

        assertThrows(ForbiddenException.class, () -> service.updateDiagram(
                id, "Hacked", DiagramType.ERD, DiagramData.EMPTY, false, Caller.user(UUID.randomUUID()), 1));

        verify(repository, never()).save(any(Diagram.class));
    }

    @Test
    void updateDiagramRejectsViewShareToken() {
        UUID id = UUID.randomUUID();
        when(repository.findById(id)).thenReturn(java.util.Optional.of(diagram(id, 1)));

        assertThrows(ForbiddenException.class, () -> service.updateDiagram(
                id, "Updated", DiagramType.ERD, DiagramData.EMPTY, false,
                Caller.shareToken(id, ShareRole.VIEW), 1));

        verify(repository, never()).save(any(Diagram.class));
    }

    @Test
    void editShareTokenCanUpdateButCannotChangeVisibility() {
        UUID id = UUID.randomUUID();
        when(repository.findById(id)).thenReturn(java.util.Optional.of(diagram(id, 1)));
        when(repository.save(any(Diagram.class))).thenAnswer(invocation -> invocation.getArgument(0));

        Diagram updated = service.updateDiagram(id, "Updated", DiagramType.ERD, DiagramData.EMPTY, true,
                Caller.shareToken(id, ShareRole.EDIT), 1);

        assertEquals("Updated", updated.getTitle());
        assertFalse(updated.isPublic());       // chỉ owner được công khai sơ đồ
        assertNull(updated.getUpdatedBy());    // sửa qua link, không đăng nhập
    }

    @Test
    void loggedInEditorIsRecordedAsUpdatedBy() {
        UUID id = UUID.randomUUID();
        UUID editorId = UUID.randomUUID();
        when(repository.findById(id)).thenReturn(java.util.Optional.of(diagram(id, 1)));
        when(repository.save(any(Diagram.class))).thenAnswer(invocation -> invocation.getArgument(0));

        Diagram updated = service.updateDiagram(id, "Updated", DiagramType.ERD, DiagramData.EMPTY, false,
                new Caller(editorId, id, ShareRole.EDIT), 1);

        assertEquals(editorId, updated.getUpdatedBy());
    }

    @Test
    void ownerCanMakeDiagramPublic() {
        UUID id = UUID.randomUUID();
        Diagram current = diagram(id, 1);
        when(repository.findById(id)).thenReturn(java.util.Optional.of(current));
        when(repository.save(any(Diagram.class))).thenAnswer(invocation -> invocation.getArgument(0));

        Diagram updated = service.updateDiagram(id, "Orders", DiagramType.ERD, DiagramData.EMPTY, true,
                Caller.user(current.getOwnerId()), 1);

        assertTrue(updated.isPublic());
        assertEquals(current.getOwnerId(), updated.getUpdatedBy());
    }

    // ---- phân quyền xem ----

    @Test
    void getDiagramByIdRejectsAnonymousForPrivateDiagramWith401() {
        UUID id = UUID.randomUUID();
        when(repository.findById(id)).thenReturn(java.util.Optional.of(diagram(id, 1)));

        // Khách (không tài khoản, không link): đăng nhập có thể đổi kết quả nên là 401, không phải 403
        assertThrows(UnauthorizedException.class,
                () -> service.getDiagramById(id, Caller.anonymous()));
    }

    @Test
    void getDiagramByIdAllowsViewShareTokenAndPublicDiagram() {
        UUID id = UUID.randomUUID();
        Diagram diagram = diagram(id, 1);
        when(repository.findById(id)).thenReturn(java.util.Optional.of(diagram));

        assertEquals(diagram, service.getDiagramById(id, Caller.shareToken(id, ShareRole.VIEW)));

        diagram.setPublic(true);
        assertEquals(diagram, service.getDiagramById(id, Caller.anonymous()));
    }

    @Test
    void deleteDiagramRejectsNonOwner() {
        UUID id = UUID.randomUUID();
        Diagram diagram = diagram(id, 1);
        when(repository.findById(id)).thenReturn(java.util.Optional.of(diagram));

        assertThrows(ForbiddenException.class,
                () -> service.deleteDiagram(id, Caller.user(UUID.randomUUID())));
        // link edit được sửa nhưng không được xóa
        assertThrows(ForbiddenException.class,
                () -> service.deleteDiagram(id, Caller.shareToken(id, ShareRole.EDIT)));

        verify(repository, never()).deleteById(id);
    }

    @Test
    void ownerCanDeleteDiagram() {
        UUID id = UUID.randomUUID();
        Diagram diagram = diagram(id, 1);
        when(repository.findById(id)).thenReturn(java.util.Optional.of(diagram));

        service.deleteDiagram(id, Caller.user(diagram.getOwnerId()));

        verify(repository).deleteById(id);
    }

    // ---- cache-aside & eviction ----

    @Test
    void getDiagramById_readCacheHitChecksAccessWithoutQueryingRepository() {
        UUID id = UUID.randomUUID();
        Diagram cached = diagram(id, 4);
        DiagramCache diagramCache = mock(DiagramCache.class);
        when(diagramCache.get(id)).thenReturn(Optional.of(cached));
        DiagramService cachedService = new DiagramService(
                repository, readCacheEnabledFlags(), diagramCache, Duration.ofMinutes(5));

        Diagram result = cachedService.getDiagramById(id, Caller.user(cached.getOwnerId()));
        assertEquals(cached, result);
        assertThrows(UnauthorizedException.class, () -> cachedService.getDiagramById(id, Caller.anonymous()));
        assertThrows(ForbiddenException.class,
                () -> cachedService.getDiagramById(id, Caller.user(UUID.randomUUID())));

        verify(repository, never()).findById(any());
        verify(diagramCache, never()).put(any(), any());
    }

    @Test
    void getDiagramById_readCacheMissLoadsFromRepositoryAndPopulatesOnlyWhenAuthorized() {
        UUID id = UUID.randomUUID();
        Diagram stored = diagram(id, 2);
        DiagramCache diagramCache = mock(DiagramCache.class);
        when(diagramCache.get(id)).thenReturn(Optional.empty());
        when(repository.findById(id)).thenReturn(Optional.of(stored));
        Duration ttl = Duration.ofMinutes(5);
        DiagramService cachedService = new DiagramService(repository, readCacheEnabledFlags(), diagramCache, ttl);

        assertThrows(ForbiddenException.class,
                () -> cachedService.getDiagramById(id, Caller.user(UUID.randomUUID())));
        verify(diagramCache, never()).put(any(), any());

        Diagram loaded = cachedService.getDiagramById(id, Caller.user(stored.getOwnerId()));
        assertEquals(stored, loaded);
        verify(diagramCache).put(stored, ttl);
    }

    @Test
    void getDiagramById_readCacheDisabledBypassesCache() {
        UUID id = UUID.randomUUID();
        Diagram stored = diagram(id, 1);
        DiagramCache diagramCache = mock(DiagramCache.class);
        when(repository.findById(id)).thenReturn(Optional.of(stored));
        DiagramService baselineService = new DiagramService(
                repository, FeatureFlags.allDisabled(), diagramCache, Duration.ofMinutes(5));

        assertEquals(stored, baselineService.getDiagramById(id, Caller.user(stored.getOwnerId())));
        verifyNoInteractions(diagramCache);
    }

    @Test
    void updateDiagram_evictsCacheOnlyAfterSuccessfulSave() {
        UUID id = UUID.randomUUID();
        Diagram current = diagram(id, 3);
        DiagramCache diagramCache = mock(DiagramCache.class);
        when(repository.findById(id)).thenReturn(Optional.of(current));
        when(repository.save(any(Diagram.class))).thenAnswer(invocation -> invocation.getArgument(0));
        DiagramService cachedService = new DiagramService(
                repository, readCacheEnabledFlags(), diagramCache, Duration.ofMinutes(5));

        assertThrows(OptimisticLockConflictException.class, () -> cachedService.updateDiagram(
                id, "Stale", DiagramType.UML, DiagramData.EMPTY, false, Caller.user(current.getOwnerId()), 2));
        verify(diagramCache, never()).evict(any());

        cachedService.updateDiagram(
                id, "Fresh", DiagramType.UML, DiagramData.EMPTY, false, Caller.user(current.getOwnerId()), 3);
        verify(diagramCache).evict(id);
    }

    @Test
    void deleteDiagram_evictsCacheOnlyAfterAuthorizedDelete() {
        UUID id = UUID.randomUUID();
        Diagram current = diagram(id, 1);
        DiagramCache diagramCache = mock(DiagramCache.class);
        when(repository.findById(id)).thenReturn(Optional.of(current));
        DiagramService cachedService = new DiagramService(
                repository, readCacheEnabledFlags(), diagramCache, Duration.ofMinutes(5));

        assertThrows(ForbiddenException.class,
                () -> cachedService.deleteDiagram(id, Caller.user(UUID.randomUUID())));
        verify(diagramCache, never()).evict(any());

        cachedService.deleteDiagram(id, Caller.user(current.getOwnerId()));
        verify(diagramCache).evict(id);
    }

    @Test
    void deleteDiagram_evictsShareTokensByDiagramIdOnlyAfterAuthorizedDelete() {
        UUID id = UUID.randomUUID();
        Diagram current = diagram(id, 1);
        ShareTokenCache shareTokenCache = mock(ShareTokenCache.class);
        when(repository.findById(id)).thenReturn(Optional.of(current));

        DiagramService cachedService = new DiagramService(
                repository, shareTokenCacheEnabledFlags(), DiagramCache.NO_OP,
                DiagramCache.DEFAULT_TTL, shareTokenCache);

        assertThrows(ForbiddenException.class,
                () -> cachedService.deleteDiagram(id, Caller.user(UUID.randomUUID())));
        verify(shareTokenCache, never()).evictByDiagramId(any());

        cachedService.deleteDiagram(id, Caller.user(current.getOwnerId()));
        verify(repository).deleteById(id);
        verify(shareTokenCache).evictByDiagramId(id);

        ShareTokenCache disabledCache = mock(ShareTokenCache.class);
        DiagramService baselineService = new DiagramService(
                repository, FeatureFlags.allDisabled(), DiagramCache.NO_OP,
                DiagramCache.DEFAULT_TTL, disabledCache);
        baselineService.deleteDiagram(id, Caller.user(current.getOwnerId()));
        verifyNoInteractions(disabledCache);
    }

    // ---- writeOptimization ----

    @Test
    void updateDiagram_withWriteOptimization_usesConditionalUpdateWithoutLoadingData() {
        UUID id = UUID.randomUUID();
        UUID ownerId = UUID.randomUUID();
        Instant createdAt = Instant.parse("2026-01-01T00:00:00Z");
        DiagramWriteMetadata metadata = new DiagramWriteMetadata(id, ownerId, false, 3, createdAt);
        DiagramData newData = DiagramData.of("{\"nodes\": [{\"id\": \"n1\"}], \"edges\": []}");
        DiagramCache diagramCache = mock(DiagramCache.class);
        when(repository.findWriteMetadataById(id)).thenReturn(Optional.of(metadata));
        when(repository.updateIfVersionMatches(
                eq(id), eq("New Title"), eq(DiagramType.UML), eq(newData), eq(true),
                eq(ownerId), any(Instant.class), eq(3))).thenReturn(1);

        DiagramService optimizedService = new DiagramService(
                repository, writeOptAndReadCacheFlags(), diagramCache, Duration.ofMinutes(5));

        Diagram updated = optimizedService.updateDiagram(
                id, "New Title", DiagramType.UML, newData, true, Caller.user(ownerId), 3);

        assertEquals(id, updated.getId());
        assertEquals("New Title", updated.getTitle());
        assertEquals(DiagramType.UML, updated.getDiagramType());
        assertEquals(newData, updated.getData());
        assertEquals(4, updated.getVersion());
        assertTrue(updated.isPublic());
        assertEquals(ownerId, updated.getOwnerId());
        assertEquals(ownerId, updated.getUpdatedBy());
        assertEquals(createdAt, updated.getCreatedAt());
        verify(repository, never()).findById(any());
        verify(repository, never()).save(any());
        verify(diagramCache).evict(id);
    }

    @Test
    void updateDiagram_withWriteOptimization_preservesVisibilityForEditShareToken() {
        UUID id = UUID.randomUUID();
        UUID ownerId = UUID.randomUUID();
        DiagramWriteMetadata metadata = new DiagramWriteMetadata(id, ownerId, false, 2, Instant.now());
        when(repository.findWriteMetadataById(id)).thenReturn(Optional.of(metadata));
        when(repository.updateIfVersionMatches(
                eq(id), eq("Edited"), eq(DiagramType.ERD), eq(DiagramData.EMPTY), eq(false),
                eq(null), any(Instant.class), eq(2))).thenReturn(1);

        DiagramService optimizedService = new DiagramService(repository, writeOptFlags());
        Diagram updated = optimizedService.updateDiagram(
                id, "Edited", DiagramType.ERD, DiagramData.EMPTY, true,
                Caller.shareToken(id, ShareRole.EDIT), 2);

        assertFalse(updated.isPublic());
        assertNull(updated.getUpdatedBy());
        assertEquals(3, updated.getVersion());
        verify(repository, never()).findById(any());
    }

    @Test
    void updateDiagram_withWriteOptimization_rejectsStalePreCheckAndConcurrentConflict() {
        UUID id = UUID.randomUUID();
        UUID ownerId = UUID.randomUUID();
        DiagramCache diagramCache = mock(DiagramCache.class);
        DiagramService optimizedService = new DiagramService(
                repository, writeOptAndReadCacheFlags(), diagramCache, Duration.ofMinutes(5));

        when(repository.findWriteMetadataById(id)).thenReturn(Optional.of(
                new DiagramWriteMetadata(id, ownerId, false, 3, Instant.now())));

        assertThrows(OptimisticLockConflictException.class, () -> optimizedService.updateDiagram(
                id, "Stale", DiagramType.UML, DiagramData.EMPTY, false, Caller.user(ownerId), 2));
        verify(repository, never()).updateIfVersionMatches(
                any(), any(), any(), any(), anyBoolean(), any(), any(), anyInt());
        verify(diagramCache, never()).evict(any());

        // Simulate concurrent writer advancing version from 3 -> 4 between metadata read and UPDATE
        when(repository.findWriteMetadataById(id))
                .thenReturn(Optional.of(new DiagramWriteMetadata(id, ownerId, false, 3, Instant.now())))
                .thenReturn(Optional.of(new DiagramWriteMetadata(id, ownerId, false, 4, Instant.now())));
        when(repository.updateIfVersionMatches(
                eq(id), any(), any(), any(), anyBoolean(), any(), any(), eq(3))).thenReturn(0);

        OptimisticLockConflictException conflict = assertThrows(OptimisticLockConflictException.class,
                () -> optimizedService.updateDiagram(
                        id, "Race", DiagramType.UML, DiagramData.EMPTY, false, Caller.user(ownerId), 3));
        assertEquals(3, conflict.getRequestedVersion());
        assertEquals(4, conflict.getCurrentVersion());
        verify(diagramCache, never()).evict(any());
    }

    private static FeatureFlags readCacheEnabledFlags() {
        return new FeatureFlags(false, true, false, false, false, false, false, false);
    }

    private static FeatureFlags shareTokenCacheEnabledFlags() {
        return new FeatureFlags(false, false, true, false, false, false, false, false);
    }

    private static FeatureFlags writeOptFlags() {
        return new FeatureFlags(false, false, false, false, false, false, false, true);
    }

    private static FeatureFlags writeOptAndReadCacheFlags() {
        return new FeatureFlags(false, true, false, false, false, false, false, true);
    }

    private Diagram diagram(UUID id, int version) {
        return new Diagram(id, "Orders", DiagramType.ERD, DiagramData.EMPTY, version,
                false, UUID.randomUUID(), null, null, null);
    }

    private DiagramSummary summary(UUID id, String title) {
        return new DiagramSummary(id, title, DiagramType.UML, 1, false, UUID.randomUUID(), null,
                Instant.parse("2026-01-01T00:00:00Z"), Instant.parse("2026-01-02T00:00:00Z"));
    }
}
