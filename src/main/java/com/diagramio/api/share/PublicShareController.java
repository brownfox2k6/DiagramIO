package com.diagramio.api.share;

import com.diagramio.api.ConditionalRequestSupport;
import com.diagramio.api.dto.ErrorResponse;
import com.diagramio.api.share.dto.SharedDiagramResponse;
import com.diagramio.domain.FeatureFlags;
import com.diagramio.domain.share.SharedDiagramView;
import com.diagramio.domain.share.ShareService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/shares")
@SecurityRequirements
@Tag(name = "Public Sharing", description = "Truy xuất sơ đồ công khai thông qua mã chia sẻ (Không yêu cầu đăng nhập)")
public class PublicShareController {

    private final ShareService shareService;
    private final FeatureFlags featureFlags;

    public PublicShareController(ShareService shareService, FeatureFlags featureFlags) {
        this.shareService = shareService;
        this.featureFlags = featureFlags;
    }

    @GetMapping("/{token}")
    @ApiResponse(responseCode = "200", description = "Sơ đồ và quyền của token (view/edit)",
            headers = @Header(name = HttpHeaders.ETAG,
                    description = "Entity tag xác định phiên bản sơ đồ và quyền của share link (chỉ gắn khi bật FeatureFlags.etag)",
                    schema = @Schema(types = "string", example = "\"s-550e8400-e29b-41d4-a716-446655440000-v1-priv-view\"")))
    @ApiResponse(responseCode = "304", description = "Sơ đồ và quyền chia sẻ chưa thay đổi so với If-None-Match (body rỗng; chỉ trả khi bật FeatureFlags.etag và token còn hợp lệ)",
            headers = @Header(name = HttpHeaders.ETAG,
                    description = "Entity tag hiện tại của sơ đồ chia sẻ",
                    schema = @Schema(types = "string")),
            content = @Content)
    @ApiResponse(responseCode = "404", description = "Token không tồn tại hoặc đã bị thu hồi",
            content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    @Operation(summary = "Truy xuất thông tin và cấu trúc sơ đồ qua token chia sẻ",
            description = "Ai có token hợp lệ đều có thể xem cấu trúc sơ đồ và quyền tương ứng (view/edit). "
                    + "Khi bật FeatureFlags.etag, trả kèm header ETag và hỗ trợ If-None-Match -> 304 Not Modified.")
    public ResponseEntity<SharedDiagramResponse> getSharedDiagram(
            @PathVariable("token") String token,
            @Parameter(description = "ETag phía client dùng cho conditional request (trả 304 nếu khớp và bật FeatureFlags.etag)")
            @RequestHeader(value = HttpHeaders.IF_NONE_MATCH, required = false) String ifNoneMatch) {
        SharedDiagramView diagramView = shareService.getDiagramByShareToken(token);
        return ConditionalRequestSupport.respond(
                featureFlags,
                ifNoneMatch,
                ConditionalRequestSupport.etagForSharedDiagram(diagramView),
                () -> SharedDiagramResponse.fromDomain(diagramView));
    }
}
