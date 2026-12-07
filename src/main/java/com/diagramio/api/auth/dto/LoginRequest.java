package com.diagramio.api.auth.dto;

import com.diagramio.api.validation.MaxUtf8Bytes;
import com.diagramio.domain.auth.PasswordPolicy;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;

public record LoginRequest(
        @NotBlank String email,
        @Schema(description = "Bắt buộc, không được để trống. Tối đa 72 byte sau khi mã hóa UTF-8.")
        @NotBlank @MaxUtf8Bytes(PasswordPolicy.MAX_UTF8_BYTES) String password) {
}
