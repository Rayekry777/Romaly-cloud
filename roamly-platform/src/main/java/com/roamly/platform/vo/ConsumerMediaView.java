package com.roamly.platform.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDateTime;

/** 与单体上传响应字段保持一致的消费者媒体视图。 */
@Schema(name = "MediaAssetVO", description = "临时媒体资产")
public record ConsumerMediaView(
        @Schema(type = "string", description = "媒体资产ID", example = "10001") String id,
        @Schema(description = "相对资源路径", example = "/media/user/review/1/2030/12/example.jpg") String path,
        @Schema(description = "实际识别的MIME类型", example = "image/jpeg") String mimeType,
        @Schema(description = "文件字节数", example = "204800") long size,
        @Schema(description = "图片像素宽度", example = "1080") int width,
        @Schema(description = "图片像素高度", example = "1440") int height,
        @Schema(description = "临时资产过期时间", format = "date-time") LocalDateTime expiresAt) {}
