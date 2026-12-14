package com.diagramio.config;

import com.diagramio.api.CurrentUser;
import com.diagramio.api.dto.ErrorResponse;
import com.diagramio.domain.access.Caller;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.Paths;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.parameters.RequestBody;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import io.swagger.v3.oas.models.servers.Server;
import java.util.List;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springdoc.core.utils.SpringDocUtils;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;

/**
 * Tài liệu OpenAPI. Mặc định mọi endpoint nhận JWT (bearerAuth) hoặc token chia sẻ (shareToken);
 * endpoint công khai đánh dấu @SecurityRequirements() để bỏ yêu cầu này.
 */
@Configuration
public class OpenApiConfig {

    public static final String BEARER_AUTH = "bearerAuth";
    public static final String SHARE_TOKEN = "shareToken";

    private static final MediaType JSON_SUFFIX = new MediaType("application", "*+json");

    static {
        // Caller và @CurrentUser do CallerArgumentResolver cấp từ token, không phải tham số client gửi
        SpringDocUtils.getConfig()
                .addRequestWrapperToIgnore(Caller.class)
                .addAnnotationsToIgnore(CurrentUser.class);
    }

    @Bean
    public OpenAPI openApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("DiagramIO API")
                        .version("v1")
                        .description("REST API cho dịch vụ vẽ sơ đồ UML/ERD trực tuyến. "
                                + "Đăng nhập lấy access token (bearerAuth), hoặc dùng token của link chia sẻ "
                                + "qua header X-Share-Token (shareToken) để xem/sửa sơ đồ được chia sẻ."))
                // URL tương đối: Swagger UI gọi đúng host đang mở nó (máy dev, Docker, sau proxy),
                // và docs/openapi.yaml xuất lại không phụ thuộc cổng đang chạy
                .servers(List.of(new Server().url("/").description("Cùng host với Swagger UI")))
                .components(new Components()
                        .addSecuritySchemes(BEARER_AUTH, new SecurityScheme()
                                .type(SecurityScheme.Type.HTTP)
                                .scheme("bearer")
                                .bearerFormat("JWT"))
                        .addSecuritySchemes(SHARE_TOKEN, new SecurityScheme()
                                .type(SecurityScheme.Type.APIKEY)
                                .in(SecurityScheme.In.HEADER)
                                .name("X-Share-Token")
                                .description("Token của link chia sẻ (view/edit), lấy từ POST /api/v1/diagrams/{id}/shares")))
                // Hai mục riêng = một trong hai là đủ
                .addSecurityItem(new SecurityRequirement().addList(BEARER_AUTH))
                .addSecurityItem(new SecurityRequirement().addList(SHARE_TOKEN));
    }

    @Bean
    OpenApiCustomizer exportSecurityRequirements() {
        return api -> {
            Paths paths = api.getPaths();
            if (paths == null) {
                return;
            }
            String exports = "/api/v1/diagrams/{id}/exports";
            setExportSecurity(paths.get(exports), PathItem.HttpMethod.POST);
            setExportSecurity(paths.get(exports + "/{jobId}"), PathItem.HttpMethod.GET);
            setExportSecurity(paths.get(exports + "/{jobId}/download"), PathItem.HttpMethod.GET);
        };
    }

    private static void setExportSecurity(PathItem path, PathItem.HttpMethod method) {
        if (path == null) {
            return;
        }
        Operation operation = path.readOperationsMap().get(method);
        if (operation != null) {
            // Anonymous access is possible for public diagrams and remains subject to the view permission check.
            operation.setSecurity(List.of(
                    new SecurityRequirement(),
                    new SecurityRequirement().addList(BEARER_AUTH),
                    new SecurityRequirement().addList(SHARE_TOKEN)));
        }
    }

    @Bean
    OpenApiCustomizer requestBodyLimitResponses() {
        return api -> {
            if (api.getPaths() == null) {
                return;
            }
            api.getPaths().forEach((path, pathItem) -> {
                if (path.startsWith("/api/v1/")) {
                    pathItem.readOperationsMap().forEach((method, operation) -> {
                        if (method != PathItem.HttpMethod.OPTIONS && acceptsJson(operation.getRequestBody())) {
                            operation.getResponses().computeIfAbsent("413", code -> payloadTooLarge());
                        }
                    });
                }
            });
        };
    }

    private static boolean acceptsJson(RequestBody requestBody) {
        return requestBody != null && requestBody.getContent() != null
                && requestBody.getContent().keySet().stream()
                        .map(MediaType::parseMediaType)
                        .anyMatch(type -> MediaType.APPLICATION_JSON.includes(type) || JSON_SUFFIX.includes(type));
    }

    private static ApiResponse payloadTooLarge() {
        Schema<?> schema = new Schema<>().$ref("#/components/schemas/" + ErrorResponse.class.getSimpleName());
        return new ApiResponse()
                .description("Payload Too Large. Kích thước toàn bộ HTTP request body vượt giới hạn cấu hình "
                        + "`diagramio.security.max-request-body-bytes` (mặc định 3 MiB, tương đương 3145728 byte).")
                .content(new Content().addMediaType(MediaType.APPLICATION_JSON_VALUE,
                        new io.swagger.v3.oas.models.media.MediaType().schema(schema)));
    }
}
