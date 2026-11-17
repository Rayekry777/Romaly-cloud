package com.roamly.platform.entity;

import com.roamly.platform.enums.BusinessMediaPurpose;
import com.roamly.platform.enums.BusinessMediaStatus;

import java.time.LocalDateTime;

/** platform自有经营媒体元数据，不跨服务暴露为Entity。 */
public record BusinessMediaAsset(
        Long id,
        Long uploaderMerchantAccountId,
        BusinessMediaPurpose purpose,
        BusinessMediaStatus status,
        String bucketName,
        String objectKey,
        String originalFilename,
        String mimeType,
        long byteSize,
        int width,
        int height,
        String ownerType,
        Long ownerId,
        Integer sortOrder,
        LocalDateTime expiresAt) {}
