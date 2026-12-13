package com.diagramio.domain.access;

import com.diagramio.domain.FeatureFlags;
import com.diagramio.domain.diagram.Diagram;
import com.diagramio.domain.diagram.DiagramMetadata;
import com.diagramio.domain.diagram.DiagramRepository;
import com.diagramio.domain.diagram.DiagramWriteMetadata;
import com.diagramio.domain.exception.DiagramNotFoundException;
import com.diagramio.domain.exception.ForbiddenException;
import com.diagramio.domain.exception.UnauthorizedException;
import java.util.UUID;

/**
 * Một chỗ duy nhất trả lời "sơ đồ có tồn tại không và người gọi có quyền không" cho mọi module,
 * để sơ đồ, phiên bản và chia sẻ trả cùng mã lỗi:
 * <ul>
 *   <li>không có sơ đồ: 404;</li>
 *   <li>bị từ chối và người gọi không có tài khoản lẫn link của sơ đồ này: 401 (đăng nhập có thể đổi kết quả);</li>
 *   <li>bị từ chối khi đã biết người gọi (có tài khoản, hoặc link view mà đòi sửa): 403.</li>
 * </ul>
 */
public class DiagramAccess {

    private final DiagramRepository diagramRepository;
    private final FeatureFlags featureFlags;

    public DiagramAccess(DiagramRepository diagramRepository, FeatureFlags featureFlags) {
        this.diagramRepository = diagramRepository;
        this.featureFlags = featureFlags;
    }

    /** Đọc sơ đồ và kiểm tra quyền; trả về sơ đồ nếu được phép. */
    public Diagram require(UUID diagramId, Caller caller, Permission permission) {
        Diagram diagram = diagramRepository.findById(requireId(diagramId))
                .orElseThrow(() -> new DiagramNotFoundException("Diagram not found: " + diagramId));
        check(DiagramMetadata.from(diagram), caller, permission);
        return diagram;
    }

    /** Kiểm tra quyền cho thao tác không cần nội dung sơ đồ. */
    public void requireAccess(UUID diagramId, Caller caller, Permission permission) {
        if (!featureFlags.listProjection()) {
            require(diagramId, caller, permission);
            return;
        }
        requireMetadata(diagramId, caller, permission);
    }

    /** Kiểm tra quyền và đọc metadata mà không kéo JSONB data. */
    public DiagramMetadata requireMetadata(UUID diagramId, Caller caller, Permission permission) {
        DiagramMetadata metadata = diagramRepository.findMetadataById(requireId(diagramId))
                .orElseThrow(() -> new DiagramNotFoundException("Diagram not found: " + diagramId));
        check(metadata, caller, permission);
        return metadata;
    }

    /** Kiểm tra quyền và đọc metadata phục vụ đường ghi mà không kéo JSONB data. */
    public DiagramWriteMetadata requireWriteMetadata(UUID diagramId, Caller caller, Permission permission) {
        DiagramWriteMetadata metadata = diagramRepository.findWriteMetadataById(requireId(diagramId))
                .orElseThrow(() -> new DiagramNotFoundException("Diagram not found: " + diagramId));
        check(metadata.toMetadata(), caller, permission);
        return metadata;
    }

    /** Kiểm tra quyền tùy chọn trên sơ đồ đã nạp, ví dụ quyền đổi trạng thái công khai. */
    public boolean permits(Diagram diagram, Caller caller, Permission permission) {
        return permission.isGrantedTo(caller, DiagramMetadata.from(diagram));
    }

    /** Kiểm tra quyền tùy chọn trên metadata đã nạp ở đường ghi. */
    public boolean permits(DiagramWriteMetadata metadata, Caller caller, Permission permission) {
        return permission.isGrantedTo(caller, metadata.toMetadata());
    }

    /** Kiểm tra quyền trên sơ đồ đã nạp từ cache hoặc nguồn khác. */
    public void check(Diagram diagram, Caller caller, Permission permission) {
        check(DiagramMetadata.from(diagram), caller, permission);
    }

    private static UUID requireId(UUID diagramId) {
        if (diagramId == null) {
            throw new DiagramNotFoundException("Diagram not found");
        }
        return diagramId;
    }

    public void check(DiagramMetadata diagram, Caller caller, Permission permission) {
        if (permission.isGrantedTo(caller, diagram)) {
            return;
        }
        if (!caller.hasIdentityFor(diagram)) {
            throw new UnauthorizedException("Authentication required");
        }
        throw new ForbiddenException(permission.deniedMessage());
    }
}
