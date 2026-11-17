package com.roamly.product.vo;

import com.roamly.product.enums.BusinessMediaPurpose;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDateTime;

/** 私有经营媒体摘要。 */
@Schema(description = "私有经营媒体摘要")
public record BusinessMediaVO(
        @Schema(type = "string") String id,
        BusinessMediaPurpose purpose,
        String purposeLabel,
        String originalFilename,
        String mimeType,
        long byteSize,
        int width,
        int height,
        String contentPath,
        LocalDateTime expiresAt) {}
