package com.roamly.api.platform;

import java.time.LocalDateTime;

/** platform返回给业务服务的最小媒体快照，不暴露桶、对象键或存储凭据。 */
public record BusinessMediaSummary(
        String id,
        String purpose,
        String purposeLabel,
        String originalFilename,
        String mimeType,
        long byteSize,
        int width,
        int height,
        String contentUrl,
        LocalDateTime expiresAt) {}
