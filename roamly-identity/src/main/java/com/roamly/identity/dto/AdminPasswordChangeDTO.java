package com.roamly.identity.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** 管理员修改本人密码请求。 */
@Schema(description = "管理员修改本人密码请求")
public record AdminPasswordChangeDTO(
    @NotBlank @Size(max = 64) @Schema(accessMode = Schema.AccessMode.WRITE_ONLY) String currentPassword,
    @NotBlank @Pattern(regexp = "^(?=.*[A-Za-z])(?=.*\\d).{8,64}$") @Schema(accessMode = Schema.AccessMode.WRITE_ONLY) String newPassword) {}
