package com.diagramio.api.auth;

import com.diagramio.api.CurrentUser;
import com.diagramio.api.auth.dto.LoginRequest;
import com.diagramio.api.auth.dto.RefreshTokenRequest;
import com.diagramio.api.auth.dto.RegisterRequest;
import com.diagramio.api.auth.dto.TokenResponse;
import com.diagramio.api.dto.ErrorResponse;
import com.diagramio.api.user.dto.UserResponse;
import com.diagramio.config.OpenApiConfig;
import com.diagramio.domain.auth.AuthService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth")
@Tag(name = "Auth", description = "Đăng ký, đăng nhập, refresh token, đăng xuất")
public class AuthController {

    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    @PostMapping("/register")
    @SecurityRequirements
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Đăng ký tài khoản mới")
    @ApiResponse(responseCode = "201", description = "Đã tạo tài khoản")
    @ApiResponse(responseCode = "400", description = "Dữ liệu đăng ký không hợp lệ, gồm mật khẩu vượt 72 byte UTF-8. "
            + "Thông báo lỗi giới hạn byte là `password: must be at most 72 UTF-8 bytes`.",
            content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    @ApiResponse(responseCode = "409", description = "Email hoặc username đã tồn tại",
            content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    @ApiResponse(responseCode = "429", description = "Vượt giới hạn tần suất yêu cầu xác thực (chỉ áp dụng khi bật FeatureFlags.rateLimiting)",
            headers = @Header(name = HttpHeaders.RETRY_AFTER,
                    description = "Số giây tối thiểu cần chờ trước khi thử lại",
                    schema = @Schema(types = "integer", format = "int64", minimum = "1")),
            content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    @ApiResponse(responseCode = "503", description = "Xử lý mật khẩu đang quá tải, hãy thử lại",
            headers = @Header(name = HttpHeaders.RETRY_AFTER,
                    description = "Số giây tối thiểu cần chờ trước khi thử lại",
                    schema = @Schema(types = "integer", format = "int64", minimum = "1")),
            content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    public UserResponse register(@Valid @RequestBody RegisterRequest request) {
        return UserResponse.from(authService.register(request.username(), request.email(), request.password()));
    }

    @PostMapping("/login")
    @SecurityRequirements
    @Operation(summary = "Đăng nhập bằng email/mật khẩu, cấp access token và refresh token")
    @ApiResponse(responseCode = "200", description = "Cặp access token và refresh token")
    @ApiResponse(responseCode = "400", description = "Dữ liệu đăng nhập không hợp lệ, gồm mật khẩu vượt 72 byte UTF-8. "
            + "Thông báo lỗi giới hạn byte là `password: must be at most 72 UTF-8 bytes`.",
            content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    @ApiResponse(responseCode = "401", description = "Sai email hoặc mật khẩu sau khi dữ liệu yêu cầu đã qua kiểm tra",
            content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    @ApiResponse(responseCode = "429", description = "Vượt giới hạn tần suất yêu cầu xác thực (chỉ áp dụng khi bật FeatureFlags.rateLimiting)",
            headers = @Header(name = HttpHeaders.RETRY_AFTER,
                    description = "Số giây tối thiểu cần chờ trước khi thử lại",
                    schema = @Schema(types = "integer", format = "int64", minimum = "1")),
            content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    @ApiResponse(responseCode = "503", description = "Xử lý mật khẩu đang quá tải, hãy thử lại",
            headers = @Header(name = HttpHeaders.RETRY_AFTER,
                    description = "Số giây tối thiểu cần chờ trước khi thử lại",
                    schema = @Schema(types = "integer", format = "int64", minimum = "1")),
            content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    public TokenResponse login(@Valid @RequestBody LoginRequest request) {
        return TokenResponse.from(authService.login(request.email(), request.password()));
    }

    @PostMapping("/refresh-token")
    @SecurityRequirements
    @Operation(summary = "Đổi refresh token lấy cặp token mới",
            description = "Dùng lại refresh token đã thu hồi sẽ vô hiệu hóa phiên đăng nhập tương ứng.")
    @ApiResponse(responseCode = "200", description = "Cặp token mới")
    @ApiResponse(responseCode = "400", description = "Thiếu refresh token",
            content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    @ApiResponse(responseCode = "401", description = "Refresh token sai, hết hạn hoặc đã dùng",
            content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    @ApiResponse(responseCode = "429", description = "Vượt giới hạn tần suất yêu cầu xác thực (chỉ áp dụng khi bật FeatureFlags.rateLimiting)",
            headers = @Header(name = HttpHeaders.RETRY_AFTER,
                    description = "Số giây tối thiểu cần chờ trước khi thử lại",
                    schema = @Schema(types = "integer", format = "int64", minimum = "1")),
            content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    public TokenResponse refreshToken(@Valid @RequestBody RefreshTokenRequest request) {
        return TokenResponse.from(authService.refresh(request.refreshToken()));
    }

    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Đăng xuất phiên tương ứng với refresh token")
    @ApiResponse(responseCode = "204", description = "Đã xử lý yêu cầu đăng xuất")
    @ApiResponse(responseCode = "400", description = "Thiếu refresh token",
            content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    @ApiResponse(responseCode = "401", description = "Chưa đăng nhập (chỉ cầm token chia sẻ là chưa đủ)",
            content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    @SecurityRequirement(name = OpenApiConfig.BEARER_AUTH)
    public void logout(@CurrentUser UUID userId, @Valid @RequestBody RefreshTokenRequest request) {
        authService.logout(userId, request.refreshToken());
    }
}
