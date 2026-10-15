package com.roamly.api.platform;

import io.swagger.v3.oas.annotations.media.Schema;

/** 点评展示所需的最小媒体摘要，不暴露存储桶或对象凭据。 */
@Schema(description = "点评媒体摘要")
public record ReviewMediaSummary(
        @Schema(type = "string") String id,
        @Schema(description = "兼容单体的相对资源地址") String url,
        String mimeType,
        long size,
        int width,
        int height) {}
