package com.diagramio.api.auth.dto;

import com.diagramio.api.validation.MaxUtf8Bytes;
import com.diagramio.domain.auth.PasswordPolicy;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record RegisterRequest(
        @NotBlank @Size(max = 50) String username,
        @NotBlank @Email @Size(max = 255) String email,
        @Schema(description = "Bắt buộc, không được để trống. Tối thiểu 8 đơn vị mã UTF-16 theo Java String.length(). "
                + "Tối đa 72 byte sau khi mã hóa UTF-8.")
        @NotBlank @Size(min = 8) @MaxUtf8Bytes(PasswordPolicy.MAX_UTF8_BYTES) String password) {
}
