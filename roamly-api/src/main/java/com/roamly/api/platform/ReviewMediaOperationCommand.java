package com.roamly.api.platform;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

/** 提交或回滚点评媒体准备结果的最小命令。 */
@Schema(description = "点评媒体提交或回滚命令")
public record ReviewMediaOperationCommand(
        @NotBlank @Pattern(regexp = "^[1-9][0-9]*$")
        @Schema(type = "string", requiredMode = Schema.RequiredMode.REQUIRED) String reviewId,
        @NotBlank @Pattern(regexp = "^[A-Za-z0-9._:-]{8,128}$")
        @Schema(description = "准备阶段返回的操作ID") String operationId) {}
