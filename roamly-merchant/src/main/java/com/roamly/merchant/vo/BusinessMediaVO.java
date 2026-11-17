package com.roamly.merchant.vo;

import com.roamly.merchant.enums.BusinessMediaPurpose;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDateTime;

@Schema(description = "私有经营媒体摘要")
public record BusinessMediaVO(
        @Schema(type = "string", description = "经营媒体 ID") String id,
        @Schema(description = "媒体用途") BusinessMediaPurpose purpose,
        String purposeLabel,
        String originalFilename,
        String mimeType,
        long byteSize,
        int width,
        int height,
        @Schema(description = "鉴权内容读取路径") String contentPath,
        LocalDateTime expiresAt) {}
