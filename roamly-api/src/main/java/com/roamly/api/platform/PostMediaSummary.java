package com.roamly.api.platform;

import io.swagger.v3.oas.annotations.media.Schema;

/** 动态展示所需的已提交媒体最小摘要。 */
@Schema(description = "动态媒体摘要")
public record PostMediaSummary(
        @Schema(type = "string", requiredMode = Schema.RequiredMode.REQUIRED) String id,
        @Schema(description = "兼容单体的相对资源地址", requiredMode = Schema.RequiredMode.REQUIRED) String path,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String mimeType,
        @Schema(minimum = "1", requiredMode = Schema.RequiredMode.REQUIRED) int width,
        @Schema(minimum = "1", requiredMode = Schema.RequiredMode.REQUIRED) int height) {}
