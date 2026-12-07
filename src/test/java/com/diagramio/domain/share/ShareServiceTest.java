package com.diagramio.domain.share;

import com.diagramio.domain.FeatureFlags;
import com.diagramio.domain.access.Caller;
import com.diagramio.domain.access.ShareRole;
import com.diagramio.domain.cache.DiagramCache;
import com.diagramio.domain.cache.ShareTokenCache;
import com.diagramio.domain.exception.ForbiddenException;
import com.diagramio.domain.exception.NotFoundException;
import com.diagramio.domain.diagram.Diagram;
import com.diagramio.domain.diagram.DiagramData;
import com.diagramio.domain.diagram.DiagramRepository;
import com.diagramio.domain.diagram.DiagramType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ShareServiceTest {

    @Mock
    private DiagramShareRepository shareRepository;

    @Mock
    private DiagramRepository diagramRepository;

    private ShareService shareService;

    private final UUID ownerId = UUID.randomUUID();
    private final UUID otherUserId = UUID.randomUUID();
    private final UUID diagramId = UUID.randomUUID();

    private Diagram sampleDiagram;

    @BeforeEach
    void setUp() {
        shareService = new ShareService(shareRepository, diagramRepository, FeatureFlags.allDisabled());
        sampleDiagram = new Diagram(
                diagramId,
                "Sơ đồ lớp BTL",
                DiagramType.UML,
                DiagramData.fromStorage("{\"nodes\":[], \"edges\":[]}"),
                1,
                false,
                ownerId,
                ownerId,
                Instant.now(),
                Instant.now()
        );
    }

    @Test
    @DisplayName("Chủ sở hữu có thể lấy danh sách liên kết chia sẻ")
    void getShares_OwnerSuccess() {
        when(diagramRepository.findById(diagramId)).thenReturn(Optional.of(sampleDiagram));
        DiagramShare share = new DiagramShare(UUID.randomUUID(), diagramId, "token123", ShareRole.VIEW, Instant.now());
        when(shareRepository.findByDiagramId(diagramId)).thenReturn(List.of(share));

        List<DiagramShare> result = shareService.getShares(diagramId, Caller.user(ownerId));

        assertThat(result).hasSize(1);
        assertThat(result.get(0).getShareToken()).isEqualTo("token123");
    }

    @Test
    @DisplayName("Người dùng khác cố lấy danh sách chia sẻ sẽ bị 403 Forbidden")
    void getShares_ForbiddenForNonOwner() {
        when(diagramRepository.findById(diagramId)).thenReturn(Optional.of(sampleDiagram));

        assertThatThrownBy(() -> shareService.getShares(diagramId, Caller.user(otherUserId)))
                .isInstanceOf(ForbiddenException.class)
                .hasMessageContaining("Only the diagram owner");
    }

    @Test
    @DisplayName("Người cầm link edit vẫn không được quản lý liên kết (chỉ owner)")
    void createShare_ForbiddenForEditShareToken() {
        when(diagramRepository.findById(diagramId)).thenReturn(Optional.of(sampleDiagram));

        assertThatThrownBy(() -> shareService.createShare(diagramId, ShareRole.EDIT,
                Caller.shareToken(diagramId, ShareRole.EDIT)))
                .isInstanceOf(ForbiddenException.class);
    }

    @Test
    @DisplayName("Sơ đồ không tồn tại sẽ bị 404 NotFound")
    void getShares_DiagramNotFound() {
        when(diagramRepository.findById(diagramId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> shareService.getShares(diagramId, Caller.user(ownerId)))
                .isInstanceOf(NotFoundException.class);
    }

    @Test
    @DisplayName("Chủ sở hữu tạo liên kết chia sẻ thành công với quyền view")
    void createShare_Success() {
        when(diagramRepository.findById(diagramId)).thenReturn(Optional.of(sampleDiagram));
        when(shareRepository.save(any(DiagramShare.class))).thenAnswer(invocation -> invocation.getArgument(0));

        DiagramShare created = shareService.createShare(diagramId, ShareRole.VIEW, Caller.user(ownerId));

        assertThat(created).isNotNull();
        assertThat(created.getDiagramId()).isEqualTo(diagramId);
        assertThat(created.getRole()).isEqualTo(ShareRole.VIEW);
        assertThat(created.getShareToken()).isNotBlank();
        verify(shareRepository).save(any(DiagramShare.class));
    }


    @Test
    @DisplayName("Cập nhật quyền liên kết chia sẻ thành công (view -> edit)")
    void updateShareRole_Success() {
        UUID shareId = UUID.randomUUID();
        DiagramShare storedAfterUpdate = new DiagramShare(shareId, diagramId, "token123", ShareRole.EDIT, Instant.now());

        when(diagramRepository.findById(diagramId)).thenReturn(Optional.of(sampleDiagram));
        when(shareRepository.updateRole(shareId, diagramId, ShareRole.EDIT)).thenReturn(true);
        when(shareRepository.findById(shareId)).thenReturn(Optional.of(storedAfterUpdate));

        DiagramShare updated = shareService.updateShareRole(diagramId, shareId, ShareRole.EDIT, Caller.user(ownerId));

        assertThat(updated.getRole()).isEqualTo(ShareRole.EDIT);
        assertThat(updated.getShareToken()).isEqualTo("token123");
        verify(shareRepository, never()).save(any(DiagramShare.class));
    }

    @Test
    @DisplayName("Đổi quyền link vừa bị thu hồi trả 404, không tạo lại link")
    void updateShareRole_RevokedLink_NotFoundAndNotRecreated() {
        UUID shareId = UUID.randomUUID();
        when(diagramRepository.findById(diagramId)).thenReturn(Optional.of(sampleDiagram));
        when(shareRepository.updateRole(shareId, diagramId, ShareRole.EDIT)).thenReturn(false);

        assertThatThrownBy(() -> shareService.updateShareRole(diagramId, shareId, ShareRole.EDIT, Caller.user(ownerId)))
                .isInstanceOf(NotFoundException.class);
        verify(shareRepository, never()).save(any(DiagramShare.class));
    }

    @Test
    @DisplayName("Thu hồi liên kết chia sẻ thành công")
    void revokeShare_Success() {
        UUID shareId = UUID.randomUUID();
        DiagramShare oldShare = new DiagramShare(shareId, diagramId, "token123", ShareRole.VIEW, Instant.now());

        when(diagramRepository.findById(diagramId)).thenReturn(Optional.of(sampleDiagram));
        when(shareRepository.findById(shareId)).thenReturn(Optional.of(oldShare));

        shareService.revokeShare(diagramId, shareId, Caller.user(ownerId));

        verify(shareRepository).deleteById(shareId);
    }

    @Test
    @DisplayName("Truy xuất cấu trúc sơ đồ qua token hợp lệ (Public)")
    void getDiagramByShareToken_Success() {
        String token = "valid_token_xyz";
        DiagramShare share = new DiagramShare(UUID.randomUUID(), diagramId, token, ShareRole.EDIT, Instant.now());

        when(shareRepository.findByShareToken(token)).thenReturn(Optional.of(share));
        when(diagramRepository.findById(diagramId)).thenReturn(Optional.of(sampleDiagram));

        SharedDiagramView view = shareService.getDiagramByShareToken(token);

        assertThat(view).isNotNull();
        assertThat(view.getDiagramId()).isEqualTo(diagramId);
        assertThat(view.getTitle()).isEqualTo("Sơ đồ lớp BTL");
        assertThat(view.getRole()).isEqualTo(ShareRole.EDIT);
    }

    @Test
    @DisplayName("Truy xuất sơ đồ bằng token không tồn tại sẽ bị 404 NotFound")
    void getDiagramByShareToken_NotFound() {
        when(shareRepository.findByShareToken("invalid_token")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> shareService.getDiagramByShareToken("invalid_token"))
                .isInstanceOf(NotFoundException.class)
                .hasMessageContaining("does not exist");
    }

    @Test
    @DisplayName("Token X-Share-Token hợp lệ được đổi thành Caller có quyền trên đúng sơ đồ")
    void resolveShareToken_ValidToken() {
        DiagramShare share = new DiagramShare(UUID.randomUUID(), diagramId, "edit_token", ShareRole.EDIT, Instant.now());
        when(shareRepository.findByShareToken("edit_token")).thenReturn(Optional.of(share));

        assertThat(shareService.resolveShareToken(" edit_token "))
                .contains(Caller.shareToken(diagramId, ShareRole.EDIT));
    }

    @Test
    @DisplayName("Token không tồn tại hoặc đã thu hồi thì không có Caller")
    void resolveShareToken_UnknownOrBlank() {
        when(shareRepository.findByShareToken("revoked")).thenReturn(Optional.empty());

        assertThat(shareService.resolveShareToken("revoked")).isEmpty();
        assertThat(shareService.resolveShareToken("  ")).isEmpty();
        assertThat(shareService.resolveShareToken(null)).isEmpty();
    }

    @Test
    @DisplayName("Khi bật readCache, getDiagramByShareToken dùng DiagramCache trên hit và ghi cache khi miss")
    void getDiagramByShareToken_usesCacheHitAndPopulatesOnMiss() {
        String token = "cached_token";
        DiagramShare share = new DiagramShare(UUID.randomUUID(), diagramId, token, ShareRole.VIEW, Instant.now());
        when(shareRepository.findByShareToken(token)).thenReturn(Optional.of(share));

        DiagramCache diagramCache = mock(DiagramCache.class);
        Duration ttl = Duration.ofMinutes(5);
        FeatureFlags readCacheFlags = new FeatureFlags(false, true, false, false, false, false, false, false);
        ShareService cachedShareService = new ShareService(
                shareRepository, diagramRepository, readCacheFlags, diagramCache, ttl);

        when(diagramCache.get(diagramId)).thenReturn(Optional.of(sampleDiagram));
        SharedDiagramView hitView = cachedShareService.getDiagramByShareToken(token);
        assertThat(hitView.getDiagramId()).isEqualTo(diagramId);
        verify(diagramRepository, never()).findById(any());

        when(diagramCache.get(diagramId)).thenReturn(Optional.empty());
        when(diagramRepository.findById(diagramId)).thenReturn(Optional.of(sampleDiagram));
        SharedDiagramView missView = cachedShareService.getDiagramByShareToken(token);
        assertThat(missView.getDiagramId()).isEqualTo(diagramId);
        verify(diagramCache).put(sampleDiagram, ttl);

        DiagramCache disabledCache = mock(DiagramCache.class);
        ShareService disabledService = new ShareService(
                shareRepository, diagramRepository, FeatureFlags.allDisabled(), disabledCache, ttl);
        disabledService.getDiagramByShareToken(token);
        verifyNoInteractions(disabledCache);
    }

    @Test
    @DisplayName("Khi bật shareTokenCache, resolveShareToken hit cache, populate khi miss và không negative-cache token lạ")
    void resolveShareToken_usesCacheHitPopulatesOnMissAndDoesNotNegativeCacheUnknownTokens() {
        ShareTokenCache tokenCache = mock(ShareTokenCache.class);
        Duration ttl = Duration.ofMinutes(5);
        ShareService cachedService = new ShareService(
                shareRepository, diagramRepository, shareTokenCacheEnabledFlags(),
                DiagramCache.NO_OP, DiagramCache.DEFAULT_TTL, tokenCache, ttl);

        String hitToken = "hit_token";
        DiagramShare hitShare = new DiagramShare(UUID.randomUUID(), diagramId, hitToken, ShareRole.EDIT, Instant.now());
        when(tokenCache.get(hitToken)).thenReturn(Optional.of(hitShare));
        assertThat(cachedService.resolveShareToken(" " + hitToken + " "))
                .contains(Caller.shareToken(diagramId, ShareRole.EDIT));
        verify(shareRepository, never()).findByShareToken(any());

        String missToken = "miss_token";
        DiagramShare missShare = new DiagramShare(UUID.randomUUID(), diagramId, missToken, ShareRole.VIEW, Instant.now());
        when(tokenCache.get(missToken)).thenReturn(Optional.empty());
        when(shareRepository.findByShareToken(missToken)).thenReturn(Optional.of(missShare));
        assertThat(cachedService.resolveShareToken(missToken))
                .contains(Caller.shareToken(diagramId, ShareRole.VIEW));
        verify(tokenCache).put(missShare, ttl);

        clearInvocations(tokenCache);
        when(tokenCache.get("bad")).thenReturn(Optional.empty());
        when(shareRepository.findByShareToken("bad")).thenReturn(Optional.empty());
        assertThat(cachedService.resolveShareToken("bad")).isEmpty();
        verify(tokenCache, never()).put(any(), any());

        ShareTokenCache disabledCache = mock(ShareTokenCache.class);
        ShareService disabledService = new ShareService(
                shareRepository, diagramRepository, FeatureFlags.allDisabled(),
                DiagramCache.NO_OP, DiagramCache.DEFAULT_TTL, disabledCache, ttl);
        when(shareRepository.findByShareToken(missToken)).thenReturn(Optional.of(missShare));
        assertThat(disabledService.resolveShareToken(missToken)).isPresent();
        verifyNoInteractions(disabledCache);
    }

    @Test
    @DisplayName("Khi bật shareTokenCache, getDiagramByShareToken dùng ShareTokenCache khi hit và nạp khi miss")
    void getDiagramByShareToken_usesShareTokenCacheHitAndPopulatesOnMiss() {
        ShareTokenCache tokenCache = mock(ShareTokenCache.class);
        Duration ttl = Duration.ofMinutes(5);
        ShareService cachedService = new ShareService(
                shareRepository, diagramRepository, shareTokenCacheEnabledFlags(),
                DiagramCache.NO_OP, DiagramCache.DEFAULT_TTL, tokenCache, ttl);

        String token = "share_view_tok";
        DiagramShare share = new DiagramShare(UUID.randomUUID(), diagramId, token, ShareRole.VIEW, Instant.now());
        when(diagramRepository.findById(diagramId)).thenReturn(Optional.of(sampleDiagram));

        when(tokenCache.get(token)).thenReturn(Optional.of(share));
        SharedDiagramView hitView = cachedService.getDiagramByShareToken(token);
        assertThat(hitView.getDiagramId()).isEqualTo(diagramId);
        verify(shareRepository, never()).findByShareToken(any());

        when(tokenCache.get(token)).thenReturn(Optional.empty());
        when(shareRepository.findByShareToken(token)).thenReturn(Optional.of(share));
        SharedDiagramView missView = cachedService.getDiagramByShareToken(token);
        assertThat(missView.getDiagramId()).isEqualTo(diagramId);
        verify(tokenCache).put(share, ttl);
    }

    @Test
    @DisplayName("revokeShare chỉ evict ShareTokenCache sau khi xóa DB thành công")
    void revokeShare_evictsShareTokenCacheOnlyAfterSuccessfulDelete() {
        ShareTokenCache tokenCache = mock(ShareTokenCache.class);
        ShareService cachedService = new ShareService(
                shareRepository, diagramRepository, shareTokenCacheEnabledFlags(),
                DiagramCache.NO_OP, DiagramCache.DEFAULT_TTL, tokenCache, Duration.ofMinutes(5));

        when(diagramRepository.findById(diagramId)).thenReturn(Optional.of(sampleDiagram));
        UUID missingShareId = UUID.randomUUID();
        when(shareRepository.findById(missingShareId)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> cachedService.revokeShare(diagramId, missingShareId, Caller.user(ownerId)))
                .isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> cachedService.revokeShare(diagramId, missingShareId, Caller.user(otherUserId)))
                .isInstanceOf(ForbiddenException.class);
        verify(tokenCache, never()).evict(any());

        UUID shareId = UUID.randomUUID();
        DiagramShare share = new DiagramShare(shareId, diagramId, "revoked_tok", ShareRole.EDIT, Instant.now());
        when(shareRepository.findById(shareId)).thenReturn(Optional.of(share));
        cachedService.revokeShare(diagramId, shareId, Caller.user(ownerId));

        InOrder order = inOrder(shareRepository, tokenCache);
        order.verify(shareRepository).deleteById(shareId);
        order.verify(tokenCache).evict("revoked_tok");
    }

    @Test
    @DisplayName("updateShareRole chỉ evict ShareTokenCache sau khi cập nhật quyền DB thành công")
    void updateShareRole_evictsShareTokenCacheOnlyAfterSuccessfulRoleChange() {
        ShareTokenCache tokenCache = mock(ShareTokenCache.class);
        ShareService cachedService = new ShareService(
                shareRepository, diagramRepository, shareTokenCacheEnabledFlags(),
                DiagramCache.NO_OP, DiagramCache.DEFAULT_TTL, tokenCache, Duration.ofMinutes(5));

        when(diagramRepository.findById(diagramId)).thenReturn(Optional.of(sampleDiagram));
        UUID shareId = UUID.randomUUID();
        when(shareRepository.updateRole(shareId, diagramId, ShareRole.VIEW)).thenReturn(false);
        assertThatThrownBy(() -> cachedService.updateShareRole(
                diagramId, shareId, ShareRole.VIEW, Caller.user(ownerId)))
                .isInstanceOf(NotFoundException.class);
        verify(tokenCache, never()).evict(any());

        clearInvocations(shareRepository);
        DiagramShare updated = new DiagramShare(shareId, diagramId, "downgraded_tok", ShareRole.VIEW, Instant.now());
        when(shareRepository.updateRole(shareId, diagramId, ShareRole.VIEW)).thenReturn(true);
        when(shareRepository.findById(shareId)).thenReturn(Optional.of(updated));

        DiagramShare result = cachedService.updateShareRole(
                diagramId, shareId, ShareRole.VIEW, Caller.user(ownerId));
        assertThat(result.getRole()).isEqualTo(ShareRole.VIEW);

        InOrder order = inOrder(shareRepository, tokenCache);
        order.verify(shareRepository).updateRole(shareId, diagramId, ShareRole.VIEW);
        order.verify(tokenCache).evict("downgraded_tok");
    }

    private static FeatureFlags shareTokenCacheEnabledFlags() {
        return new FeatureFlags(false, false, true, false, false, false, false, false);
    }
}
