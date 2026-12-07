package com.diagramio.api.user;

import com.diagramio.api.CurrentUser;
import com.diagramio.api.dto.ErrorResponse;
import com.diagramio.api.user.dto.ChangePasswordRequest;
import com.diagramio.api.user.dto.UserResponse;
import com.diagramio.config.OpenApiConfig;
import com.diagramio.domain.user.UserService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/users/me")
@Tag(name = "Users", description = "Tài khoản của người đang đăng nhập")
@SecurityRequirement(name = OpenApiConfig.BEARER_AUTH)
public class UserController {

    private final UserService userService;

    public UserController(UserService userService) {
        this.userService = userService;
    }

    @GetMapping
    @Operation(summary = "Lấy thông tin cá nhân")
    @ApiResponse(responseCode = "200", description = "Thông tin tài khoản")
    @ApiResponse(responseCode = "401", description = "Chưa đăng nhập (chỉ cầm token chia sẻ là chưa đủ)",
            content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    public UserResponse me(@CurrentUser UUID userId) {
        return UserResponse.from(userService.getById(userId));
    }

    @PatchMapping("/password")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Đổi mật khẩu (yêu cầu mật khẩu cũ)")
    @ApiResponse(responseCode = "204", description = "Đã đổi mật khẩu")
    @ApiResponse(responseCode = "400",
            description = "Mật khẩu hiện tại sai hoặc dữ liệu yêu cầu không hợp lệ, "
                    + "gồm `currentPassword` hoặc `newPassword` vượt 72 byte UTF-8. "
                    + "Thông báo theo trường là `currentPassword: must be at most 72 UTF-8 bytes` hoặc "
                    + "`newPassword: must be at most 72 UTF-8 bytes`.",
            content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    @ApiResponse(responseCode = "401", description = "Chưa đăng nhập (chỉ cầm token chia sẻ là chưa đủ)",
            content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    @ApiResponse(responseCode = "503", description = "Xử lý mật khẩu đang quá tải, hãy thử lại",
            headers = @Header(name = HttpHeaders.RETRY_AFTER,
                    description = "Số giây tối thiểu cần chờ trước khi thử lại",
                    schema = @Schema(types = "integer", format = "int64", minimum = "1")),
            content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    public void changePassword(@CurrentUser UUID userId,
                               @Valid @RequestBody ChangePasswordRequest request) {
        userService.changePassword(userId, request.currentPassword(), request.newPassword());
    }
}
