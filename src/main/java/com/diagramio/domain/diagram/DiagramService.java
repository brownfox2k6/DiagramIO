package com.diagramio.domain.diagram;

import com.diagramio.domain.FeatureFlags;
import com.diagramio.domain.access.Caller;
import com.diagramio.domain.access.DiagramAccess;
import com.diagramio.domain.access.Permission;
import com.diagramio.domain.cache.DiagramCache;
import com.diagramio.domain.cache.ShareTokenCache;
import com.diagramio.domain.exception.InvalidInputException;
import com.diagramio.domain.exception.OptimisticLockConflictException;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Domain rules for diagram management. This class intentionally has no framework dependency. */
public class DiagramService {

    public static final int MAX_PAGE_SIZE = 100;

    private final DiagramRepository repository;
    private final DiagramAccess access;
    private final FeatureFlags featureFlags;
    private final DiagramCache diagramCache;
    private final Duration diagramCacheTtl;
    private final ShareTokenCache shareTokenCache;

    public DiagramService(DiagramRepository repository) {
        this(repository, FeatureFlags.allDisabled());
    }

    public DiagramService(DiagramRepository repository, FeatureFlags featureFlags) {
        this(repository, featureFlags, DiagramCache.NO_OP, DiagramCache.DEFAULT_TTL, ShareTokenCache.NO_OP);
    }

    public DiagramService(DiagramRepository repository, FeatureFlags featureFlags,
                          DiagramCache diagramCache, Duration diagramCacheTtl) {
        this(repository, featureFlags, diagramCache, diagramCacheTtl, ShareTokenCache.NO_OP);
    }

    public DiagramService(DiagramRepository repository, FeatureFlags featureFlags,
                          DiagramCache diagramCache, Duration diagramCacheTtl,
                          ShareTokenCache shareTokenCache) {
        this.repository = repository;
        this.access = new DiagramAccess(repository, featureFlags);
        this.featureFlags = featureFlags;
        this.diagramCache = Objects.requireNonNull(diagramCache, "diagramCache must not be null");
        this.diagramCacheTtl = diagramCacheTtl != null ? diagramCacheTtl : DiagramCache.DEFAULT_TTL;
        this.shareTokenCache = Objects.requireNonNull(shareTokenCache, "shareTokenCache must not be null");
    }

    public Diagram createDiagram(Diagram diagram) {
        if (diagram == null) {
            throw new InvalidInputException("Diagram is required");
        }
        requireType(diagram.getDiagramType());
        if (diagram.getData() == null) {
            diagram.setData(DiagramData.EMPTY);
        }

        Instant now = Instant.now();
        diagram.setVersion(1);
        diagram.setPublic(false);
        diagram.setCreatedAt(now);
        diagram.setUpdatedAt(now);
        return repository.save(diagram);
    }

    /**
     * Owner hoặc người cầm link edit được sửa. Chỉ owner được đổi trạng thái công khai;
     * người sửa qua link gửi isPublic khác thì giữ nguyên giá trị cũ.
     * updatedBy là người đăng nhập, NULL nếu sửa qua link mà không đăng nhập.
     */
    public Diagram updateDiagram(UUID id, String title, DiagramType diagramType, DiagramData data,
                                 boolean isPublic, Caller caller, Integer requestVersion) {
        if (id == null) {
            throw new InvalidInputException("Diagram id is required");
        }
        if (featureFlags.writeOptimization()) {
            return updateDiagramOptimized(id, title, diagramType, data, isPublic, caller, requestVersion);
        }
        Diagram current = access.require(id, caller, Permission.EDIT);
        validateUpdateInputs(id, requestVersion, current.getVersion(), diagramType, data);

        Instant now = Instant.now();
        current.updateMetadata(title, diagramType, caller.userId(), now);
        current.replaceContent(data, caller.userId(), now);
        // Chỉ owner đổi được trạng thái công khai; người sửa qua link gửi giá trị khác thì bỏ qua
        if (access.permits(current, caller, Permission.MANAGE)) {
            current.setPublic(isPublic);
        }
        Diagram saved = repository.save(current);
        evictReadCache(id);
        return saved;
    }

    private Diagram updateDiagramOptimized(
            UUID id,
            String title,
            DiagramType diagramType,
            DiagramData data,
            boolean isPublic,
            Caller caller,
            Integer requestVersion) {
        DiagramWriteMetadata current = access.requireWriteMetadata(id, caller, Permission.EDIT);
        validateUpdateInputs(id, requestVersion, current.version(), diagramType, data);

        boolean effectivePublic = access.permits(current, caller, Permission.MANAGE)
                ? isPublic
                : current.isPublic();
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        int updatedRows = repository.updateIfVersionMatches(
                id, title, diagramType, data, effectivePublic, caller.userId(), now, requestVersion);
        if (updatedRows == 0) {
            Integer latestVersion = repository.findWriteMetadataById(id)
                    .map(DiagramWriteMetadata::version)
                    .orElse(null);
            throw new OptimisticLockConflictException(id, requestVersion, latestVersion);
        }
        evictReadCache(id);
        return new Diagram(
                id,
                title,
                diagramType,
                data,
                requestVersion + 1,
                effectivePublic,
                current.ownerId(),
                caller.userId(),
                current.createdAt(),
                now);
    }

    private void validateUpdateInputs(
            UUID id, Integer requestVersion, Integer currentVersion, DiagramType diagramType, DiagramData data) {
        checkVersion(id, requestVersion, currentVersion);
        requireType(diagramType);
        if (data == null) {
            throw new InvalidInputException("data must be valid JSON");
        }
    }

    private void evictReadCache(UUID id) {
        if (featureFlags.readCache()) {
            diagramCache.evict(id);
        }
    }

    public void deleteDiagram(UUID id, Caller caller) {
        access.requireAccess(id, caller, Permission.MANAGE);
        if (featureFlags.listProjection()) {
            repository.deleteByIdAndOwnerId(id, caller.userId());
        } else {
            repository.deleteById(id);
        }
        if (featureFlags.readCache()) {
            diagramCache.evict(id);
        }
        if (featureFlags.shareTokenCache()) {
            shareTokenCache.evictByDiagramId(id);
        }
    }

    public Diagram getDiagramById(UUID id, Caller caller) {
        if (!featureFlags.readCache() || id == null) {
            return access.require(id, caller, Permission.VIEW);
        }
        Optional<Diagram> cached = diagramCache.get(id);
        if (cached.isPresent()) {
            Diagram diagram = cached.get();
            access.check(diagram, caller, Permission.VIEW);
            return diagram;
        }
        Diagram loaded = access.require(id, caller, Permission.VIEW);
        diagramCache.put(loaded, diagramCacheTtl);
        return loaded;
    }

    /** diagramType null = mọi loại. */
    public List<Diagram> getDiagramsByOwner(UUID ownerId, DiagramType diagramType, String title,
                                            int page, int size) {
        validatePage(page, size);
        return repository.findByOwnerId(ownerId, diagramType, normalizeFilter(title), page, size);
    }

    public long countDiagramsByOwner(UUID ownerId, DiagramType diagramType, String title) {
        return repository.countByOwnerId(ownerId, diagramType, normalizeFilter(title));
    }

    public DiagramSummaryPage getMyDiagramSummaryPage(
            UUID ownerId, DiagramType diagramType, String title, int page, int size) {
        validatePage(page, size);
        String filter = normalizeFilter(title);
        if (featureFlags.listProjection()) {
            return repository.findSummaryPageByOwnerId(ownerId, diagramType, filter, page, size);
        }

        List<DiagramSummary> items = repository.findByOwnerId(ownerId, diagramType, filter, page, size)
                .stream()
                .map(DiagramSummary::from)
                .toList();
        long totalElements = repository.countByOwnerId(ownerId, diagramType, filter);
        return new DiagramSummaryPage(items, totalElements);
    }

    public List<Diagram> getPublicDiagrams(int page, int size) {
        validatePage(page, size);
        return repository.findPublicDiagrams(page, size);
    }

    public long countPublicDiagrams() {
        return repository.countPublicDiagrams();
    }

    public DiagramSummaryPage getPublicDiagramSummaryPage(int page, int size) {
        validatePage(page, size);
        if (featureFlags.listProjection()) {
            return repository.findPublicSummaryPage(page, size);
        }

        List<DiagramSummary> items = repository.findPublicDiagrams(page, size)
                .stream()
                .map(DiagramSummary::from)
                .toList();
        long totalElements = repository.countPublicDiagrams();
        return new DiagramSummaryPage(items, totalElements);
    }

    private void checkVersion(UUID id, Integer requestedVersion, Integer currentVersion) {
        if (requestedVersion == null || currentVersion == null || !requestedVersion.equals(currentVersion)) {
            throw new OptimisticLockConflictException(id, requestedVersion, currentVersion);
        }
    }

    private void requireType(DiagramType diagramType) {
        if (diagramType == null) {
            throw new InvalidInputException("diagramType must be UML or ERD");
        }
    }

    private void validatePage(int page, int size) {
        if (page < 0 || size < 1 || size > MAX_PAGE_SIZE) {
            throw new InvalidInputException("page must be non-negative and size must be between 1 and " + MAX_PAGE_SIZE);
        }
    }

    private String normalizeFilter(String value) {
        return value == null || value.isBlank() ? "" : value.trim();
    }

}
