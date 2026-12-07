package com.diagramio.api.user.dto;

import com.diagramio.api.validation.MaxUtf8Bytes;
import com.diagramio.domain.auth.PasswordPolicy;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record ChangePasswordRequest(
        @Schema(description = "Bắt buộc, không được để trống. Tối đa 72 byte sau khi mã hóa UTF-8.")
        @NotBlank @MaxUtf8Bytes(PasswordPolicy.MAX_UTF8_BYTES) String currentPassword,
        @Schema(description = "Bắt buộc, không được để trống. Tối thiểu 8 đơn vị mã UTF-16 theo Java String.length(). "
                + "Tối đa 72 byte sau khi mã hóa UTF-8.")
        @NotBlank @Size(min = 8) @MaxUtf8Bytes(PasswordPolicy.MAX_UTF8_BYTES) String newPassword) {
}
