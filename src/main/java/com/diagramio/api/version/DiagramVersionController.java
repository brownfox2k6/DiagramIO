package com.diagramio.api.version;

import com.diagramio.api.dto.ErrorResponse;
import com.diagramio.api.version.dto.CreateVersionRequest;
import com.diagramio.api.version.dto.DiagramVersionResponse;
import com.diagramio.api.version.dto.DiagramVersionSummaryResponse;
import com.diagramio.api.version.dto.RestoreVersionResponse;
import com.diagramio.domain.access.Caller;
import com.diagramio.domain.version.DiagramVersion;
import com.diagramio.domain.version.DiagramVersionService;
import com.diagramio.domain.version.DiagramVersionSummaryPage;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.propertyeditors.CustomNumberEditor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.WebDataBinder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.InitBinder;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

@RestController
@RequestMapping("/api/v1/diagrams/{id}/versions")
@Tag(name = "Diagram versions", description = "Lịch sử phiên bản (snapshot bất biến) và khôi phục sơ đồ")
@ApiResponse(responseCode = "401", description = "Chưa đăng nhập",
        content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
@ApiResponse(responseCode = "403", description = "Không đủ quyền với sơ đồ",
        content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
@ApiResponse(responseCode = "404", description = "Không tìm thấy sơ đồ hoặc phiên bản",
        content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
public class DiagramVersionController {

    private static final String TOTAL_COUNT_HEADER = "X-Total-Count";

    private final DiagramVersionService versionService;

    public DiagramVersionController(DiagramVersionService versionService) {
        this.versionService = versionService;
    }

    @InitBinder({"page", "size"})
    void bindPagination(WebDataBinder binder) {
        binder.registerCustomEditor(Integer.class, new CustomNumberEditor(Integer.class, false));
    }

    @GetMapping
    @Operation(summary = "Danh sách phiên bản đã lưu (mới nhất trước)",
            description = "Owner hoặc người có link chia sẻ view/edit. Bỏ cả page và size để lấy toàn bộ lịch sử, "
                    + "hoặc truyền cả hai để phân trang.")
    @ApiResponse(responseCode = "200", description = "Danh sách phiên bản",
            headers = @Header(name = TOTAL_COUNT_HEADER, description = "Tổng số phiên bản, chỉ có khi phân trang",
                    schema = @Schema(types = "integer", format = "int64", minimum = "0")))
    @ApiResponse(responseCode = "400", description = "Tham số phân trang thiếu hoặc không hợp lệ",
            content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    public ResponseEntity<List<DiagramVersionSummaryResponse>> list(
            @PathVariable("id") UUID diagramId,
            @Parameter(description = "Chỉ số trang tính từ 0",
                    schema = @Schema(types = "integer", format = "int32", minimum = "0"))
            @RequestParam(name = "page", required = false) Integer page,
            @Parameter(description = "Số phiên bản mỗi trang",
                    schema = @Schema(types = "integer", format = "int32", minimum = "1", maximum = "100"))
            @RequestParam(name = "size", required = false) Integer size,
            Caller caller) {
        if (page == null && size == null) {
            List<DiagramVersionSummaryResponse> body = versionService.listVersions(diagramId, caller).stream()
                    .map(DiagramVersionSummaryResponse::from)
                    .toList();
            return ResponseEntity.ok(body);
        }
        DiagramVersionSummaryPage result = versionService.listVersionPage(diagramId, caller, page, size);
        List<DiagramVersionSummaryResponse> body = result.items().stream()
                .map(DiagramVersionSummaryResponse::from)
                .toList();
        return ResponseEntity.ok().header(TOTAL_COUNT_HEADER, Long.toString(result.totalElements())).body(body);
    }

    @PostMapping
    @Operation(summary = "Lưu snapshot dữ liệu hiện tại kèm ghi chú", description = "Owner hoặc editor.")
    @ApiResponse(responseCode = "201", description = "Đã tạo phiên bản")
    @ApiResponse(responseCode = "400", description = "Ghi chú quá 255 ký tự",
            content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    @ApiResponse(responseCode = "409", description = "Sơ đồ đã bị sửa sau version client gửi lên, "
            + "hoặc có phiên bản khác được lưu cùng lúc; tải lại rồi thử lại",
            content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    public ResponseEntity<DiagramVersionResponse> create(@PathVariable("id") UUID diagramId,
                                                         @Valid @RequestBody(required = false)
                                                         CreateVersionRequest request,
                                                         Caller caller) {
        String note = request == null ? null : request.note();
        Integer expectedVersion = request == null ? null : request.version();
        DiagramVersion version = versionService.createVersion(diagramId, note, expectedVersion,
                caller);
        URI location = ServletUriComponentsBuilder.fromCurrentRequest()
                .path("/{versionId}")
                .buildAndExpand(version.id())
                .toUri();
        return ResponseEntity.created(location).body(DiagramVersionResponse.from(version));
    }

    @GetMapping("/{version_id}")
    @Operation(summary = "Chi tiết cấu trúc JSON của một phiên bản",
            description = "Owner hoặc người có link chia sẻ view/edit.")
    @ApiResponse(responseCode = "200", description = "Chi tiết phiên bản")
    public DiagramVersionResponse get(@PathVariable("id") UUID diagramId, @PathVariable("version_id") UUID versionId,
                                      Caller caller) {
        return DiagramVersionResponse.from(
                versionService.getVersion(diagramId, versionId, caller));
    }

    @PostMapping("/{version_id}/restore")
    @Operation(summary = "Khôi phục sơ đồ về phiên bản đã chọn",
            description = "Owner hoặc editor. Trạng thái hiện tại được tự động lưu thành một snapshot sao lưu "
                    + "trước khi ghi đè; version của sơ đồ tăng thêm 1.")
    @ApiResponse(responseCode = "200", description = "Đã khôi phục")
    @ApiResponse(responseCode = "409", description = "Sơ đồ vừa bị người khác cập nhật, thử lại",
            content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    public RestoreVersionResponse restore(@PathVariable("id") UUID diagramId, @PathVariable("version_id") UUID versionId,
                                          Caller caller) {
        return RestoreVersionResponse.from(
                versionService.restore(diagramId, versionId, caller));
    }
}
