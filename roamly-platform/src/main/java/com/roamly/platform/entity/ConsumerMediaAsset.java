package com.roamly.platform.entity;

import java.time.LocalDateTime;

/** platform自有media_asset的持久化快照。 */
public record ConsumerMediaAsset(Long id, Long ownerUserId, String storagePath, String mimeType,
        long fileSize, int width, int height, int status, Integer boundType, Long boundId,
        LocalDateTime expireTime) {}
