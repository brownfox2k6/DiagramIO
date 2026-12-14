package com.diagramio.api.diagram;

import com.diagramio.api.dto.ErrorResponse;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.diagramio.domain.access.Caller;
import com.diagramio.domain.export.DiagramExportService;
import com.diagramio.domain.export.ExportFormat;
import com.diagramio.domain.export.ExportJob;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import java.net.URI;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping(DiagramExportController.EXPORT_PATH)
@ApiResponse(responseCode = "401", description = "Authentication required",
        content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE, schema = @Schema(implementation = ErrorResponse.class)))
@ApiResponse(responseCode = "403", description = "View permission required",
        content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE, schema = @Schema(implementation = ErrorResponse.class)))
@ApiResponse(responseCode = "404", description = "Diagram or export job not found",
        content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE, schema = @Schema(implementation = ErrorResponse.class)))
@SecurityRequirements
public class DiagramExportController {

    static final String EXPORT_PATH = "/api/v1/diagrams/{id}/exports";

    private final DiagramExportService exports;

    public DiagramExportController(DiagramExportService exports) {
        this.exports = exports;
    }

    public record ExportRequest(
            @Schema(allowableValues = {"JSON", "SVG", "PNG"}, requiredMode = Schema.RequiredMode.REQUIRED)
            @NotBlank @Pattern(regexp = "JSON|SVG|PNG") String format) {}

    @Schema(requiredProperties = {"jobId", "status", "statusUrl"})
    public record ExportAccepted(
            UUID jobId,
            @Schema(implementation = String.class, types = "string", _const = "PENDING") ExportJob.Status status,
            @Schema(types = "string", format = "uri-reference") String statusUrl) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(requiredProperties = {"jobId", "status"})
    public record ExportStatus(
            UUID jobId,
            ExportJob.Status status,
            @Schema(description = "Present when the export job is COMPLETED", types = "string",
                    format = "uri-reference", requiredMode = Schema.RequiredMode.NOT_REQUIRED) String downloadUrl) {}

    @PostMapping
    @Operation(operationId = "requestDiagramExport", tags = "Diagrams", summary = "Request a diagram export",
            description = "Requires diagram view permission through public visibility, JWT or X-Share-Token.")
    @ApiResponse(responseCode = "202", description = "Export queued",
            headers = {
                @Header(name = HttpHeaders.LOCATION, schema = @Schema(types = "string", format = "uri-reference")),
                @Header(name = HttpHeaders.CACHE_CONTROL, schema = @Schema(types = "string", _const = "no-store"))
            },
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE, schema = @Schema(implementation = ExportAccepted.class)))
    @ApiResponse(responseCode = "400", description = "Invalid export format",
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE, schema = @Schema(implementation = ErrorResponse.class)))
    @ApiResponse(responseCode = "409", description = "Diagram changed or exceeds the export snapshot size limit",
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE, schema = @Schema(implementation = ErrorResponse.class)))
    @ApiResponse(responseCode = "503", description = "Export capacity exhausted",
            headers = @Header(name = HttpHeaders.RETRY_AFTER,
                    description = "Minimum number of seconds to wait before retrying",
                    schema = @Schema(types = "integer", format = "int64", minimum = "1")),
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE, schema = @Schema(implementation = ErrorResponse.class)))
    public ResponseEntity<ExportAccepted> request(
            @PathVariable UUID id, Caller caller, @Valid @RequestBody ExportRequest request) {
        ExportJob job = exports.request(id, caller, ExportFormat.valueOf(request.format()));
        String location = statusPath(id, job.id());
        return ResponseEntity.accepted().location(URI.create(location)).cacheControl(CacheControl.noStore())
                .body(new ExportAccepted(job.id(), job.status(), location));
    }

    @GetMapping("/{jobId}")
    @Operation(operationId = "getDiagramExportStatus", tags = "Diagrams", summary = "Check diagram export status",
            description = "Requires VIEW permission on the current diagram. If the diagram is now public but the "
                    + "export snapshot was created while it was private, the caller also needs VIEW_HISTORY permission. "
                    + "Anonymous access is allowed only when these checks pass. Calls with a Bearer JWT or "
                    + "X-Share-Token also require these permissions.")
    @ApiResponse(responseCode = "200", description = "Export job status",
            headers = @Header(name = HttpHeaders.CACHE_CONTROL, schema = @Schema(types = "string", _const = "no-store")),
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE, schema = @Schema(implementation = ExportStatus.class)))
    public ResponseEntity<ExportStatus> status(@PathVariable UUID id, @PathVariable UUID jobId, Caller caller) {
        ExportJob job = exports.status(id, caller, jobId);
        String downloadUrl = job.status() == ExportJob.Status.COMPLETED ? statusPath(id, jobId) + "/download" : null;
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(new ExportStatus(job.id(), job.status(), downloadUrl));
    }

    @GetMapping("/{jobId}/download")
    @Operation(operationId = "downloadDiagramExport", tags = "Diagrams", summary = "Download a completed diagram export",
            description = "Requires VIEW permission on the current diagram. If the diagram is now public but the "
                    + "export snapshot was created while it was private, the caller also needs VIEW_HISTORY permission. "
                    + "Anonymous access is allowed only when these checks pass. Calls with a Bearer JWT or "
                    + "X-Share-Token also require these permissions.")
    @ApiResponse(responseCode = "200", description = "Export file",
            headers = {
                @Header(name = HttpHeaders.CONTENT_DISPOSITION, schema = @Schema(types = "string")),
                @Header(name = HttpHeaders.CACHE_CONTROL, schema = @Schema(types = "string", _const = "no-store"))
            },
            content = {
                @Content(mediaType = MediaType.APPLICATION_JSON_VALUE, schema = @Schema(type = "object")),
                @Content(mediaType = "image/svg+xml", schema = @Schema(type = "string")),
                @Content(mediaType = MediaType.IMAGE_PNG_VALUE, schema = @Schema(type = "string", format = "binary"))
            })
    @ApiResponse(responseCode = "409", description = "Export result is not available",
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE, schema = @Schema(implementation = ErrorResponse.class)))
    public ResponseEntity<byte[]> download(@PathVariable UUID id, @PathVariable UUID jobId, Caller caller) {
        DiagramExportService.Download result = exports.download(id, caller, jobId);
        MediaType type = switch (result.format()) {
            case JSON -> MediaType.APPLICATION_JSON;
            case SVG -> MediaType.valueOf("image/svg+xml");
            case PNG -> MediaType.IMAGE_PNG;
        };
        String filename = "diagram-" + id + "." + result.format().extension();
        return ResponseEntity.ok().contentType(type).cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(filename).build().toString())
                .body(result.content());
    }

    private static String statusPath(UUID id, UUID jobId) {
        return EXPORT_PATH.replace("{id}", id.toString()) + "/" + jobId;
    }
}
