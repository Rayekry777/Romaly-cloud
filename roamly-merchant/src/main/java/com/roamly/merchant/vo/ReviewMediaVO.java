package com.roamly.merchant.vo;

import io.swagger.v3.oas.annotations.media.Schema;

/** 点评中已绑定图片的展示信息。 */
@Schema(name = "ReviewMediaVO", description = "商户点评图片")
public record ReviewMediaVO(
        @Schema(type = "string") String id,
        @Schema(description = "图片资源地址") String url,
        @Schema(description = "图片MIME类型") String mimeType,
        @Schema(description = "文件字节数") long size,
        @Schema(description = "图片像素宽度") int width,
        @Schema(description = "图片像素高度") int height) {}
